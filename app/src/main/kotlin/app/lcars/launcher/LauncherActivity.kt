package app.lcars.launcher

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.UserHandle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.text.format.DateFormat
import android.view.GestureDetector
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.util.Calendar
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

class LauncherActivity : Activity() {
    private enum class Screen { HOME, APPS, SEARCH, FOLDER, CHOOSE, FILES }

    /** A button on a [Panel]. One that [stays] leaves its panel open, or opens another on top of it. */
    internal class Item(
        val label: String,
        val stays: Boolean = false,
        val color: Int? = null,
        val swatches: List<Int> = emptyList(),
        val action: () -> Unit,
    )

    /**
     * Controls shown in the main display in place of the apps. [items] is asked again after each
     * press, so that labels follow what changed. [origin] is the control that opened it, if it has one.
     */
    internal class Panel(
        val heading: () -> String,
        val notes: List<String> = emptyList(),
        val input: EditText? = null,
        val origin: View? = null,
        val items: () -> List<Item>,
    )

    private lateinit var repo: AppRepository
    private lateinit var launcherApps: LauncherApps
    internal val main = Handler(Looper.getMainLooper())
    internal val worker = Executors.newSingleThreadExecutor()
    internal val iconWorker = Executors.newFixedThreadPool(2)

    private var apps: List<AppEntry> = emptyList()
    private var loaded = false
    private var shown: List<AppEntry> = emptyList()
    private var screen = Screen.HOME
    private var showHidden = false
    private var folderId: String? = null
    internal var palette = Palette.ALL[0]
        private set
    /** Open panels. The last is on display, and closing it returns to the one before. */
    private val panels = mutableListOf<Panel>()
    private var isHomeApp = true
    private var predicted: List<String> = emptyList()

    private lateinit var root: LinearLayout
    private lateinit var topElbow: ElbowView
    private lateinit var bottomElbow: ElbowView
    private lateinit var addFolder: BlockView
    private lateinit var folderList: LinearLayout
    private lateinit var done: BlockView
    private lateinit var navHome: BlockView
    private lateinit var navFiles: BlockView
    private lateinit var navApps: BlockView
    private lateinit var navSearch: BlockView
    private lateinit var navSetup: BlockView
    private lateinit var defaultPrompt: BlockView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var stardate: TextView
    private lateinit var title: TextView
    private lateinit var search: SearchBox
    private lateinit var keyboard: KeyboardView
    private lateinit var upper: View
    private lateinit var empty: TextView
    private lateinit var grid: GridView
    private lateinit var rail: IndexRail
    private lateinit var list: View
    private lateinit var files: FileScreen
    private lateinit var panelView: ScrollView
    private lateinit var predictions: LinearLayout
    private lateinit var predictedLine: BlockView
    private lateinit var predictedTitle: TextView
    private lateinit var learning: TextView
    private lateinit var predictedRows: LinearLayout
    private val predictedButtons = mutableListOf<AppButton>()
    private val adapter = AppAdapter()

    // ---- Lifecycle ----

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        repo = AppRepository(applicationContext)
        launcherApps = service<LauncherApps>()
        palette = Palette.ALL[repo.paletteIndex]
        root = buildLayout()
        setContentView(root)
        applyInsets()
        applyPalette()
        FileJobs.listener = fileJobListener
        folderId = savedInstanceState?.getString("folder")
        show(savedInstanceState?.getString("screen")?.let { Screen.valueOf(it) } ?: Screen.HOME)
        if (screen == Screen.FILES) files.restore(savedInstanceState!!)
        launcherApps.registerCallback(packageCallback, main)
        reload()
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(clockReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        // Battery status is sticky, so this delivers the current level at once.
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        updateClock()
        // Only on coming back, never while the screen is in use, so a button can't change under a finger.
        updatePredictions()
    }

    override fun onResume() {
        super.onResume()
        isHomeApp = isDefaultHome()
        // Files can change, and access can be given, while another app is in front.
        if (screen == Screen.FILES) files.reload()
        arrange()
    }

    override fun onStop() {
        unregisterReceiver(clockReceiver)
        unregisterReceiver(batteryReceiver)
        super.onStop()
    }

    override fun onDestroy() {
        launcherApps.unregisterCallback(packageCallback)
        // After turning the phone, the new screen is already listening.
        if (FileJobs.listener === fileJobListener) FileJobs.listener = null
        worker.shutdown()
        iconWorker.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen.name)
        outState.putString("folder", folderId)
        if (screen == Screen.FILES) files.save(outState)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) =
        files.accessAnswered()

    /** The Home button or gesture, pressed while the launcher is already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        show(Screen.HOME)
        grid.smoothScrollToPosition(0)
    }

    /** Back closes the open panel, or goes up a folder, or from choosing apps to the folder, then home. It does nothing on the home screen. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            panels.isNotEmpty() -> closePanel()
            screen == Screen.FILES && files.back() -> Unit
            screen == Screen.CHOOSE -> show(Screen.FOLDER)
            screen != Screen.HOME -> show(Screen.HOME)
        }
    }

    // ---- Layout ----

    private fun buildLayout(): LinearLayout {
        val frame = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
        }
        val column = frame.dp(68)
        val bar = frame.dp(20f)
        val gap = frame.dp(5)

        // Upper section: clock and status.
        topElbow = ElbowView(this, top = false, columnWidth = column.toFloat(), barHeight = bar)
        topElbow.label = "LCARS"
        date = text(17f)
        stardate = text(17f)
        // Not scaled with the system font size, so that the dates still fit beside it.
        clock = text(1f).apply { setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, dp(44f)) }
        val dates = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(date)
            addView(stardate)
        }
        val status = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(dates, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            addView(clock)
        }
        upper = FrameLayout(this).apply {
            addView(topElbow, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            // Its own view, so that a screen reader finds it apart from the battery level.
            addView(object : View(context) {
                // A plain view would take all the height on offer and stretch the whole block.
                override fun onMeasure(widthSpec: Int, heightSpec: Int) =
                    setMeasuredDimension(MeasureSpec.getSize(widthSpec), resolveSize(0, heightSpec))

                override fun drawableStateChanged() {
                    super.drawableStateChanged()
                    topElbow.lit = isPressed || isFocused
                }
            }.apply { asButton(getString(R.string.about)) { openMainPanel(aboutPanel(topElbow)) } }, FrameLayout.LayoutParams(column, MATCH_PARENT))
            addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                marginStart = column + dp(16)
                marginEnd = dp(12)
                topMargin = dp(2)
                bottomMargin = bar.toInt() + dp(8)
            })
        }
        frame.addView(upper, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = gap })

        // Lower section: side column with the controls, and the apps.
        bottomElbow = ElbowView(this, top = true, columnWidth = column.toFloat(), barHeight = bar)
        addFolder = nav(R.string.add_folder) { createFolder() }.apply {
            contentDescription = getString(R.string.new_folder)
            minimumHeight = dp(48)
        }
        folderList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Fills the space above the controls, and scrolls when there are more folders than fit.
        val folderScroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(folderList)
        }
        navHome = nav(R.string.nav_home) { show(Screen.HOME) }
        navApps = nav(R.string.nav_apps) { show(Screen.APPS) }
        navFiles = nav(R.string.nav_files) { show(Screen.FILES) }
        navSearch = nav(R.string.nav_search) { show(Screen.SEARCH) }
        navSetup = nav(R.string.nav_setup) { openSetup() }
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(folderScroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            // A phone on its side has less height for the same five controls.
            val height = dp(if (resources.configuration.screenHeightDp < 480) 44 else 56)
            for (button in listOf(navSearch, navSetup, navFiles, navApps, navHome)) {
                addView(button, LinearLayout.LayoutParams(MATCH_PARENT, height).apply { topMargin = gap })
            }
        }

        title = text(26f).apply { gravity = Gravity.END }
        search = SearchBox(this).apply {
            showSoftInputOnFocus = false
            onCursorMoved = ::updateKeys
            typeface = LcarsFont.get(context)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(24f))
            setHint(R.string.search_hint)
            background = null
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ ->
                openTopMatch()
                true
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    if (screen == Screen.SEARCH) refresh()
                }
            })
        }
        defaultPrompt = BlockView(this, rounded = true).apply {
            label = getString(R.string.set_default)
            asButton(label) { openHomeSettings() }
        }
        done = BlockView(this, rounded = true).apply {
            label = getString(R.string.done)
            asButton(label) { show(Screen.FOLDER) }
        }
        grid = GridView(this).apply {
            columnWidth = dp(124)
            numColumns = GridView.AUTO_FIT
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = dp(8)
            verticalSpacing = dp(8)
            clipToPadding = false
            setPadding(0, 0, 0, dp(12))
            isVerticalScrollBarEnabled = false
            selector = android.graphics.drawable.ColorDrawable(Color.TRANSPARENT)
            adapter = this@LauncherActivity.adapter
            setOnItemClickListener { _, _, position, _ ->
                if (screen == Screen.CHOOSE) toggleInFolder(shown[position]) else launch(shown[position])
            }
            setOnItemLongClickListener { _, _, position, _ ->
                if (screen != Screen.CHOOSE) openAppMenu(shown[position])
                true
            }
        }
        empty = text(20f).apply { maxLines = 4; ellipsize = null }
        rail = IndexRail(this).apply {
            contentDescription = getString(R.string.index_rail)
            onLetter = { letter ->
                val i = shown.indexOfFirst { it.section == letter }
                if (i >= 0) grid.setSelection(i)
            }
        }
        list = LinearLayout(this).apply {
            addView(FrameLayout(context).apply {
                addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
                addView(empty, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(rail, LinearLayout.LayoutParams(dp(28), MATCH_PARENT))
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(FrameLayout(context).apply {
                addView(title, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
                addView(search, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER_VERTICAL))
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)))
            addView(defaultPrompt, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(10) })
            addView(done, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { bottomMargin = dp(10) })
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            files = FileScreen(this@LauncherActivity)
            addView(files.view, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(buildPredictions(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            panelView = ScrollView(context).apply { isVerticalScrollBarEnabled = false }
            addView(panelView, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        val lower = FrameLayout(this).apply {
            addView(bottomElbow, FrameLayout.LayoutParams(MATCH_PARENT, dp(68), Gravity.TOP))
            addView(side, FrameLayout.LayoutParams(column, MATCH_PARENT).apply { topMargin = dp(68) + gap })
            addView(content, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT).apply {
                topMargin = bar.toInt() + dp(6)
                marginStart = column + dp(12)
                marginEnd = dp(8)
            })
        }
        frame.addView(lower, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        keyboard = KeyboardView(this).apply { onKey = ::onKey }
        frame.addView(keyboard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = gap })
        return frame
    }

    /** The predicted apps, at the bottom of the home screen so that the pinned ones stay where they are. */
    private fun buildPredictions(): View {
        predictedLine = BlockView(this)
        predictedTitle = text(17f).apply { setText(R.string.predicted) }
        learning = text(16f).apply { maxLines = 3; setText(R.string.learning) }
        predictedRows = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val columns = if (resources.configuration.screenWidthDp >= 600) PREDICTED else PREDICTED / 2
        repeat(PREDICTED / columns) {
            val row = LinearLayout(this)
            repeat(columns) { column ->
                val button = AppButton(this)
                button.asButton("") { button.app?.let { launch(it) } }
                button.setOnLongClickListener {
                    button.app?.let { openAppMenu(it, fromPrediction = true) }
                    true
                }
                predictedButtons += button
                row.addView(button, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    if (column > 0) marginStart = row.dp(8)
                })
            }
            predictedRows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = row.dp(8) })
        }
        predictions = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(6), 0, 0)
            addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(predictedLine, LinearLayout.LayoutParams(0, dp(8), 1f).apply { marginEnd = dp(8) })
                addView(predictedTitle)
            })
            addView(learning, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(predictedRows)
        }
        return predictions
    }

    internal fun text(size: Float) = TextView(this).apply {
        typeface = LcarsFont.get(context)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(size))
        includeFontPadding = false
        isAllCaps = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    internal fun View.asButton(description: String, action: () -> Unit) {
        contentDescription = description
        isClickable = true
        isFocusable = true
        setOnClickListener { action() }
        accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(
                host: View, info: android.view.accessibility.AccessibilityNodeInfo,
            ) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.className = android.widget.Button::class.java.name
            }
        }
    }

    private fun nav(text: Int, action: () -> Unit) = BlockView(this).apply {
        label = getString(text)
        asButton(label, action)
    }

    /** Keeps everything clear of the status bar, navigation bar, notch and keyboard. */
    private fun applyInsets() {
        if (Build.VERSION.SDK_INT < 30) return // The window is already fitted for us.
        window.setDecorFitsSystemWindows(false)
        root.setOnApplyWindowInsetsListener { v, insets ->
            val i = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime(),
            )
            v.setPadding(i.left, i.top, i.right, i.bottom)
            WindowInsets.CONSUMED
        }
    }

    private fun applyPalette() {
        topElbow.palette = palette
        bottomElbow.palette = palette
        keyboard.palette = palette
        done.color = palette.highlight
        defaultPrompt.color = palette.highlight
        rail.color = palette.text
        predictedLine.color = palette.secondary
        for (t in listOf(clock, title, predictedTitle)) t.setTextColor(palette.text)
        for (t in listOf(date, stardate, empty, learning)) t.setTextColor(palette.secondary)
        search.setTextColor(palette.text)
        search.setHintTextColor(palette.secondary)
        colorNav()
        showPredictions()
        showPanel()
        if (screen == Screen.FILES) files.paletteChanged()
        adapter.notifyDataSetChanged()
    }

    private fun colorNav() {
        fun shade(active: Boolean, normal: Int) = if (active) Color.WHITE else normal
        // A panel with a control of its own, such as Setup, takes the highlight from the screen under it.
        val origin = panels.firstOrNull()?.origin
        val current = if (origin == null) screen else null
        navSearch.color = shade(current == Screen.SEARCH, palette.secondary)
        navSetup.color = shade(origin === navSetup, palette.buttons[4])
        navFiles.color = shade(current == Screen.FILES, palette.highlight)
        navApps.color = shade(current == Screen.APPS, palette.buttons[3])
        navHome.color = shade(current == Screen.HOME, palette.primary)
        addFolder.color = palette.primary
        showFolderButtons()
    }

    // ---- Folders ----

    private fun openFolder(): Folder? = repo.folders.firstOrNull { it.id == folderId }

    private fun showFolderButtons() {
        folderList.removeAllViews()
        folderList.addView(addFolder, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val inFolder = (screen == Screen.FOLDER || screen == Screen.CHOOSE) && panels.firstOrNull()?.origin == null
        for (folder in repo.folders) {
            val block = BlockView(this).apply {
                label = folder.name
                color = if (inFolder && folder.id == folderId) Color.WHITE else folderColor(folder)
                asButton(folder.name) {
                    folderId = folder.id
                    show(Screen.FOLDER)
                }
                setOnLongClickListener {
                    openFolderMenu(folder)
                    true
                }
            }
            folderList.addView(block, LinearLayout.LayoutParams(MATCH_PARENT, root.dp(52)).apply { topMargin = root.dp(5) })
        }
    }

    private fun folderColor(folder: Folder) = palette.buttons[Math.floorMod(folder.color, palette.buttons.size)]

    /** Asks for a name, then opens the new folder. With no [firstApp], goes on to choosing its apps. */
    private fun createFolder(firstApp: AppEntry? = null) = askName(getString(R.string.new_folder), "") { name ->
        val folders = repo.folders
        // The next color along, so neighbors differ.
        val color = (folders.lastOrNull()?.color ?: 0) + 1
        val folder = Folder(UUID.randomUUID().toString(), name, color, listOfNotNull(firstApp?.key))
        repo.folders = folders + folder
        folderId = folder.id
        show(if (firstApp == null) Screen.CHOOSE else Screen.FOLDER)
    }

    private fun toggleInFolder(app: AppEntry) {
        val folder = openFolder() ?: return show(Screen.HOME)
        repo.updateFolder(folder.id) { it.copy(apps = if (app.key in it.apps) it.apps - app.key else it.apps + app.key) }
        adapter.notifyDataSetChanged()
    }

    private fun openFolderMenu(folder: Folder) {
        openPanel(Panel({ repo.folders.firstOrNull { it.id == folder.id }?.name.orEmpty() }) { folderItems(folder.id) })
    }

    private fun folderItems(id: String): List<Item> {
        val folders = repo.folders
        val index = folders.indexOfFirst { it.id == id }
        val folder = folders.getOrNull(index) ?: return emptyList()
        val items = mutableListOf<Item>()
        items += Item(getString(R.string.choose_apps)) { folderId = id; show(Screen.CHOOSE) }
        items += Item(getString(R.string.rename), stays = true) {
            askName(getString(R.string.rename), folder.name) { name ->
                repo.updateFolder(id) { it.copy(name = name) }
                foldersChanged()
            }
        }
        items += Item(getString(R.string.change_color), stays = true, color = folderColor(folder)) {
            repo.updateFolder(id) { it.copy(color = (it.color + 1) % palette.buttons.size) }
            foldersChanged()
        }
        fun move(step: Int) {
            repo.folders = moved(folders, folder, step)
            foldersChanged()
        }
        if (index > 0) items += Item(getString(R.string.move_up), stays = true) { move(-1) }
        if (index < folders.lastIndex) items += Item(getString(R.string.move_down), stays = true) { move(1) }
        items += Item(getString(R.string.delete_folder), stays = true) {
            openPanel(Panel({ getString(R.string.delete_folder_title, folder.name) }) {
                listOf(Item(getString(R.string.delete_folder_confirm)) {
                    repo.folders = repo.folders.filter { it.id != id }
                    if (folderId == id && (screen == Screen.FOLDER || screen == Screen.CHOOSE)) show(Screen.HOME)
                    else foldersChanged()
                })
            })
        }
        return items
    }

    private fun openAddToFolder(app: AppEntry) {
        openPanel(Panel({ app.label }) {
            repo.folders.filter { app.key !in it.apps }.map { folder ->
                Item(folder.name, color = folderColor(folder)) {
                    repo.updateFolder(folder.id) { it.copy(apps = it.apps + app.key) }
                    refresh()
                }
            } + Item(getString(R.string.new_folder), stays = true) { createFolder(app) }
        })
    }

    private fun foldersChanged() {
        showFolderButtons()
        refresh()
    }

    // ---- Screens ----

    private fun show(requested: Screen) {
        // The folder can be gone, for example after a restart.
        val needsFolder = requested == Screen.FOLDER || requested == Screen.CHOOSE
        val next = if (needsFolder && openFolder() == null) Screen.HOME else requested
        screen = next
        panels.clear()
        showPanel()
        // Every search starts with the LCARS keys, even if the last one used Android's keyboard.
        search.showSoftInputOnFocus = false
        hideAndroidKeyboard()
        search.setText("")
        if (next == Screen.HOME) updatePredictions()
        colorNav()
        refresh()
        if (next == Screen.SEARCH) search.requestFocus()
        if (next == Screen.FILES) files.start()
        grid.setSelection(0)
    }

    private fun hideAndroidKeyboard() {
        service<InputMethodManager>().hideSoftInputFromWindow(root.windowToken, 0)
    }

    /** Shows the parts that belong to the current screen, or to the panel in front of it. */
    internal fun arrange() {
        fun View.showIf(visible: Boolean) { visibility = if (visible) View.VISIBLE else View.GONE }
        val panel = panels.lastOrNull()
        val current = if (panel == null) screen else null
        val searching = current == Screen.SEARCH
        val short = resources.configuration.screenHeightDp < 480
        // The clock makes room for the results while searching, and always on a phone on its side.
        upper.showIf(!searching && !short)
        for (button in listOf(navSetup, navApps)) button.showIf(!searching || !short)
        // With the keyboard open, a small phone has no room for a fifth control.
        navFiles.showIf(!searching || resources.configuration.screenHeightDp >= 740)
        keyboard.showIf(searching && !search.showSoftInputOnFocus)
        search.showIf(searching)
        title.showIf(!searching)
        title.text = panel?.heading?.invoke() ?: when (screen) {
            Screen.HOME -> getString(R.string.title_home)
            Screen.FOLDER -> openFolder()?.name
            Screen.CHOOSE -> getString(R.string.title_choose, openFolder()?.name)
            Screen.FILES -> files.title
            else -> getString(R.string.title_apps)
        }
        done.showIf(current == Screen.CHOOSE)
        defaultPrompt.showIf(panel == null && !isHomeApp)
        list.showIf(panel == null && screen != Screen.FILES)
        files.view.showIf(current == Screen.FILES)
        panelView.showIf(panel != null)
        rail.showIf(current == Screen.APPS || current == Screen.CHOOSE)
        empty.showIf(loaded && shown.isEmpty())
        predictions.showIf(current == Screen.HOME && loaded && repo.predicting)
    }

    private fun reload() {
        worker.execute {
            val fresh = repo.loadApps()
            repo.pinDefaultsOnce(fresh)
            main.post {
                if (isDestroyed) return@post
                apps = fresh
                loaded = true
                updatePredictions()
                refresh()
            }
        }
    }

    private fun listedApps(): List<AppEntry> {
        val hidden = repo.hidden
        return if (showHidden) apps else apps.filter { it.key !in hidden }
    }

    private fun refresh() {
        val listed = listedApps()
        shown = when (screen) {
            Screen.HOME -> {
                val byKey = apps.associateBy { it.key }
                repo.pinned.mapNotNull { byKey[it] }
            }
            Screen.APPS, Screen.CHOOSE -> listed
            Screen.FOLDER -> {
                val byKey = apps.associateBy { it.key }
                openFolder()?.apps.orEmpty().mapNotNull { byKey[it] }
            }
            Screen.FILES -> emptyList()
            Screen.SEARCH -> search(listed, search.text.toString())
        }
        search.completion = if (screen == Screen.SEARCH) completionOf(shown.firstOrNull(), search.text.toString()) else ""
        updateKeys()
        rail.letters = shown.map { it.section }.distinct()
        empty.setText(
            when (screen) {
                Screen.HOME -> R.string.empty_home
                Screen.FOLDER -> R.string.empty_folder
                else -> R.string.empty_search
            },
        )
        showPredictions()
        arrange()
        adapter.notifyDataSetChanged()
    }

    // ---- Predictions ----

    /** Works out which apps are likely now. One that is still likely keeps its place. */
    private fun updatePredictions() {
        val hidden = repo.hidden
        val never = repo.unpredicted
        val candidates = apps.map { it.key }.filterTo(mutableSetOf()) { it !in hidden && it !in never }
        val likely = predict(repo.usage.all().filterKeys { it in candidates }, LocalDateTime.now(), PREDICTED)
        predicted = keepPlaces(predicted, likely)
        showPredictions()
    }

    private fun showPredictions() {
        val byKey = apps.associateBy { it.key }
        val entries = predicted.mapNotNull { byKey[it] }
        learning.visibility = if (entries.isEmpty()) View.VISIBLE else View.GONE
        predictedRows.visibility = if (entries.isEmpty()) View.GONE else View.VISIBLE
        predictedButtons.forEachIndexed { i, button ->
            val app = entries.getOrNull(i)
            button.visibility = if (app == null) View.INVISIBLE else View.VISIBLE
            if (app == null) return@forEachIndexed
            bindApp(button, app, dimmed = false)
            button.contentDescription = getString(R.string.predicted_app, app.label)
        }
    }

    private fun openPredictionSetup() = openPanel(Panel({ getString(R.string.predictions) }) {
        val on = repo.predicting
        listOf(
            Item(getString(if (on) R.string.predictions_off else R.string.predictions_on), stays = true) {
                repo.predicting = !on
                updatePredictions()
            },
            Item(getString(R.string.forget_usage), stays = true) {
                openPanel(Panel({ getString(R.string.forget_usage_title) }) {
                    listOf(Item(getString(R.string.forget_usage_confirm)) {
                        repo.usage.forgetAll()
                        updatePredictions()
                    })
                })
            },
        )
    })

    // ---- Search keyboard ----

    /** Turns off each key that leads nowhere: with the text so far, no app name continues that way. */
    private fun updateKeys() {
        if (screen != Screen.SEARCH) return
        val listed = listedApps()
        val typed = search.text.isNotEmpty()
        keyboard.live = keyboard.rows.flatten().filterTo(mutableSetOf()) { key ->
            when (key.action) {
                KeyAction.TEXT -> leadsToApp(listed, search.textWith(key.text))
                KeyAction.CLEAR, KeyAction.DELETE -> typed
                KeyAction.OPEN -> search.text.isNotBlank() && shown.isNotEmpty()
                KeyAction.ANDROID_KEYBOARD -> true
            }
        }
    }

    private fun onKey(key: Key) {
        val text = search.text
        when (key.action) {
            KeyAction.TEXT -> {
                val start = minOf(search.selectionStart, search.selectionEnd).coerceAtLeast(0)
                val end = maxOf(search.selectionStart, search.selectionEnd).coerceAtLeast(0)
                text.replace(start, end, key.text)
            }
            KeyAction.DELETE -> {
                search.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DEL))
                search.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DEL))
            }
            KeyAction.CLEAR -> text.clear()
            KeyAction.OPEN -> openTopMatch()
            KeyAction.ANDROID_KEYBOARD -> {
                search.showSoftInputOnFocus = true
                arrange()
                service<InputMethodManager>().showSoftInput(search, 0)
            }
        }
    }

    /** With nothing typed, the top of the list is only the first app in the alphabet, so do nothing. */
    private fun openTopMatch() {
        if (search.text.isNotBlank()) shown.firstOrNull()?.let { launch(it) }
    }

    // ---- Actions ----

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        swipes.onTouchEvent(event)
        return super.dispatchTouchEvent(event)
    }

    /** Swipe up on the home screen for all apps; swipe down at the top of them to return. */
    private val swipes by lazy {
        GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            private var atTop = false
            private var atBottom = false

            override fun onDown(e: MotionEvent): Boolean {
                atTop = !grid.canScrollVertically(-1)
                atBottom = !grid.canScrollVertically(1)
                return false
            }

            override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
                val distance = e2.y - (e1 ?: return false).y
                if (abs(vy) < abs(vx) * 1.5f || abs(distance) < root.dp(80f)) return false
                val onRail = rail.visibility == View.VISIBLE && e1.x > root.width - root.dp(40f)
                val onFolders = e1.x < root.dp(68f)
                if (onRail || onFolders || panels.isNotEmpty()) return false
                if (screen == Screen.HOME && distance < 0 && atBottom) show(Screen.APPS)
                else if (screen == Screen.APPS && distance > 0 && atTop) show(Screen.HOME)
                return false
            }
        })
    }

    private fun launch(app: AppEntry) = attempt(app) {
        repo.launch(app)
        if (repo.predicting && app.key !in repo.unpredicted) repo.usage.record(app.key, LocalDateTime.now())
    }

    /** An app can be removed or suspended between drawing it and tapping it. */
    private fun attempt(app: AppEntry, action: () -> Unit) {
        try {
            action()
        } catch (e: RuntimeException) {
            Toast.makeText(this, getString(R.string.launch_failed, app.label), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppMenu(app: AppEntry, fromPrediction: Boolean = false) =
        openPanel(Panel({ app.label }) { appItems(app, fromPrediction) })

    private fun appItems(app: AppEntry, fromPrediction: Boolean): List<Item> {
        val items = mutableListOf<Item>()
        val pinned = repo.pinned
        val folder = if (screen == Screen.FOLDER) openFolder() else null
        if (folder != null) {
            val order = shown.map { it.key }
            val i = order.indexOf(app.key)
            fun move(step: Int) {
                repo.updateFolder(folder.id) { it.copy(apps = moved(it.apps, app.key, step, order)) }
                refresh()
            }
            if (i > 0) items += Item(getString(R.string.move_earlier), stays = true) { move(-1) }
            if (i < order.lastIndex) items += Item(getString(R.string.move_later), stays = true) { move(1) }
            items += Item(getString(R.string.remove_from_folder)) {
                repo.updateFolder(folder.id) { it.copy(apps = it.apps - app.key) }
                refresh()
            }
        } else {
            items += Item(getString(R.string.add_to_folder), stays = true) { openAddToFolder(app) }
        }
        if (app.key in pinned) {
            if (screen == Screen.HOME && !fromPrediction) {
                val order = shown.map { it.key }
                val i = order.indexOf(app.key)
                if (i > 0) items += Item(getString(R.string.move_earlier), stays = true) { repo.pinned = moved(pinned, app.key, -1, order); refresh() }
                if (i < order.lastIndex) {
                    items += Item(getString(R.string.move_later), stays = true) { repo.pinned = moved(pinned, app.key, 1, order); refresh() }
                }
            }
            items += Item(getString(R.string.unpin)) { repo.pinned = pinned - app.key; refresh() }
        } else {
            items += Item(getString(R.string.pin)) { repo.pinned = pinned + app.key; refresh() }
        }
        if (screen == Screen.APPS || screen == Screen.SEARCH) {
            val hidden = repo.hidden
            items += if (app.key in hidden) {
                Item(getString(R.string.unhide)) { repo.hidden = hidden - app.key; refresh() }
            } else {
                Item(getString(R.string.hide)) { repo.hidden = hidden + app.key; refresh() }
            }
        }
        if (app.key in repo.unpredicted) {
            items += Item(getString(R.string.predict_app)) { repo.unpredicted -= app.key }
        } else if (fromPrediction) {
            items += Item(getString(R.string.unpredict_app)) {
                repo.unpredicted += app.key
                repo.usage.forget(app.key)
                updatePredictions()
            }
        }
        items += Item(getString(R.string.app_info)) { attempt(app) { repo.showInfo(app) } }
        if (!app.isSystem) {
            items += Item(getString(R.string.uninstall)) { attempt(app) { startActivity(repo.uninstallIntent(app)) } }
        }
        return items
    }

    /** Opens a panel that has its own control, in place of any other. */
    private fun openMainPanel(panel: Panel) {
        panels.clear()
        openPanel(panel)
    }

    private fun openSetup() = openMainPanel(Panel({ getString(R.string.nav_setup) }, origin = navSetup) {
        listOf(
            Item(getString(R.string.color_scheme, palette.name), stays = true) { openColors() },
            Item(getString(R.string.predictions), stays = true) { openPredictionSetup() },
            Item(getString(if (showHidden) R.string.stop_showing_hidden else R.string.show_hidden)) {
                showHidden = !showHidden
                show(Screen.APPS)
            },
            Item(getString(if (isHomeApp) R.string.change_home else R.string.set_default), stays = true) { openHomeSettings() },
            Item(getString(R.string.android_settings), stays = true) { startActivity(Intent(Settings.ACTION_SETTINGS)) },
            Item(getString(R.string.about), stays = true) { openPanel(aboutPanel(null)) },
        )
    })

    /** Each scheme is a button in its own colors, and the one in use is white. Picking one shows it at once. */
    private fun openColors() = openPanel(Panel({ getString(R.string.colors) }) {
        Palette.ALL.mapIndexed { i, scheme ->
            Item(
                scheme.name,
                stays = true,
                color = if (scheme === palette) Color.WHITE else scheme.primary,
                swatches = listOf(scheme.primary, scheme.secondary, scheme.highlight, scheme.buttons[3], scheme.buttons[4]),
            ) {
                repo.paletteIndex = i
                palette = scheme
                applyPalette()
            }
        }
    })

    private fun aboutPanel(origin: View?): Panel {
        val version = packageManager.getPackageInfo(packageName, 0).versionName
        val notes = listOf(
            R.string.about_manifesto, R.string.about_author, R.string.about_trademarks, R.string.about_affiliation,
            R.string.about_okuda, R.string.about_warranty, R.string.about_font,
        ).map(::getString)
        return Panel({ getString(R.string.about_version, version) }, notes, origin = origin) {
            listOf(
                Item(getString(R.string.read_manifesto), stays = true) { openLink(R.string.manifesto_url) },
                Item(getString(R.string.source_code), stays = true) { openLink(R.string.source_url) },
                Item(getString(R.string.font_license), stays = true) {
                    val license = resources.openRawResource(R.raw.antonio_ofl).bufferedReader().use { it.readText() }
                    openPanel(Panel({ getString(R.string.font_license) }, listOf(license)) { emptyList() })
                },
            )
        }
    }

    private fun openLink(url: Int) {
        val link = getString(url)
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        } catch (e: RuntimeException) {
            // No browser, or one that is turned off.
            Toast.makeText(this, getString(R.string.launch_failed, link), Toast.LENGTH_LONG).show()
        }
    }

    /** Asks for a name in the main display. The cursor starts after the first [cursor] letters. */
    internal fun askName(
        heading: String, current: String, hint: Int = R.string.folder_name_hint, limit: Int = 24,
        cursor: Int = current.length, onName: (String) -> Unit,
    ) {
        val input = EditText(this).apply {
            typeface = LcarsFont.get(context)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(24f))
            setText(current)
            setHint(hint)
            setTextColor(palette.text)
            setHintTextColor(palette.secondary)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            filters = arrayOf(android.text.InputFilter.LengthFilter(limit))
            setSelection(cursor.coerceAtMost(text.length))
        }
        fun save() {
            val name = input.text.toString().trim()
            if (name.isNotEmpty()) onName(name)
        }
        input.setOnEditorActionListener { _, _, _ ->
            closePanels()
            save()
            true
        }
        openPanel(Panel({ heading }, input = input) { listOf(Item(getString(R.string.save)) { save() }) })
        input.requestFocus()
        input.post { service<InputMethodManager>().showSoftInput(input, 0) }
    }

    // ---- Panels ----

    internal fun openPanel(panel: Panel) {
        panels += panel
        panelsChanged()
    }

    private fun closePanel() {
        panels.removeAt(panels.lastIndex)
        panelsChanged()
    }

    private fun closePanels() {
        panels.clear()
        panelsChanged()
    }

    private fun panelsChanged() {
        hideAndroidKeyboard()
        colorNav()
        showPanel()
        arrange()
        panelView.scrollTo(0, 0)
        if (panels.isEmpty() && screen == Screen.SEARCH) search.requestFocus()
    }

    /** Fills the main display with the open panel's controls. */
    private fun showPanel() {
        panelView.removeAllViews()
        val panel = panels.lastOrNull() ?: return
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, dp(12))
        }
        for (note in panel.notes) box.addView(text(16f).apply {
            text = note
            isAllCaps = false
            maxLines = Int.MAX_VALUE
            ellipsize = null
            setLineSpacing(0f, 1.15f)
            setTextColor(palette.secondary)
            setPadding(dp(4), 0, dp(4), dp(10))
        })
        panel.input?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            box.addView(it)
        }
        fun add(label: String, color: Int, swatches: List<Int> = emptyList(), action: () -> Unit) {
            val row = LinearLayout(this)
            for (swatch in swatches) row.addView(BlockView(this).apply {
                this.color = swatch
            }, LinearLayout.LayoutParams(row.dp(14), MATCH_PARENT).apply { marginEnd = row.dp(4) })
            row.addView(BlockView(this, rounded = true).apply {
                this.label = label
                this.color = color
                asButton(label, action)
            }, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, box.dp(54)).apply { bottomMargin = box.dp(8) })
        }
        panel.items().forEachIndexed { i, item ->
            add(item.label, item.color ?: palette.buttons[i % palette.buttons.size], item.swatches) { press(panel, item) }
        }
        add(getString(if (panels.size > 1) R.string.back else R.string.close), palette.highlight) { closePanel() }
        panelView.addView(box)
        if (Build.VERSION.SDK_INT >= 28) panelView.accessibilityPaneTitle = panel.heading()
    }

    private fun press(panel: Panel, item: Item) {
        if (!item.stays) closePanels()
        item.action()
        // Still the same panel: its labels may have changed.
        if (item.stays && panels.lastOrNull() === panel) {
            showPanel()
            arrange()
        }
    }

    private fun isDefaultHome(): Boolean {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val current = packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
        return current?.activityInfo?.packageName == packageName
    }

    private fun openHomeSettings() {
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (e: RuntimeException) {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    // ---- Live status ----

    private fun updateClock() {
        val now = Calendar.getInstance()
        val locale = Locale.getDefault()
        clock.text = DateFormat.getTimeFormat(this).format(now.time)
        date.text = DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEMMMdyyyy"), now)
        stardate.text = getString(R.string.stardate, stardate(LocalDateTime.now()))
    }

    private val clockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = updateClock()
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            if (level < 0 || scale <= 0) return
            val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            val percent = level * 100 / scale
            topElbow.battery = Battery(percent, charging)
            topElbow.contentDescription =
                getString(if (charging) R.string.power_charging else R.string.power, percent)
        }
    }

    private val fileJobListener: (String?) -> Unit = { files.jobChanged(it) }

    private val packageCallback = object : LauncherApps.Callback() {
        private fun changed() {
            repo.clearIcons()
            reload()
        }

        override fun onPackageRemoved(packageName: String, user: UserHandle) = changed()
        override fun onPackageAdded(packageName: String, user: UserHandle) = changed()
        override fun onPackageChanged(packageName: String, user: UserHandle) = changed()
        override fun onPackagesAvailable(names: Array<String>, user: UserHandle, replacing: Boolean) = changed()
        override fun onPackagesUnavailable(names: Array<String>, user: UserHandle, replacing: Boolean) = changed()
    }

    private inner class AppAdapter : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val view = recycled as? AppButton ?: AppButton(this@LauncherActivity)
            val app = shown[position]
            val choosing = screen == Screen.CHOOSE
            val chosen = choosing && app.key in openFolder()?.apps.orEmpty()
            val dimmed = if (choosing) !chosen else app.key in repo.hidden
            bindApp(view, app, dimmed)
            if (choosing) {
                view.contentDescription =
                    getString(if (chosen) R.string.in_folder else R.string.not_in_folder, app.label)
            }
            return view
        }
    }

    private fun bindApp(view: AppButton, app: AppEntry, dimmed: Boolean) {
        view.bind(app, palette.colorFor(app.component.packageName), dimmed)
        view.icon = repo.cachedIcon(app)
        if (view.icon != null) return
        val size = view.dp(38)
        iconWorker.execute {
            val icon = runCatching { repo.loadIcon(app, size) }.getOrNull() ?: return@execute
            main.post { if (view.app === app) view.icon = icon }
        }
    }

    private companion object {
        /** How many apps the home screen predicts. */
        const val PREDICTED = 4
    }
}
