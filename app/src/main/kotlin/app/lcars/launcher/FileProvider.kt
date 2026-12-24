package app.lcars.launcher

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import java.io.File
import java.io.FileNotFoundException

/**
 * Hands one file to the app picked to open it. Other apps cannot reach this on their own: each file
 * is granted to one app, to read only, when it is opened or shared.
 */
class FileProvider : ContentProvider() {
    override fun onCreate() = true

    /** Only files on shared storage, never the launcher's own data. */
    private fun fileFor(uri: Uri): File {
        val file = File(uri.path.orEmpty()).canonicalFile
        if (!file.isFile || FileStore(context!!).volumeOf(file) == null) throw FileNotFoundException(uri.toString())
        return file
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Read only")
        return ParcelFileDescriptor.open(fileFor(uri), ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = mimeType(uri.lastPathSegment.orEmpty())

    override fun query(uri: Uri, projection: Array<String>?, where: String?, args: Array<String>?, order: String?): Cursor {
        val file = fileFor(uri)
        val columns = (projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE))
            .filter { it == OpenableColumns.DISPLAY_NAME || it == OpenableColumns.SIZE }
        return MatrixCursor(columns.toTypedArray(), 1).apply {
            addRow(columns.map { if (it == OpenableColumns.SIZE) file.length() else file.name })
        }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, where: String?, args: Array<String>?) = throw UnsupportedOperationException()
    override fun delete(uri: Uri, where: String?, args: Array<String>?) = throw UnsupportedOperationException()

    companion object {
        fun uriFor(file: File): Uri =
            Uri.Builder().scheme("content").authority("app.lcars.launcher.files").path(file.absolutePath).build()
    }
}
