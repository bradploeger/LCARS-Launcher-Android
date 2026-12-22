package app.lcars.launcher

import android.app.Activity
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.graphics.Color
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
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDateTime
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class LauncherActivity : Activity() {
    private enum class Screen { HOME, APPS, SEARCH }

    private lateinit var repo: AppRepository
    private lateinit var launcherApps: LauncherApps
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val iconWorker = Executors.newFixedThreadPool(2)

    private var apps: List<AppEntry> = emptyList()
    private var loaded = false
    private var shown: List<AppEntry> = emptyList()
    private var screen = Screen.HOME
    private var showHidden = false
    private var palette = Palette.ALL[0]
    private var panel: Dialog? = null

    private lateinit var root: LinearLayout
    private lateinit var topElbow: ElbowView
    private lateinit var bottomElbow: ElbowView
    private lateinit var idBlock: BlockView
    private lateinit var filler: BlockView
    private lateinit var navHome: BlockView
    private lateinit var navApps: BlockView
    private lateinit var navSearch: BlockView
    private lateinit var navSetup: BlockView
    private lateinit var defaultPrompt: BlockView
    private lateinit var clock: TextView
    private lateinit var date: TextView
    private lateinit var stardate: TextView
    private lateinit var power: TextView
    private lateinit var title: TextView
    private lateinit var search: EditText
    private lateinit var empty: TextView
    private lateinit var grid: GridView
    private lateinit var rail: IndexRail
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
        show(savedInstanceState?.getString("screen")?.let { Screen.valueOf(it) } ?: Screen.HOME)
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
    }

    override fun onResume() {
        super.onResume()
        defaultPrompt.visibility = if (isDefaultHome()) View.GONE else View.VISIBLE
    }

    override fun onStop() {
        unregisterReceiver(clockReceiver)
        unregisterReceiver(batteryReceiver)
        super.onStop()
    }

    override fun onDestroy() {
        launcherApps.unregisterCallback(packageCallback)
        panel?.dismiss()
        worker.shutdown()
        iconWorker.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("screen", screen.name)
    }

    /** The Home button or gesture, pressed while the launcher is already open. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        panel?.dismiss()
        show(Screen.HOME)
        grid.smoothScrollToPosition(0)
    }

    /** Back leaves the app list or search, and does nothing on the home screen. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (screen != Screen.HOME) show(Screen.HOME)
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
        idBlock = BlockView(this).apply { label = "LCARS" }
        val status = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
        }
        clock = text(54f).also { status.addView(it) }
        date = text(17f).also { status.addView(it) }
        stardate = text(17f).also { status.addView(it) }
        power = text(17f).also { status.addView(it) }
        val upper = FrameLayout(this).apply {
            addView(topElbow, FrameLayout.LayoutParams(MATCH_PARENT, dp(84), Gravity.BOTTOM))
            addView(idBlock, FrameLayout.LayoutParams(column, MATCH_PARENT).apply { bottomMargin = dp(84) + gap })
            addView(status, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                marginStart = column + dp(16)
                marginEnd = dp(12)
                bottomMargin = bar.toInt() + dp(8)
            })
            // A short screen, such as a phone on its side, needs the room for apps.
            visibility = if (resources.configuration.screenHeightDp < 480) View.GONE else View.VISIBLE
        }
        frame.addView(upper, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = gap })

        // Lower section: side column with the controls, and the apps.
        bottomElbow = ElbowView(this, top = true, columnWidth = column.toFloat(), barHeight = bar)
        filler = BlockView(this).apply { label = "47-1701" }
        navHome = nav(R.string.nav_home) { show(Screen.HOME) }
        navApps = nav(R.string.nav_apps) { show(Screen.APPS) }
        navSearch = nav(R.string.nav_search) { show(Screen.SEARCH) }
        navSetup = nav(R.string.nav_setup) { openSetup() }
        val side = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(filler, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            for (button in listOf(navSearch, navSetup, navApps, navHome)) {
                addView(button, LinearLayout.LayoutParams(MATCH_PARENT, dp(56)).apply { topMargin = gap })
            }
        }

        title = text(26f).apply { gravity = Gravity.END }
        search = EditText(this).apply {
            typeface = LcarsFont.get(context)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(24f))
            setHint(R.string.search_hint)
            background = null
            setPadding(0, 0, 0, 0)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_GO or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setOnEditorActionListener { _, _, _ ->
                shown.firstOrNull()?.let { launch(it) }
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
            setOnItemClickListener { _, _, position, _ -> launch(shown[position]) }
            setOnItemLongClickListener { _, _, position, _ ->
                openAppMenu(shown[position])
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
        val list = LinearLayout(this).apply {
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
            addView(list, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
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
        return frame
    }

    private fun text(size: Float) = TextView(this).apply {
        typeface = LcarsFont.get(context)
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sp(size))
        includeFontPadding = false
        isAllCaps = true
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun View.asButton(description: String, action: () -> Unit) {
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
        idBlock.color = palette.highlight
        filler.color = palette.primary
        defaultPrompt.color = palette.highlight
        rail.color = palette.text
        for (t in listOf(clock, title)) t.setTextColor(palette.text)
        for (t in listOf(date, stardate, power, empty)) t.setTextColor(palette.secondary)
        search.setTextColor(palette.text)
        search.setHintTextColor(palette.secondary)
        colorNav()
        adapter.notifyDataSetChanged()
    }

    private fun colorNav() {
        fun shade(active: Boolean, normal: Int) = if (active) Color.WHITE else normal
        navSearch.color = shade(screen == Screen.SEARCH, palette.secondary)
        navSetup.color = palette.buttons[4]
        navApps.color = shade(screen == Screen.APPS, palette.buttons[3])
        navHome.color = shade(screen == Screen.HOME, palette.primary)
    }

    // ---- Screens ----

    private fun show(next: Screen) {
        screen = next
        val keyboard = service<InputMethodManager>()
        val searching = next == Screen.SEARCH
        search.visibility = if (searching) View.VISIBLE else View.GONE
        title.visibility = if (searching) View.GONE else View.VISIBLE
        search.setText("")
        if (searching) {
            search.requestFocus()
            search.post { keyboard.showSoftInput(search, 0) }
        } else {
            keyboard.hideSoftInputFromWindow(root.windowToken, 0)
        }
        title.setText(if (next == Screen.HOME) R.string.title_home else R.string.title_apps)
        colorNav()
        refresh()
        grid.setSelection(0)
    }

    private fun reload() {
        worker.execute {
            val fresh = repo.loadApps()
            repo.pinDefaultsOnce(fresh)
            main.post {
                if (isDestroyed) return@post
                apps = fresh
                loaded = true
                refresh()
            }
        }
    }

    private fun refresh() {
        val hidden = repo.hidden
        val listed = if (showHidden) apps else apps.filter { it.key !in hidden }
        shown = when (screen) {
            Screen.HOME -> {
                val byKey = apps.associateBy { it.key }
                repo.pinned.mapNotNull { byKey[it] }
            }
            Screen.APPS -> listed
            Screen.SEARCH -> search(listed, search.text.toString())
        }
        rail.visibility = if (screen == Screen.APPS) View.VISIBLE else View.GONE
        rail.letters = shown.map { it.section }.distinct()
        empty.visibility = if (loaded && shown.isEmpty()) View.VISIBLE else View.GONE
        empty.setText(if (screen == Screen.HOME) R.string.empty_home else R.string.empty_search)
        adapter.notifyDataSetChanged()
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
                if (onRail) return false
                if (screen == Screen.HOME && distance < 0 && atBottom) show(Screen.APPS)
                else if (screen == Screen.APPS && distance > 0 && atTop) show(Screen.HOME)
                return false
            }
        })
    }

    private fun launch(app: AppEntry) = attempt(app) { repo.launch(app) }

    /** An app can be removed or suspended between drawing it and tapping it. */
    private fun attempt(app: AppEntry, action: () -> Unit) {
        try {
            action()
        } catch (e: RuntimeException) {
            Toast.makeText(this, getString(R.string.launch_failed, app.label), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openAppMenu(app: AppEntry) {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        val pinned = repo.pinned
        if (app.key in pinned) {
            if (screen == Screen.HOME) {
                val order = shown.map { it.key }
                val i = order.indexOf(app.key)
                if (i > 0) items += getString(R.string.move_earlier) to { repo.movePinned(app.key, -1, order); refresh() }
                if (i < order.lastIndex) {
                    items += getString(R.string.move_later) to { repo.movePinned(app.key, 1, order); refresh() }
                }
            }
            items += getString(R.string.unpin) to { repo.pinned = pinned - app.key; refresh() }
        } else {
            items += getString(R.string.pin) to { repo.pinned = pinned + app.key; refresh() }
        }
        if (screen != Screen.HOME) {
            val hidden = repo.hidden
            items += if (app.key in hidden) {
                getString(R.string.unhide) to { repo.hidden = hidden - app.key; refresh() }
            } else {
                getString(R.string.hide) to { repo.hidden = hidden + app.key; refresh() }
            }
        }
        items += getString(R.string.app_info) to { attempt(app) { repo.showInfo(app) } }
        if (!app.isSystem) {
            items += getString(R.string.uninstall) to { attempt(app) { startActivity(repo.uninstallIntent(app)) } }
        }
        openPanel(app.label, items)
    }

    private fun openSetup() {
        val home = getString(if (isDefaultHome()) R.string.change_home else R.string.set_default)
        val hiddenLabel = getString(if (showHidden) R.string.stop_showing_hidden else R.string.show_hidden)
        openPanel(
            getString(R.string.nav_setup),
            listOf(
                getString(R.string.color_scheme, palette.name) to {
                    repo.paletteIndex = (repo.paletteIndex + 1) % Palette.ALL.size
                    palette = Palette.ALL[repo.paletteIndex]
                    applyPalette()
                    openSetup()
                },
                hiddenLabel to { showHidden = !showHidden; show(Screen.APPS) },
                home to { openHomeSettings() },
                getString(R.string.android_settings) to { startActivity(Intent(Settings.ACTION_SETTINGS)) },
            ),
        )
    }

    private fun openPanel(heading: String, items: List<Pair<String, () -> Unit>>) {
        panel?.dismiss()
        val dialog = Dialog(this, R.style.Theme_Lcars_Panel)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        box.addView(text(26f).apply {
            text = heading
            setTextColor(palette.text)
            gravity = Gravity.END
            setPadding(0, 0, dp(4), dp(12))
        })
        fun add(label: String, color: Int, action: () -> Unit) {
            box.addView(BlockView(this, rounded = true).apply {
                this.label = label
                this.color = color
                asButton(label) { dialog.dismiss(); action() }
            }, LinearLayout.LayoutParams(MATCH_PARENT, box.dp(50)).apply { topMargin = box.dp(8) })
        }
        items.forEachIndexed { i, (label, action) -> add(label, palette.buttons[i % palette.buttons.size], action) }
        add(getString(R.string.close), palette.highlight) {}
        dialog.setContentView(android.widget.ScrollView(this).apply { addView(box) })
        dialog.window?.setLayout(minOf(root.dp(360), (resources.displayMetrics.widthPixels * 0.9f).toInt()), WRAP_CONTENT)
        dialog.show()
        panel = dialog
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
            power.text = getString(if (charging) R.string.power_charging else R.string.power, level * 100 / scale)
        }
    }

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
            view.bind(app, palette.colorFor(app.component.packageName), dimmed = app.key in repo.hidden)
            view.icon = repo.cachedIcon(app)
            if (view.icon == null) {
                val size = view.dp(38)
                iconWorker.execute {
                    val icon = runCatching { repo.loadIcon(app, size) }.getOrNull() ?: return@execute
                    main.post { if (view.app === app) view.icon = icon }
                }
            }
            return view
        }
    }
}
