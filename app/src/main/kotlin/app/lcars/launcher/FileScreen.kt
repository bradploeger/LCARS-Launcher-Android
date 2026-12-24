package app.lcars.launcher

import android.content.ClipData
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ResolveInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import java.io.File

/**
 * The file explorer in the main display. It starts at a list of places. In a folder, the blocks on
 * top are the way back up, and a file or folder on the move waits until "Put here" is pressed.
 */
internal class FileScreen(private val ui: LauncherActivity) {
    private val store = FileStore(ui.applicationContext)
    private val pictures = LruCache<String, Bitmap>(150)

    /** The open folder, or null for the list of places. */
    private var folder: File? = null
    /** The place that [folder] was reached from. Back goes up to it, then to the places. */
    private var base: File? = null
    private var carried: File? = null
    private var moving = false
    private var items: List<FileItem> = emptyList()
    private var closed = false
    /** Counts up with each folder read, so that a slow one can't replace a newer one. */
    private var reading = 0
    /** Where each folder was scrolled to. */
    private val positions = mutableMapOf<File?, Int>()

    private val crumbs = LinearLayout(ui)
    private val crumbScroll = HorizontalScrollView(ui).apply {
        isHorizontalScrollBarEnabled = false
        addView(crumbs)
    }
    private val status = ui.text(17f).apply { maxLines = 2 }
    private val controls = LinearLayout(ui)
    private val message = ui.text(18f).apply { maxLines = Int.MAX_VALUE; ellipsize = null; isAllCaps = false }
    private val allow = BlockView(ui, rounded = true).apply {
        label = ui.getString(R.string.files_allow)
        with(ui) { asButton(label) { askAccess() } }
    }
    private val adapter = Rows()
    private val list = ListView(ui).apply {
        divider = ColorDrawable(Color.TRANSPARENT)
        dividerHeight = dp(6)
        isVerticalScrollBarEnabled = false
        selector = ColorDrawable(Color.TRANSPARENT)
        clipToPadding = false
        setPadding(0, 0, 0, dp(12))
        adapter = this@FileScreen.adapter
        setOnItemClickListener { _, _, position, _ -> open(items[position]) }
        setOnItemLongClickListener { _, _, position, _ ->
            openMenu(items[position])
            true
        }
    }
    val view: View = LinearLayout(ui).apply {
        orientation = LinearLayout.VERTICAL
        addView(crumbScroll, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { bottomMargin = dp(8) })
        addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        addView(controls, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { bottomMargin = dp(8) })
        addView(FrameLayout(context).apply {
            addView(list, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(message, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })
                addView(allow, LinearLayout.LayoutParams(MATCH_PARENT, dp(54)))
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
    }

    val title: String get() = folder?.let(::nameOf) ?: ui.getString(R.string.nav_files)

    // ---- Moving around ----

    fun start() {
        folder = null
        base = null
        positions.clear()
        reload()
    }

    /** Goes up one folder. False at the list of places, where there is nothing above. */
    fun back(): Boolean {
        val current = folder ?: return false
        goTo(if (current == base) null else current.parentFile)
        return true
    }

    private fun goTo(next: File?) {
        positions[folder] = list.firstVisiblePosition
        folder = next
        if (next == null) base = null
        else if (base.let { it == null || !next.isWithin(it) }) base = store.volumeOf(next) ?: next
        items = emptyList()
        adapter.notifyDataSetChanged()
        reload(positions[next] ?: 0)
        ui.arrange()
    }

    /** Reads the open folder again. [position] is the row to scroll to, or null to stay. */
    fun reload(position: Int? = null) {
        val turn = ++reading
        showHeader()
        if (!store.allowed) {
            items = emptyList()
            closed = false
            showList()
            return
        }
        val wanted = folder
        ui.worker.execute {
            // Up to the nearest folder that still exists, for example after a card was taken out.
            val found = generateSequence(wanted) { it.parentFile }.firstOrNull { it.isDirectory }
                ?.takeIf { it == wanted || store.volumeOf(it) != null }
            val read = if (found == null) store.places() else store.list(found)
            ui.main.post {
                if (turn != reading || ui.isDestroyed) return@post
                if (found != wanted) {
                    folder = found
                    if (found == null || base?.let { found.isWithin(it) } == false) base = found
                    ui.arrange()
                    showHeader()
                }
                items = read.orEmpty()
                closed = read == null
                showList()
                if (position != null) list.setSelection(position)
            }
        }
    }

    fun save(state: Bundle) {
        state.putString("files", folder?.path)
        state.putString("filesBase", base?.path)
        state.putString("carried", carried?.path)
        state.putBoolean("moving", moving)
    }

    fun restore(state: Bundle) {
        folder = state.getString("files")?.let(::File)
        base = state.getString("filesBase")?.let(::File)
        carried = state.getString("carried")?.let(::File)
        moving = state.getBoolean("moving")
        reload()
    }

    private fun nameOf(file: File): String =
        store.volumes().firstOrNull { it.first == file }?.second ?: file.name

    // ---- Drawing ----

    private fun showHeader() {
        val palette = ui.palette
        val current = folder
        crumbs.removeAllViews()
        crumbScroll.showIf(current != null)
        if (current != null) {
            val volume = store.volumeOf(current)
            val path = generateSequence(current) { if (it == volume) null else it.parentFile }.toList().reversed()
            for ((i, step) in (listOf<File?>(null) + path).withIndex()) {
                crumbs.addView(BlockView(ui).apply {
                    label = if (step == null) ui.getString(R.string.nav_files) else nameOf(step)
                    color = if (step == current) Color.WHITE else palette.buttons[i % palette.buttons.size]
                    fitLabel()
                    with(ui) { asButton(label) { if (step != folder) goTo(step) } }
                }, LinearLayout.LayoutParams(WRAP_CONTENT, MATCH_PARENT).apply { marginEnd = crumbs.dp(5) })
            }
            crumbScroll.post { crumbScroll.fullScroll(View.FOCUS_RIGHT) }
        }

        val held = carried
        status.setTextColor(palette.text)
        status.text = FileJobs.running ?: held?.let {
            ui.getString(if (moving) R.string.files_moving else R.string.files_copying, it.name)
        }
        status.showIf(status.text.isNotEmpty())

        controls.removeAllViews()
        fun control(text: Int, color: Int, action: () -> Unit) {
            val first = controls.childCount == 0
            controls.addView(BlockView(ui, rounded = true).apply {
                label = ui.getString(text)
                this.color = color
                with(ui) { asButton(label, action) }
                // Room by length, so that three of them fit on a small phone.
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, ui.getString(text).length + 5f).apply { if (!first) marginStart = controls.dp(8) })
        }
        if (store.allowed) {
            if (held != null) {
                if (current != null && canPut(held, current)) control(R.string.files_put_here, Color.WHITE) { put(held, current) }
                control(R.string.cancel, palette.highlight) { carried = null; showHeader() }
            }
            if (current != null) {
                control(R.string.new_folder, palette.buttons[3]) { createFolder(current) }
                if (held == null) control(R.string.files_order, palette.buttons[2]) { openOrder() }
            }
        }
        controls.showIf(controls.childCount > 0)
    }

    private fun showList() {
        val allowed = store.allowed
        message.setTextColor(ui.palette.secondary)
        allow.color = ui.palette.highlight
        allow.showIf(!allowed)
        message.showIf(!allowed || items.isEmpty())
        message.setText(
            when {
                !allowed -> R.string.files_need_access
                closed -> R.string.files_closed
                else -> R.string.files_empty
            },
        )
        adapter.notifyDataSetChanged()
    }

    fun paletteChanged() {
        showHeader()
        showList()
    }

    private fun View.showIf(visible: Boolean) { visibility = if (visible) View.VISIBLE else View.GONE }

    private fun size(bytes: Long) = Formatter.formatShortFileSize(ui, bytes)

    private fun detail(item: FileItem): String {
        if (item.volume) return ui.getString(R.string.files_free, size(item.free), size(item.total))
        if (item.isFolder) {
            val count = item.count ?: return ui.getString(R.string.files_closed_short)
            return ui.resources.getQuantityString(R.plurals.files_count, count, count)
        }
        val day = DateUtils.formatDateTime(ui, item.modified, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH)
        return "${size(item.size)}  ·  $day"
    }

    private inner class Rows : BaseAdapter() {
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val row = recycled as? FileRow ?: FileRow(ui)
            val item = items[position]
            // Each kind of file has its own color, so it can be found by color.
            val color = if (item.volume) ui.palette.highlight else ui.palette.buttons[item.kind.ordinal]
            val tag = when {
                item.volume -> ui.getString(R.string.files_tag_volume)
                item.isFolder -> ui.getString(R.string.files_tag_folder)
                else -> item.name.substringAfterLast('.', "").takeIf { it.length in 1..4 }?.uppercase() ?: "—"
            }
            row.bind(item, color, tag, detail(item))
            loadPicture(row, item)
            return row
        }
    }

    private fun loadPicture(row: FileRow, item: FileItem) {
        if (item.kind != FileKind.IMAGE && item.kind != FileKind.VIDEO) return
        val key = "${item.file.path}|${item.modified}"
        row.picture = pictures.get(key)
        if (row.picture != null) return
        val side = row.dp(54)
        ui.iconWorker.execute {
            if (row.item !== item) return@execute
            val picture = runCatching { smallPicture(item, side) }.getOrNull() ?: return@execute
            pictures.put(key, picture)
            ui.main.post { if (row.item === item) row.picture = picture }
        }
    }

    private fun smallPicture(item: FileItem, side: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29) {
            val size = Size(side, side)
            return if (item.kind == FileKind.VIDEO) ThumbnailUtils.createVideoThumbnail(item.file, size, null)
            else ThumbnailUtils.createImageThumbnail(item.file, size, null)
        }
        if (item.kind == FileKind.VIDEO) return null
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(item.file.path, options)
        options.inSampleSize = (minOf(options.outWidth, options.outHeight) / side).coerceAtLeast(1)
        options.inJustDecodeBounds = false
        return BitmapFactory.decodeFile(item.file.path, options)
    }

    // ---- Access ----

    private fun askAccess() {
        if (Build.VERSION.SDK_INT < 30) {
            ui.requestPermissions(FileStore.PERMISSIONS, 0)
            return
        }
        openSettings(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
    }

    /** Once Android stops asking, only its settings can turn access on. */
    fun accessAnswered() {
        if (!store.allowed && FileStore.PERMISSIONS.none { ui.shouldShowRequestPermissionRationale(it) }) {
            openSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        }
        reload()
    }

    /** Opens this app's own page, or all of the settings on a phone that lacks the page. */
    private fun openSettings(page: String) {
        val app = Uri.fromParts("package", ui.packageName, null)
        for (intent in listOf(Intent(page, app), Intent(Settings.ACTION_SETTINGS))) {
            try {
                return ui.startActivity(intent)
            } catch (e: RuntimeException) {
                continue
            }
        }
        toast(ui.getString(R.string.launch_failed, ui.getString(R.string.android_settings)))
    }

    // ---- Opening and sharing ----

    private fun open(item: FileItem) {
        if (item.isFolder) {
            if (folder == null) base = item.file
            goTo(item.file)
            return
        }
        val intent = viewIntent(item)
        val apps = appsFor(intent)
        val last = store.opener(item.type)
        val usual = ui.packageManager.resolveActivity(intent, 0)?.activityInfo
        val app = apps.firstOrNull { it.component.flattenToString() == last }
            ?: apps.singleOrNull()
            ?: apps.firstOrNull { it.component.packageName == usual?.packageName && it.component.className == usual.name }
        if (app != null) launch(item, intent, app.component) else openWith(item)
    }

    private fun viewIntent(item: FileItem, type: String = item.type) = Intent(Intent.ACTION_VIEW)
        .setDataAndType(FileProvider.uriFor(item.file), type)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun shareIntent(item: FileItem): Intent {
        val uri = FileProvider.uriFor(item.file)
        return Intent(Intent.ACTION_SEND).setType(item.type).putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply { clipData = ClipData.newRawUri(item.name, uri) }
    }

    private val ResolveInfo.component get() = ComponentName(activityInfo.packageName, activityInfo.name)

    private fun appsFor(intent: Intent): List<ResolveInfo> =
        ui.packageManager.queryIntentActivities(intent, 0)
            .filter { it.activityInfo.exported && it.activityInfo.packageName != ui.packageName }
            .distinctBy { it.component }

    private fun launch(item: FileItem, intent: Intent, app: ComponentName) {
        try {
            ui.startActivity(Intent(intent).setComponent(app))
        } catch (e: RuntimeException) {
            toast(ui.getString(R.string.launch_failed, item.name))
        }
    }

    /** Lists the apps that can open the file. The one picked opens this type of file from then on. */
    private fun openWith(item: FileItem) {
        var intent = viewIntent(item)
        // No app claims the type, so offer the ones that take anything.
        if (appsFor(intent).isEmpty()) intent = viewIntent(item, "*/*")
        val last = store.opener(item.type)
        val apps = appsFor(intent).sortedBy { it.component.flattenToString() != last }
        pickApp(item, apps, if (apps.isEmpty()) R.string.files_no_app else R.string.files_pick_opener) { app ->
            store.setOpener(item.type, app.flattenToString())
            launch(item, intent, app)
        }
    }

    private fun share(item: FileItem) {
        val intent = shareIntent(item)
        val apps = appsFor(intent)
        pickApp(item, apps, if (apps.isEmpty()) R.string.files_no_share else R.string.files_pick_share) { launch(item, intent, it) }
    }

    private fun pickApp(item: FileItem, apps: List<ResolveInfo>, note: Int, action: (ComponentName) -> Unit) {
        val named = apps.map { it to it.loadLabel(ui.packageManager).toString() }
        ui.openPanel(LauncherActivity.Panel({ item.name }, listOf(ui.getString(note))) {
            named.map { (app, label) ->
                LauncherActivity.Item(label, color = ui.palette.colorFor(app.activityInfo.packageName)) { action(app.component) }
            }
        })
    }

    // ---- Changing files ----

    private fun openMenu(item: FileItem) {
        val notes = listOf(detail(item)) + if (item.volume) emptyList() else listOf(item.file.path)
        ui.openPanel(LauncherActivity.Panel({ item.name }, notes) { menu(item) })
    }

    private fun menu(item: FileItem): List<LauncherActivity.Item> {
        val items = mutableListOf<LauncherActivity.Item>()
        fun add(label: Int, stays: Boolean = false, action: () -> Unit) {
            items += LauncherActivity.Item(ui.getString(label), stays, action = action)
        }
        if (item.isFolder) {
            val path = item.file.path
            if (path in store.kept) add(R.string.files_unkeep) { store.kept -= path; reload() }
            else if (!item.volume && !store.isUsual(item.file)) add(R.string.files_keep) { store.kept += path; reload() }
        } else {
            add(R.string.files_open_with, stays = true) { openWith(item) }
            add(R.string.files_share, stays = true) { share(item) }
        }
        // From the list of places a folder is only a shortcut, and apps depend on the Android folder.
        val fixed = folder == null || item.file == File(store.volumeOf(item.file), "Android")
        if (fixed || FileJobs.running != null) return items
        add(R.string.rename, stays = true) { rename(item) }
        add(R.string.files_move) { carry(item.file, move = true) }
        add(R.string.files_copy) { carry(item.file, move = false) }
        add(R.string.files_delete, stays = true) {
            val note = if (item.isFolder) R.string.files_delete_folder_note else R.string.files_delete_note
            ui.openPanel(LauncherActivity.Panel({ ui.getString(R.string.delete_folder_title, item.name) }, listOf(ui.getString(note))) {
                listOf(LauncherActivity.Item(ui.getString(R.string.files_delete_confirm)) {
                    job(R.string.files_deleting, R.string.files_delete_failed, item.name, item.file) { deleteTree(item.file) }
                })
            })
        }
        return items
    }

    private fun carry(file: File, move: Boolean) {
        carried = file
        moving = move
        showHeader()
    }

    /** Not while something else is running, not into itself, and no move to where it already is. */
    private fun canPut(held: File, target: File) =
        FileJobs.running == null && !target.isWithin(held) && !(moving && held.parentFile == target)

    private fun put(held: File, target: File) {
        carried = null
        val move = moving
        job(
            if (move) R.string.files_moving_now else R.string.files_copying_now,
            if (move) R.string.files_move_failed else R.string.files_copy_failed,
            held.name, held, target,
        ) {
            val to = freeName(target, held.name)
            if (move) moveTree(held, to) else copyTree(held, to)
        }
    }

    private fun rename(item: FileItem) {
        val dot = item.name.lastIndexOf('.')
        val nameEnd = if (item.isFolder || dot <= 0) item.name.length else dot
        ui.askName(ui.getString(R.string.rename), item.name, R.string.files_name_hint, NAME_LENGTH, nameEnd) { name ->
            val to = File(item.file.parentFile, name)
            if (name == item.name) return@askName
            if (!usable(name)) return@askName toast(ui.getString(R.string.files_bad_name))
            // Shared storage ignores case, so a name that only changes case is already "taken" by itself.
            val sameButCase = name.equals(item.name, ignoreCase = true)
            if (to.exists() && !sameButCase) return@askName toast(ui.getString(R.string.files_name_taken, name))
            if (item.file.renameTo(to)) {
                store.kept = store.kept.map { if (it == item.file.path) to.path else it }
                if (carried?.isWithin(item.file) == true || carried == item.file) carried = null
                scan(listOf(item.file, to))
            } else {
                toast(ui.getString(R.string.files_rename_failed, item.name))
            }
            reload()
        }
    }

    private fun createFolder(parent: File) =
        ui.askName(ui.getString(R.string.new_folder), "", R.string.folder_name_hint, NAME_LENGTH) { name ->
            val made = File(parent, name)
            when {
                !usable(name) -> toast(ui.getString(R.string.files_bad_name))
                made.exists() -> toast(ui.getString(R.string.files_name_taken, name))
                made.mkdir() -> goTo(made)
                else -> toast(ui.getString(R.string.files_folder_failed))
            }
        }

    private fun usable(name: String) = name != "." && name != ".." && name.none { it in "/\\:*?\"<>|" }

    /** Runs [work] on [name] in the background, then tells Android's media library about [changed]. */
    private fun job(label: Int, failure: Int, name: String, vararg changed: File, work: () -> Unit) {
        FileJobs.run(ui.getString(label, name), ui.getString(failure, name)) {
            try {
                work()
            } finally {
                scan(changed.toList())
            }
        }
    }

    /** From Android 11 on, the system sees every change by itself. */
    private fun scan(files: List<File>) {
        if (Build.VERSION.SDK_INT >= 30) return
        val paths = files.flatMap { top -> top.walkTopDown().filter { !it.isDirectory }.map { it.path }.toList() + top.path }
        android.media.MediaScannerConnection.scanFile(ui.applicationContext, paths.toTypedArray(), null, null)
    }

    fun jobChanged(error: String?) {
        if (error != null) toast(error)
        if (FileJobs.running == null) reload() else showHeader()
    }

    private fun toast(text: String) = Toast.makeText(ui, text, Toast.LENGTH_LONG).show()

    // ---- Order ----

    private fun openOrder() = ui.openPanel(LauncherActivity.Panel({ ui.getString(R.string.files_order) }) {
        val names = mapOf(
            FileSort.NAME to R.string.files_by_name,
            FileSort.NEWEST to R.string.files_by_date,
            FileSort.LARGEST to R.string.files_by_size,
        )
        names.map { (sort, label) ->
            val color = if (sort == store.sort) Color.WHITE else ui.palette.buttons[sort.ordinal]
            LauncherActivity.Item(ui.getString(label), color = color) { store.sort = sort; reload(0) }
        } + LauncherActivity.Item(ui.getString(if (store.showHidden) R.string.files_hide_hidden else R.string.files_show_hidden)) {
            store.showHidden = !store.showHidden
            reload(0)
        }
    })

    private companion object {
        const val NAME_LENGTH = 200
    }
}
