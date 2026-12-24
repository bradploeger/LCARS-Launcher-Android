package app.lcars.launcher

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.webkit.MimeTypeMap
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.text.Collator
import java.util.Locale
import java.util.concurrent.Executors

enum class FileKind { FOLDER, IMAGE, VIDEO, AUDIO, DOCUMENT, OTHER }

enum class FileSort { NAME, NEWEST, LARGEST }

/** One file or folder, read once off the main thread so that drawing it never touches the disk. */
class FileItem(val file: File, val name: String = file.name, val volume: Boolean = false, countHidden: Boolean = false) {
    val isFolder: Boolean = file.isDirectory
    val size: Long = if (isFolder) 0 else file.length()
    val modified: Long = file.lastModified()
    val free: Long = if (volume) file.usableSpace else 0
    val total: Long = if (volume) file.totalSpace else 0

    /** How many things are in the folder, or null when Android keeps it closed. */
    val count: Int? = if (isFolder) file.list()?.count { countHidden || !it.startsWith(".") } else null
    val type: String = if (isFolder) "" else mimeType(file.name)
    val kind: FileKind = when {
        isFolder -> FileKind.FOLDER
        type.startsWith("image/") -> FileKind.IMAGE
        type.startsWith("video/") -> FileKind.VIDEO
        type.startsWith("audio/") -> FileKind.AUDIO
        type.startsWith("text/") || type == "application/pdf" || "document" in type || "msword" in type ||
            "ms-excel" in type || "ms-powerpoint" in type || type == "application/epub+zip" -> FileKind.DOCUMENT
        else -> FileKind.OTHER
    }
}

fun mimeType(name: String): String {
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
        ?: if (extension in PLAIN_TEXT) "text/plain" else "application/octet-stream"
}

/** Text files that Android has no type for on every version. */
private val PLAIN_TEXT = setOf("md", "log", "ini", "cfg", "conf", "yml", "yaml", "toml", "json", "kt", "gradle", "sh", "srt")

/** Folders first, then by [sort]. Folders have no size of their own, so by size they stay in name order. */
fun sorted(items: List<FileItem>, sort: FileSort): List<FileItem> {
    val collator = Collator.getInstance()
    val byName = Comparator<FileItem> { a, b -> collator.compare(a.name, b.name) }
    val order = when (sort) {
        FileSort.NAME -> byName
        FileSort.NEWEST -> compareByDescending<FileItem> { it.modified }.then(byName)
        FileSort.LARGEST -> compareByDescending<FileItem> { it.size }.then(byName)
    }
    return items.sortedWith(compareBy<FileItem> { !it.isFolder }.then(order))
}

/** Whether this is [folder] or something inside it. */
fun File.isWithin(folder: File): Boolean = canonicalFile.startsWith(folder.canonicalFile)

/** [name] in [folder], or "name (1)" and so on when that is taken. Nothing is ever replaced. */
fun freeName(folder: File, name: String): File {
    val dot = name.lastIndexOf('.').takeIf { it > 0 } ?: name.length
    return generateSequence(0) { it + 1 }
        .map { File(folder, if (it == 0) name else "${name.take(dot)} ($it)${name.drop(dot)}") }
        .first { !it.exists() }
}

/** Copies a file or a whole folder to [to], which must not exist. A copy that fails is removed again. */
fun copyTree(from: File, to: File) {
    val target = to.toPath()
    if (from.isDirectory) {
        val children = from.listFiles() ?: throw IOException("Cannot read $from")
        Files.createDirectory(target)
        try {
            for (child in children) copyTree(child, File(to, child.name))
        } catch (e: IOException) {
            runCatching { deleteTree(to) }
            throw e
        }
    } else {
        from.inputStream().use { input ->
            val output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            try {
                output.use { input.copyTo(it, 1 shl 16) }
            } catch (e: IOException) {
                to.delete()
                throw e
            }
        }
    }
    to.setLastModified(from.lastModified())
}

/** Moves to [to], which must not exist. Between the phone and a memory card, that is a copy and then a delete. */
fun moveTree(from: File, to: File) {
    if (to.exists()) throw IOException("$to exists")
    if (from.renameTo(to)) return
    copyTree(from, to)
    deleteTree(from)
}

/** Deletes a file, or a folder with everything in it. Never follows links out of the folder. */
fun deleteTree(file: File) {
    Files.walkFileTree(file.toPath(), object : SimpleFileVisitor<Path>() {
        override fun visitFile(path: Path, attributes: BasicFileAttributes): FileVisitResult {
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }

        override fun postVisitDirectory(path: Path, error: IOException?): FileVisitResult {
            if (error != null) throw error
            Files.delete(path)
            return FileVisitResult.CONTINUE
        }
    })
}

/** Where files can be, which of them the person keeps at hand, and how they like them listed. */
class FileStore(private val context: Context) {
    private val prefs = context.getSharedPreferences("files", Context.MODE_PRIVATE)

    /** Whether Android lets the launcher see the phone's files. */
    val allowed: Boolean
        get() = if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    /** The phone's own storage first, then any memory card or USB drive, each with Android's name for it. */
    fun volumes(): List<Pair<File, String>> {
        val phone = Environment.getExternalStorageDirectory()
        val others = if (Build.VERSION.SDK_INT >= 30) {
            context.service<StorageManager>().storageVolumes
                .filter { !it.isPrimary }
                .mapNotNull { volume -> volume.directory?.let { it to volume.getDescription(context) } }
        } else {
            // Each volume holds a folder for this app, a few levels down from its top.
            context.getExternalFilesDirs(null).filterNotNull().drop(1)
                .map { File(it.path.substringBefore("/Android/")) to context.getString(R.string.memory_card) }
        }
        return listOf(phone to context.getString(R.string.this_phone)) + others
    }

    fun volumeOf(file: File): File? = volumes().map { it.first }.firstOrNull { file.isWithin(it) }

    /** The storages, the usual folders that have something in them, and the folders kept here by hand. */
    fun places(): List<FileItem> {
        val phone = Environment.getExternalStorageDirectory()
        val usual = USUAL.map { (folder, label) -> FileItem(File(phone, folder), context.getString(label)) }
            .filter { (it.count ?: 0) > 0 }
        val known = usual.map { it.file }
        val kept = kept.map(::File).filter { it.isDirectory && it !in known }.map { FileItem(it) }
        return volumes().map { (folder, label) -> FileItem(folder, label, volume = true) } + usual + kept
    }

    fun isUsual(folder: File) = USUAL.any { File(Environment.getExternalStorageDirectory(), it.first) == folder }

    /** What is in [folder], or null when Android keeps it closed. */
    fun list(folder: File): List<FileItem>? {
        val hidden = showHidden
        return folder.listFiles()?.filter { hidden || !it.name.startsWith(".") }
            ?.map { FileItem(it, countHidden = hidden) }?.let { sorted(it, sort) }
    }

    var kept: List<String>
        get() = prefs.getString("kept", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(value) = prefs.edit().putString("kept", value.joinToString("\n")).apply()

    var sort: FileSort
        get() = FileSort.entries.firstOrNull { it.name == prefs.getString("sort", null) } ?: FileSort.NAME
        set(value) = prefs.edit().putString("sort", value.name).apply()

    var showHidden: Boolean
        get() = prefs.getBoolean("hidden", false)
        set(value) = prefs.edit().putBoolean("hidden", value).apply()

    /** The app last picked to open files of [type]. */
    fun opener(type: String): String? = prefs.getString("open:$type", null)
    fun setOpener(type: String, component: String) = prefs.edit().putString("open:$type", component).apply()

    companion object {
        /** What Android 10 and older ask for. Newer versions have a settings page instead. */
        val PERMISSIONS = arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)

        private val USUAL = listOf(
            Environment.DIRECTORY_DOWNLOADS to R.string.place_downloads,
            "${Environment.DIRECTORY_DCIM}/Camera" to R.string.place_camera,
            Environment.DIRECTORY_PICTURES to R.string.place_pictures,
            Environment.DIRECTORY_DOCUMENTS to R.string.place_documents,
            Environment.DIRECTORY_MOVIES to R.string.place_movies,
            Environment.DIRECTORY_MUSIC to R.string.place_music,
        )
    }
}

/** Runs one copy, move or delete at a time. It outlives the screen, so turning the phone does not stop it. */
object FileJobs {
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** What is being done now, in words. */
    var running: String? = null
        private set

    /** Told when a job starts and ends, with a message if it failed. */
    var listener: ((error: String?) -> Unit)? = null

    fun run(label: String, failure: String, work: () -> Unit) {
        if (running != null) return
        running = label
        listener?.invoke(null)
        worker.execute {
            val error = try {
                work()
                null
            } catch (e: IOException) {
                failure
            } catch (e: RuntimeException) {
                failure
            }
            main.post {
                running = null
                listener?.invoke(error)
            }
        }
    }
}
