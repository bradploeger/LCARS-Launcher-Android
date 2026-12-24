package app.lcars.launcher

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Insets
import android.graphics.Paint
import android.graphics.drawable.BitmapDrawable
import android.os.BatteryManager
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.EditText
import android.widget.GridView
import android.widget.ListView
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File
import java.time.LocalDateTime

/** Robolectric cannot answer whether the app has access to all files, so tests decide it here. */
@org.robolectric.annotation.Implements(android.os.Environment::class)
class FileAccessShadow : org.robolectric.shadows.ShadowEnvironment() {
    companion object {
        var allowed = false

        @JvmStatic
        @org.robolectric.annotation.Implementation
        fun isExternalStorageManager(): Boolean = allowed
    }
}

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-420dpi", shadows = [FileAccessShadow::class])
class LauncherTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val names = listOf(
        "Phone", "Messages", "Chrome", "Camera", "Gmail", "Calendar", "Maps", "Photos", "Spotify", "Play Store",
        "Settings", "Calculator", "Clock", "Contacts", "Drive", "Files by Google", "YouTube", "YouTube Music",
        "Netflix", "Bank of America Mobile Banking", "Weather", "Zoom", "Uber", "Élan", "1Password", "Slack",
    )

    @Before
    fun installApps() = names.forEach(::install)

    private fun install(name: String) {
        val info = ActivityInfo().apply {
            packageName = "com.example." + name.lowercase().filter { it in 'a'..'z' }
            this.name = "$packageName.Main"
            nonLocalizedLabel = name
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
        }
        // LauncherActivityInfo has no public constructor, and the hidden one changed over time.
        val user = Process.myUserHandle()
        val constructor = LauncherActivityInfo::class.java.declaredConstructors
            .first { it.parameterCount >= 2 }.apply { isAccessible = true }
        val launcherInfo = if (constructor.parameterCount == 3) {
            constructor.newInstance(context, info, user)
        } else {
            val internal = constructor.parameterTypes[1].declaredConstructors.first { it.parameterCount == 3 }
                .apply { isAccessible = true }.newInstance(info, null, user)
            constructor.newInstance(context, internal)
        } as LauncherActivityInfo
        shadowOf(context.getSystemService(LauncherApps::class.java)).addActivity(Process.myUserHandle(), launcherInfo)
    }

    private fun key(name: String) =
        AppRepository(context).loadApps().first { it.label == name }.key

    private lateinit var current: ActivityController<LauncherActivity>

    private fun start(): ActivityController<LauncherActivity> =
        Robolectric.buildActivity(LauncherActivity::class.java).setup().also { current = it; settle() }

    /** Lets the background app and icon loading finish. */
    private fun settle() = repeat(8) {
        Thread.sleep(30)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun <T : View> find(root: View, type: Class<T>, test: (T) -> Boolean = { true }): T? {
        if (type.isInstance(root) && test(type.cast(root)!!)) return type.cast(root)
        if (root is ViewGroup) for (i in 0 until root.childCount) find(root.getChildAt(i), type, test)?.let { return it }
        return null
    }

    private fun root(c: ActivityController<LauncherActivity>) = c.get().window.decorView
    private fun grid(c: ActivityController<LauncherActivity>) = find(root(c), GridView::class.java)!!
    private fun labels(c: ActivityController<LauncherActivity>) =
        (0 until grid(c).adapter.count).map { (grid(c).adapter.getItem(it) as AppEntry).label }

    private fun press(root: View, label: String) {
        find(root, BlockView::class.java) { it.label == label }!!.performClick()
        settle()
    }

    private fun shot(view: View, name: String) {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        File("build/screens").apply { mkdirs() }.resolve("$name.png").outputStream()
            .use { bitmap.compress(Bitmap.CompressFormat.PNG, 90, it) }
    }

    /** Test apps have no icons, so the screenshots use plain lettered ones. */
    private fun fakeIcons(c: ActivityController<LauncherActivity>) {
        val repo = LauncherActivity::class.java.getDeclaredField("repo").apply { isAccessible = true }.get(c.get())
        @Suppress("UNCHECKED_CAST")
        val icons = AppRepository::class.java.getDeclaredField("icons").apply { isAccessible = true }
            .get(repo) as LruCache<String, android.graphics.drawable.Drawable>
        for (app in AppRepository(context).loadApps()) {
            val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.HSVToColor(floatArrayOf(Math.floorMod(app.label.hashCode(), 360).toFloat(), 0.7f, 0.75f))
            Canvas(bitmap).apply {
                drawCircle(50f, 50f, 48f, paint)
                paint.color = Color.WHITE
                paint.textSize = 54f
                paint.textAlign = Paint.Align.CENTER
                drawText(app.label.take(1), 50f, 69f, paint)
            }
            icons.put(app.key, BitmapDrawable(context.resources, bitmap))
        }
        (grid(c).adapter as android.widget.BaseAdapter).notifyDataSetChanged()
        settle()
    }

    private fun pinSome() {
        AppRepository(context).pinned = names.take(11).map(::key)
    }

    @Test
    fun allAppsAreSortedWithDigitsLast() {
        val c = start()
        press(root(c), "Apps")
        val shown = labels(c)
        assertEquals(names.size, shown.size)
        assertEquals("1Password", shown.last())
        assertTrue(shown.indexOf("Drive") < shown.indexOf("Élan"))
        assertTrue(shown.indexOf("Élan") < shown.indexOf("Files by Google"))
    }

    @Test
    fun tappingAnAppLaunchesIt() {
        pinSome()
        val c = start()
        grid(c).performItemClick(null, 2, 2)
        // Robolectric does not record LauncherApps launches, so this only checks that no error is shown.
        assertEquals(0, org.robolectric.shadows.ShadowToast.shownToastCount())
    }

    @Test
    fun searchRanksNameStartsFirstAndIgnoresAccents() {
        val apps = AppRepository(context).loadApps()
        assertEquals(listOf("Maps"), search(apps, "map").map { it.label })
        assertEquals(listOf("Élan"), search(apps, "elan").map { it.label })
        assertEquals(listOf("YouTube Music"), search(apps, "music").map { it.label })
        assertEquals("Calculator", search(apps, "c").first().label)
    }

    @Test
    fun longPressMenuPinsMovesAndHides() {
        pinSome()
        val c = start()
        fun menu(position: Int): View {
            grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, position, 0)
            settle()
            return panel()
        }
        press(menu(0), "Move later")
        press(panel(), "Close")
        assertEquals(listOf("Messages", "Phone"), labels(c).take(2))
        press(menu(0), "Remove from home")
        assertEquals("Phone", labels(c).first())
        press(root(c), "Apps")
        val first = labels(c).first()
        press(menu(0), "Hide from app list")
        assertFalse(first in labels(c))
        press(root(c), "Setup")
        press(panel(), "Show hidden apps")
        assertTrue(first in labels(c))
    }

    @Test
    fun backAndHomeReturnToTheHomeScreen() {
        pinSome()
        val c = start()
        press(root(c), "Apps")
        @Suppress("DEPRECATION")
        c.get().onBackPressed()
        assertEquals(11, labels(c).size)
        @Suppress("DEPRECATION")
        c.get().onBackPressed()
        assertFalse(c.get().isFinishing)
        press(root(c), "Search")
        c.newIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME))
        settle()
        assertEquals(11, labels(c).size)
    }

    @Test
    fun rotationKeepsTheOpenScreen() {
        pinSome()
        val c = start()
        press(root(c), "Apps")
        c.recreate()
        settle()
        assertEquals(names.size, labels(c).size)
    }

    @Test
    @Config(sdk = [28])
    fun startsOnAndroid9() {
        val c = start()
        press(root(c), "Apps")
        press(root(c), "Search")
        c.pause().stop().destroy()
    }

    @Test
    fun contentStaysClearOfSystemBarsAndKeyboard() {
        val content = (start().get().findViewById<ViewGroup>(android.R.id.content)).getChildAt(0)
        fun apply(bottomType: Int, bottom: Int) = content.dispatchApplyWindowInsets(
            WindowInsets.Builder()
                .setInsets(WindowInsets.Type.statusBars(), Insets.of(0, 90, 0, 0))
                .setInsets(bottomType, Insets.of(0, 0, 0, bottom))
                .build(),
        )
        apply(WindowInsets.Type.navigationBars(), 60)
        assertEquals(listOf(90, 60), listOf(content.paddingTop, content.paddingBottom))
        apply(WindowInsets.Type.ime(), 800)
        assertEquals(listOf(90, 800), listOf(content.paddingTop, content.paddingBottom))
    }

    @Test
    fun swipeUpOpensAppsAndSwipeDownReturns() {
        pinSome()
        val c = start()
        fun swipe(from: Float, to: Float) {
            val begin = SystemClock.uptimeMillis()
            fun send(action: Int, step: Int) {
                val y = from + (to - from) * step / 10
                val event = MotionEvent.obtain(begin, begin + step * 16L, action, 600f, y, 0)
                c.get().dispatchTouchEvent(event)
                event.recycle()
            }
            send(MotionEvent.ACTION_DOWN, 0)
            for (step in 1..10) send(MotionEvent.ACTION_MOVE, step)
            send(MotionEvent.ACTION_UP, 10)
            settle()
        }
        swipe(1900f, 1000f)
        assertEquals(names.size, labels(c).size)
        swipe(1000f, 1900f)
        assertEquals(11, labels(c).size)
    }

    private fun keys(c: ActivityController<LauncherActivity>) = find(root(c), KeyboardView::class.java)!!
    private fun box(c: ActivityController<LauncherActivity>) = find(root(c), SearchBox::class.java)!!

    private fun touch(view: View, action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, action, x, y, 0).also { view.onTouchEvent(it); it.recycle() }
    }

    /** The middle of a key, worked out from the rows rather than from the view's own positions. */
    private fun middle(view: KeyboardView, match: (Key) -> Boolean): Pair<Float, Float> {
        val r = view.rows.indexOfFirst { row -> row.any(match) }
        val row = view.rows[r]
        val i = row.indexOfFirst(match)
        val x = row.take(i).sumOf { it.weight.toDouble() } + row[i].weight / 2
        val rowHeight = (view.height - view.dp(16f)) / view.rows.size
        return (view.width * x / row.sumOf { it.weight.toDouble() }).toFloat() to view.dp(16f) + (r + 0.5f) * rowHeight
    }

    private fun tapKey(view: KeyboardView, match: (Key) -> Boolean) {
        val (x, y) = middle(view, match)
        touch(view, MotionEvent.ACTION_DOWN, x, y)
        touch(view, MotionEvent.ACTION_UP, x, y)
        settle()
    }

    private fun type(c: ActivityController<LauncherActivity>, text: String) =
        text.forEach { char -> tapKey(keys(c)) { it.text == char.toString() } }

    private fun liveKeys(c: ActivityController<LauncherActivity>) =
        keys(c).live.filter { it.action == KeyAction.TEXT }.map { it.text }.sorted().joinToString("")

    @Test
    fun keysThatLeadNowhereAreOff() {
        val c = start()
        press(root(c), "Search")
        // First letters of every word in the installed names.
        assertEquals("1ABCDEFGMNOPSUWYZ", liveKeys(c))
        type(c, "CA")
        assertEquals("LM", liveKeys(c))
        type(c, "Q")
        assertEquals("CA", box(c).text.toString())
        type(c, "LE")
        assertEquals("N", liveKeys(c))
        tapKey(keys(c)) { it.action == KeyAction.CLEAR }
        assertEquals("1ABCDEFGMNOPSUWYZ", liveKeys(c))
        assertFalse(keys(c).live.any { it.action == KeyAction.OPEN || it.action == KeyAction.DELETE })
        type(c, "YOUTUBE")
        assertEquals(" ", liveKeys(c))
        type(c, " ")
        assertEquals("M", liveKeys(c))
        box(c).setSelection(0)
        assertEquals("", liveKeys(c))
    }

    @Test
    fun everyKeyTypesItsOwnLetter() {
        val c = start()
        press(root(c), "Search")
        // An app whose name is every key in order keeps them all on.
        install("1234567890QWERTYUIOPASDFGHJKLZXCVBNM")
        c.recreate()
        settle()
        val all = "1234567890QWERTYUIOPASDFGHJKLZXCVBNM"
        type(c, all)
        assertEquals(all, box(c).text.toString())
    }

    @Test
    fun searchKeysFindCompleteAndErase() {
        val c = start()
        press(root(c), "Search")
        assertEquals(View.VISIBLE, keys(c).visibility)
        type(c, "CAL")
        assertEquals(listOf("Calculator", "Calendar"), labels(c))
        assertEquals("CULATOR", box(c).completion)
        type(c, "E")
        assertEquals("NDAR", box(c).completion)
        tapKey(keys(c)) { it.action == KeyAction.DELETE }
        assertEquals("CAL", box(c).text.toString())
        tapKey(keys(c)) { it.action == KeyAction.CLEAR }
        assertEquals("", box(c).text.toString())
        type(c, "ELAN")
        assertEquals(listOf("Élan"), labels(c))
        tapKey(keys(c)) { it.action == KeyAction.CLEAR }
        type(c, "YOUTUBE M")
        assertEquals(listOf("YouTube Music"), labels(c))
        press(root(c), "Home")
        assertEquals(View.GONE, keys(c).visibility)
    }

    @Test
    fun completionOnlyShowsForNamesThatStartWithTheQuery() {
        val apps = AppRepository(context).loadApps()
        fun complete(query: String) = completionOf(search(apps, query).firstOrNull(), query)
        assertEquals("tify", complete("spo"))
        assertEquals("", complete("music"))
        assertEquals("", complete("zzz"))
        assertEquals("", complete(""))
    }

    @Test
    fun holdingDeleteErasesUntilReleased() {
        val c = start()
        press(root(c), "Search")
        type(c, "CALCULATOR")
        val (x, y) = middle(keys(c)) { it.action == KeyAction.DELETE }
        touch(keys(c), MotionEvent.ACTION_DOWN, x, y)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(700))
        touch(keys(c), MotionEvent.ACTION_UP, x, y)
        val left = box(c).text.length
        assertTrue("$left left", left in 1..6)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(1))
        assertEquals(left, box(c).text.length)
    }

    @Test
    fun globeKeyBringsUpTheAndroidKeyboardForOneSearch() {
        val c = start()
        press(root(c), "Search")
        tapKey(keys(c)) { it.action == KeyAction.ANDROID_KEYBOARD }
        assertEquals(View.GONE, keys(c).visibility)
        assertTrue(box(c).showSoftInputOnFocus)
        press(root(c), "Search")
        assertEquals(View.VISIBLE, keys(c).visibility)
        assertFalse(box(c).showSoftInputOnFocus)
    }

    /** The controls in the main display. Nothing may open in a window of its own. */
    private fun panel(): View {
        assertEquals(null, ShadowDialog.getLatestDialog())
        val view = LauncherActivity::class.java.getDeclaredField("panelView").apply { isAccessible = true }.get(current.get()) as View
        assertEquals(View.VISIBLE, view.visibility)
        return view
    }

    private fun texts() = mutableListOf<String>().also { found ->
        find(root(current), TextView::class.java) { if (it.isShown) found += it.text.toString(); false }
    }

    private fun hold(root: View, label: String) {
        find(root, BlockView::class.java) { it.label == label }!!.performLongClick()
        settle()
    }

    private fun makeFolder(c: ActivityController<LauncherActivity>, name: String, vararg apps: String) {
        press(root(c), "+ Folder")
        find(panel(), EditText::class.java)!!.setText(name)
        press(panel(), "Save")
        for (app in apps) grid(c).performItemClick(null, labels(c).indexOf(app), 0)
        settle()
    }

    private fun folderNames() = AppRepository(context).folders.map { it.name }

    @Test
    fun folderIsCreatedFilledAndKept() {
        val c = start()
        makeFolder(c, "Media", "Spotify", "Netflix")
        press(root(c), "Done")
        assertEquals(listOf("Spotify", "Netflix"), labels(c))
        c.recreate()
        settle()
        assertEquals(listOf("Spotify", "Netflix"), labels(c))
        @Suppress("DEPRECATION")
        c.get().onBackPressed()
        settle()
        val again = start()
        press(root(again), "Media")
        assertEquals(listOf("Spotify", "Netflix"), labels(again))
    }

    @Test
    fun tappingAChosenAppTakesItOut() {
        val c = start()
        makeFolder(c, "Media", "Spotify", "Netflix", "Spotify")
        press(root(c), "Done")
        assertEquals(listOf("Netflix"), labels(c))
    }

    @Test
    fun folderMenuRenamesMovesColorsAndDeletes() {
        val c = start()
        makeFolder(c, "One", "Maps")
        makeFolder(c, "Two", "Slack")
        hold(root(c), "Two")
        press(panel(), "Move up")
        assertEquals(listOf("Two", "One"), folderNames())
        hold(root(c), "One")
        press(panel(), "Rename")
        find(panel(), EditText::class.java)!!.setText("Travel")
        press(panel(), "Save")
        assertEquals(listOf("Two", "Travel"), folderNames())
        val color = AppRepository(context).folders[1].color
        hold(root(c), "Travel")
        press(panel(), "Change color")
        assertTrue(AppRepository(context).folders[1].color != color)
        hold(root(c), "Two")
        press(panel(), "Delete folder")
        press(panel(), "Delete, keep the apps")
        assertEquals(listOf("Travel"), folderNames())
        assertEquals("Maps", AppRepository(context).loadApps().first { it.key in AppRepository(context).folders[0].apps }.label)
    }

    @Test
    fun appMenuAddsAndRemovesFromFolder() {
        pinSome()
        val c = start()
        makeFolder(c, "Work", "Slack")
        press(root(c), "Home")
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, 0, 0)
        settle()
        press(panel(), "Add to folder")
        press(panel(), "Work")
        press(root(c), "Work")
        assertEquals(listOf("Slack", "Phone"), labels(c))
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, 1, 0)
        settle()
        press(panel(), "Move earlier")
        press(panel(), "Close")
        assertEquals(listOf("Phone", "Slack"), labels(c))
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, 1, 0)
        settle()
        press(panel(), "Remove from folder")
        assertEquals(listOf("Phone"), labels(c))
        assertEquals(11, AppRepository(context).pinned.size)
    }

    @Test
    fun blankFolderNameMakesNoFolder() {
        val c = start()
        makeFolder(c, "   ")
        assertEquals(emptyList<String>(), folderNames())
    }

    private fun setBattery(percent: Int, charging: Boolean) {
        @Suppress("DEPRECATION")
        context.sendStickyBroadcast(
            Intent(Intent.ACTION_BATTERY_CHANGED)
                .putExtra(BatteryManager.EXTRA_LEVEL, percent)
                .putExtra(BatteryManager.EXTRA_SCALE, 100)
                .putExtra(BatteryManager.EXTRA_PLUGGED, if (charging) BatteryManager.BATTERY_PLUGGED_USB else 0),
        )
        settle()
    }

    @Test
    fun batteryGaugeFollowsTheCharge() {
        val c = start()
        val gauge = find(root(c), ElbowView::class.java) { it.label == "LCARS" }!!
        for ((percent, cells) in listOf(100 to 10, 91 to 10, 90 to 9, 11 to 2, 1 to 1, 0 to 0)) {
            setBattery(percent, charging = false)
            assertEquals(percent, gauge.battery!!.percent)
            assertEquals(cells, gauge.battery!!.litCells)
        }
        setBattery(50, charging = true)
        assertTrue(gauge.battery!!.charging)
        assertEquals("Battery 50%, charging", gauge.contentDescription)
    }

    @Test
    fun colorsArePickedFromAList() {
        val c = start()
        press(root(c), "Setup")
        press(panel(), "Colors: Galaxy Class")
        press(panel(), "Defiant Class")
        assertEquals("Defiant Class", Palette.ALL[AppRepository(context).paletteIndex].name)
        // The list stays open to try others, and Back goes up one level at a time.
        assertTrue("Colors" in texts())
        shot(root(c), "defiant-colors")
        @Suppress("DEPRECATION")
        c.get().onBackPressed()
        settle()
        assertTrue(find(panel(), BlockView::class.java) { it.label == "Colors: Defiant Class" } != null)
        shot(root(c), "phone-setup")
        @Suppress("DEPRECATION")
        c.get().onBackPressed()
        settle()
        assertTrue("Primary access" in texts())
    }

    @Test
    fun closingAMenuReturnsToTheSearch() {
        val c = start()
        press(root(c), "Search")
        type(c, "CA")
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, 0, 0)
        settle()
        assertEquals(View.GONE, keys(c).visibility)
        assertTrue("Calculator" in texts() || "Calendar" in texts())
        press(panel(), "Close")
        assertEquals(View.VISIBLE, keys(c).visibility)
        assertEquals("CA", box(c).text.toString())
    }

    @Test
    fun blackTextIsReadableOnEveryColor() {
        for (p in Palette.ALL) for (color in p.buttons + listOf(p.primary, p.secondary, p.highlight, p.text)) {
            val contrast = (Color.luminance(color) + 0.05f) / 0.05f
            assertTrue("${p.name} ${Integer.toHexString(color)} $contrast", contrast >= 4.5f)
        }
    }

    @Test
    fun screenshotsColors() {
        pinSome()
        for ((i, p) in Palette.ALL.withIndex()) {
            AppRepository(context).paletteIndex = i
            val c = start()
            fakeIcons(c)
            setBattery(73, charging = true)
            shot(root(c), "colors-${p.name}")
        }
    }

    private fun minutes(vararg times: LocalDateTime) = times.map(::localMinutes)

    @Test
    fun predictionsFollowTheTimeOfDayAndTheDay() {
        // Monday, December 21, 2026.
        val monday = LocalDateTime.of(2026, 12, 21, 0, 0)
        fun at(day: Long, hour: Long) = monday.plusDays(day).plusHours(hour)
        val history = mapOf(
            "news" to (-14L..-1L).map { localMinutes(at(it, 7)) },
            "video" to (-14L..-1L).map { localMinutes(at(it, 21)) },
            "work" to (-14L..-1L).filter { at(it, 0).dayOfWeek.value <= 5 }.map { localMinutes(at(it, 10)) },
            "golf" to minutes(at(-9, 10), at(-8, 10), at(-2, 10), at(-1, 10)),
        )
        fun first(day: Long, hour: Long) = predict(history, at(day, hour), 1).single()
        assertEquals("news", first(0, 7))
        assertEquals("video", first(0, 21))
        assertEquals("work", first(0, 10))
        assertEquals("golf", first(5, 10))
        // 11:30 PM and half past midnight are close together.
        val late = mapOf("a" to minutes(at(-1, 12), at(-1, 13)), "z" to minutes(at(-1, 23).plusMinutes(30)))
        assertEquals("z", predict(late, at(0, 0).plusMinutes(30), 1).single())
    }

    @Test
    fun newHabitsReplaceOldOnes() {
        val now = LocalDateTime.of(2026, 12, 21, 8, 0)
        val history = mapOf(
            "old" to (60L..80L).map { localMinutes(now.minusDays(it)) },
            "new" to (1L..5L).map { localMinutes(now.minusDays(it)) },
        )
        assertEquals(listOf("new", "old"), predict(history, now, 4))
    }

    @Test
    fun likelyAppsKeepTheirPlaces() {
        assertEquals(listOf("a", "x", "c", "d"), keepPlaces(listOf("a", "b", "c", "d"), listOf("d", "x", "c", "a")))
        assertEquals(listOf("a", "b"), keepPlaces(emptyList(), listOf("a", "b")))
        assertEquals(listOf("a", "d"), keepPlaces(listOf("a", "b", "c", "d"), listOf("d", "a")))
        assertEquals(listOf("a", "b", "c"), keepPlaces(listOf("a"), listOf("c", "b", "a")).sorted())
    }

    @Test
    fun historyMergesQuickReopensAndForgetsOldOnes() {
        val usage = UsageHistory(context)
        val now = LocalDateTime.of(2026, 12, 21, 8, 0)
        usage.record("old", now.minusDays(91))
        usage.record("a", now)
        usage.record("a", now.plusMinutes(2))
        usage.record("a", now.plusMinutes(9))
        assertEquals(mapOf("a" to minutes(now, now.plusMinutes(9))), usage.all())
    }

    private fun predictedLabels(c: ActivityController<LauncherActivity>): List<String> {
        val found = mutableListOf<String>()
        fun walk(v: View) {
            if (v is GridView || v.visibility != View.VISIBLE) return
            if (v is AppButton) found += v.app!!.label
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root(c))
        return found
    }

    private fun predictedButton(c: ActivityController<LauncherActivity>, label: String) =
        find(root(c), AppButton::class.java) { it.contentDescription == "$label, predicted" }!!

    @Test
    fun openedAppsArePredictedOnReturn() {
        pinSome()
        val c = start()
        assertEquals(emptyList<String>(), predictedLabels(c))
        press(root(c), "Apps")
        grid(c).performItemClick(null, labels(c).indexOf("Weather"), 0)
        press(root(c), "Home")
        assertEquals(listOf("Weather"), predictedLabels(c))
        press(root(c), "Apps")
        assertEquals(emptyList<String>(), predictedLabels(c))
        press(root(c), "Home")
        // A menu on a prediction can turn it off for good, and the full list can turn it back on.
        predictedButton(c, "Weather").performLongClick()
        settle()
        press(panel(), "Never predict this app")
        assertEquals(emptyList<String>(), predictedLabels(c))
        assertTrue(UsageHistory(context).all().isEmpty())
        press(root(c), "Apps")
        val weather = labels(c).indexOf("Weather")
        grid(c).performItemClick(null, weather, 0)
        assertTrue(UsageHistory(context).all().isEmpty())
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, weather, 0)
        settle()
        press(panel(), "Predict this app")
        grid(c).performItemClick(null, weather, 0)
        press(root(c), "Home")
        predictedButton(c, "Weather").performClick()
        assertEquals(listOf("Weather"), predictedLabels(c))
    }

    @Test
    fun predictionsCanBeTurnedOffAndErased() {
        pinSome()
        UsageHistory(context).record(key("Zoom"), LocalDateTime.now())
        val c = start()
        assertEquals(listOf("Zoom"), predictedLabels(c))
        press(root(c), "Setup")
        press(panel(), "Predictions")
        press(panel(), "Turn predictions off")
        press(root(c), "Home")
        assertEquals(emptyList<String>(), predictedLabels(c))
        grid(c).performItemClick(null, 0, 0)
        assertEquals(setOf(key("Zoom")), UsageHistory(context).all().keys)
        press(root(c), "Setup")
        press(panel(), "Predictions")
        press(panel(), "Turn predictions on")
        press(root(c), "Home")
        assertEquals(listOf("Zoom"), predictedLabels(c))
        press(root(c), "Setup")
        press(panel(), "Predictions")
        press(panel(), "Erase what it learned")
        press(panel(), "Erase and start over")
        assertEquals(emptyList<String>(), predictedLabels(c))
        assertTrue(UsageHistory(context).all().isEmpty())
    }

    @Test
    fun hiddenAppsAreNotPredicted() {
        UsageHistory(context).record(key("Zoom"), LocalDateTime.now())
        AppRepository(context).hidden = setOf(key("Zoom"))
        assertEquals(emptyList<String>(), predictedLabels(start()))
    }

    @Test
    fun tappingTheCornerOpensAbout() {
        pinSome()
        val c = start()
        // A real touch on the word LCARS, to show that nothing covers it.
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(now, now, action, 90f, 50f, 0).also { root(c).dispatchTouchEvent(it); it.recycle() }
        }
        settle()
        for (words in listOf("0.8", "manifesto", "CBS Studios", "Okuda", "warranty")) {
            assertTrue(words, texts().any { words in it })
        }
        shot(root(c), "phone-about")
        press(panel(), "Font license")
        assertTrue(find(panel(), TextView::class.java) { "PERMISSION & CONDITIONS" in it.text } != null)
        press(panel(), "Back")
        press(root(c), "Setup")
        press(panel(), "About")
        press(panel(), "Read the manifesto")
        val opened = shadowOf(c.get()).nextStartedActivity
        assertEquals("https://bradploeger.com/manifesto/", opened.dataString)
    }

    @Test
    fun stardateCountsAThousandAYear() {
        assertEquals("41000.0", stardate(LocalDateTime.of(1987, 1, 1, 0, 0)))
        assertEquals("80500.0", stardate(LocalDateTime.of(2026, 7, 2, 12, 0)))
        assertEquals("80999.9", stardate(LocalDateTime.of(2026, 12, 31, 23, 59)))
        assertEquals("82999.9", stardate(LocalDateTime.of(2028, 12, 31, 23, 59)))
    }

    @Test
    fun dateLineShowsTheYear() {
        val year = LocalDateTime.now().year.toString()
        assertTrue(find(root(start()), TextView::class.java) { year in it.text } != null)
    }

    // ---- Files ----

    private val phone: File get() = android.os.Environment.getExternalStorageDirectory()

    private fun file(path: String, size: Int = 10, day: Int = 1) = File(phone, path).apply {
        parentFile!!.mkdirs()
        writeBytes(ByteArray(size))
        setLastModified(LocalDateTime.of(2026, 12, day, 12, 0).toInstant(java.time.ZoneOffset.UTC).toEpochMilli())
    }

    private fun addVolume(id: String, folder: File, name: String, primary: Boolean) =
        shadowOf(context.getSystemService(android.os.storage.StorageManager::class.java)).addStorageVolume(
            org.robolectric.shadows.StorageVolumeBuilder(id, folder, name, Process.myUserHandle(), "mounted")
                .setIsPrimary(primary).build(),
        )

    private fun allowFiles(allowed: Boolean) { FileAccessShadow.allowed = allowed }

    private fun someFiles() {
        allowFiles(true)
        val mimes = shadowOf(android.webkit.MimeTypeMap.getSingleton())
        for ((extension, type) in mapOf(
            "jpg" to "image/jpeg", "mp4" to "video/mp4", "mp3" to "audio/mpeg", "pdf" to "application/pdf",
            "zip" to "application/zip", "txt" to "text/plain",
        )) mimes.addExtensionMimeTypeMapping(extension, type)
        file("Download/ship plans.pdf", 2_400_000, 20)
        file("Download/away mission recording from the captain's log, part two.mp3", 5_100_000, 12)
        file("Download/tricorder.zip", 310_000, 3)
        file("Download/notes.txt", 900, 22)
        file("Download/.secret", 5, 2)
        file("Download/Receipts/coffee.pdf", 45_000, 5)
        file("Download/Receipts/tea.pdf", 45_000, 6)
        file("DCIM/Camera/IMG_2041.jpg", 3_100_000, 21)
        file("Android/data/x", 1)
        File(phone, "Music").mkdirs()
        file("Projects/warp.txt", 100, 8)
    }

    private fun filesList(c: ActivityController<LauncherActivity>) = find(root(c), ListView::class.java)!!
    private fun fileNames(c: ActivityController<LauncherActivity>) =
        (0 until filesList(c).adapter.count).map { (filesList(c).adapter.getItem(it) as FileItem).name }

    private fun tapFile(c: ActivityController<LauncherActivity>, name: String) {
        filesList(c).performItemClick(null, fileNames(c).indexOf(name), 0)
        settle()
    }

    private fun holdFile(c: ActivityController<LauncherActivity>, name: String) {
        filesList(c).onItemLongClickListener!!.onItemLongClick(filesList(c), null, fileNames(c).indexOf(name), 0)
        settle()
    }

    private fun shows(c: ActivityController<LauncherActivity>, label: String) =
        find(root(c), BlockView::class.java) { it.label == label && it.isShown } != null

    @Suppress("DEPRECATION")
    private fun back(c: ActivityController<LauncherActivity>) {
        c.get().onBackPressed()
        settle()
    }

    private fun openFiles(): ActivityController<LauncherActivity> = start().also { press(root(it), "Files") }

    @Test
    fun filesAsksForAccessFirst() {
        allowFiles(false)
        val c = openFiles()
        assertEquals(emptyList<String>(), fileNames(c))
        shot(root(c), "phone-files-access")
        press(root(c), "Allow file access")
        val asked = shadowOf(c.get()).nextStartedActivity
        assertEquals(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, asked.action)
        c.pause()
        someFiles()
        c.resume()
        settle()
        assertFalse(shows(c, "Allow file access"))
        assertEquals("This phone", fileNames(c).first())
    }

    @Test
    @Config(sdk = [28])
    fun filesAsksForAccessOnAndroid9() {
        val c = openFiles()
        press(root(c), "Allow file access")
        assertEquals(FileStore.PERMISSIONS.toList(), shadowOf(c.get()).lastRequestedPermission.requestedPermissions.toList())
        shadowOf(context as android.app.Application).grantPermissions(*FileStore.PERMISSIONS)
        c.get().onRequestPermissionsResult(0, FileStore.PERMISSIONS, intArrayOf(0, 0))
        settle()
        assertEquals("This phone", fileNames(c).first())
    }

    @Test
    fun filesOpensFoldersAndGoesBackTheSameWay() {
        someFiles()
        val c = openFiles()
        // Music is empty, so it does not take up room.
        assertEquals(listOf("This phone", "Downloads", "Camera"), fileNames(c))
        tapFile(c, "Downloads")
        assertEquals("Receipts", fileNames(c).first())
        assertFalse(".secret" in fileNames(c))
        tapFile(c, "Receipts")
        assertEquals(listOf("coffee.pdf", "tea.pdf"), fileNames(c))
        back(c)
        assertTrue("notes.txt" in fileNames(c))
        back(c)
        assertEquals("This phone", fileNames(c).first())
        back(c)
        assertTrue("Primary access" in texts())
        press(root(c), "Files")
        tapFile(c, "Downloads")
        press(root(c), "This phone")
        assertEquals(listOf("Android", "DCIM", "Download", "Music", "Projects"), fileNames(c))
        back(c)
        assertEquals("This phone", fileNames(c).first())
    }

    @Test
    fun filesKeepsItsFolderAndCargoWhenThePhoneTurns() {
        someFiles()
        val c = openFiles()
        tapFile(c, "Downloads")
        holdFile(c, "notes.txt")
        press(panel(), "Move")
        c.recreate()
        settle()
        assertTrue("notes.txt" in fileNames(c))
        assertTrue(shows(c, "Cancel"))
        // Already here, so there is nothing to put.
        assertFalse(shows(c, "Put here"))
        tapFile(c, "Receipts")
        press(root(c), "Put here")
        assertEquals(listOf("coffee.pdf", "notes.txt", "tea.pdf"), fileNames(c))
        assertFalse(File(phone, "Download/notes.txt").exists())
        assertFalse(shows(c, "Cancel"))
    }

    @Test
    fun copyingNextToTheOriginalMakesASecondOne() {
        someFiles()
        val c = openFiles()
        tapFile(c, "Downloads")
        holdFile(c, "notes.txt")
        press(panel(), "Copy")
        press(root(c), "Put here")
        assertTrue(fileNames(c).containsAll(listOf("notes.txt", "notes (1).txt")))
    }

    @Test
    fun aFolderCannotGoIntoItself() {
        someFiles()
        val c = openFiles()
        tapFile(c, "Downloads")
        holdFile(c, "Receipts")
        press(panel(), "Copy")
        assertTrue(shows(c, "Put here"))
        tapFile(c, "Receipts")
        assertFalse(shows(c, "Put here"))
    }

    @Test
    fun filesAreRenamedAndDeletedOnlyAfterASecondPress() {
        someFiles()
        val c = openFiles()
        tapFile(c, "Downloads")
        fun rename(from: String, to: String) {
            holdFile(c, from)
            press(panel(), "Rename")
            find(panel(), EditText::class.java)!!.setText(to)
            press(panel(), "Save")
        }
        rename("notes.txt", "tricorder.zip")
        assertEquals(310_000L, File(phone, "Download/tricorder.zip").length())
        rename("notes.txt", "../notes.txt")
        assertTrue("notes.txt" in fileNames(c))
        rename("notes.txt", "Log.txt")
        assertTrue("Log.txt" in fileNames(c))
        holdFile(c, "Receipts")
        press(panel(), "Delete")
        shot(root(c), "phone-files-delete")
        assertTrue(File(phone, "Download/Receipts/tea.pdf").exists())
        press(panel(), "Delete for good")
        assertFalse(File(phone, "Download/Receipts").exists())
        assertFalse("Receipts" in fileNames(c))
    }

    @Test
    fun theAndroidFolderAndShortcutsCannotBeDeleted() {
        someFiles()
        val c = openFiles()
        holdFile(c, "Downloads")
        assertFalse(shows(c, "Delete"))
        press(panel(), "Close")
        tapFile(c, "This phone")
        holdFile(c, "Android")
        assertFalse(shows(c, "Delete") || shows(c, "Move") || shows(c, "Rename"))
        press(panel(), "Close")
        holdFile(c, "Projects")
        assertTrue(shows(c, "Delete"))
    }

    @Test
    fun keptFoldersShowInFiles() {
        someFiles()
        val c = openFiles()
        tapFile(c, "This phone")
        holdFile(c, "Projects")
        press(panel(), "Keep in Files")
        back(c)
        assertEquals("Projects", fileNames(c).last())
        holdFile(c, "Projects")
        press(panel(), "Remove from Files")
        assertFalse("Projects" in fileNames(c))
        assertTrue(File(phone, "Projects/warp.txt").exists())
    }

    @Test
    fun orderAndHiddenFilesAreRemembered() {
        someFiles()
        val c = openFiles()
        tapFile(c, "Downloads")
        press(root(c), "Order")
        press(panel(), "Largest first")
        assertEquals("Receipts", fileNames(c)[0])
        assertTrue(fileNames(c)[1].endsWith(".mp3"))
        press(root(c), "Order")
        press(panel(), "Newest first")
        assertEquals("notes.txt", fileNames(c)[1])
        press(root(c), "Order")
        press(panel(), "Show hidden files")
        assertEquals(".secret", fileNames(c).last())
    }

    private fun addViewer(name: String, type: String) {
        val component = android.content.ComponentName("com.example.$name", "com.example.$name.View")
        val packages = shadowOf(context.packageManager)
        packages.addOrUpdateActivity(ActivityInfo().apply {
            packageName = component.packageName
            this.name = component.className
            nonLocalizedLabel = name
            exported = true
            applicationInfo = ApplicationInfo().also { it.packageName = packageName }
        })
        packages.addIntentFilterForActivity(component, android.content.IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("content")
            addDataType(type)
        })
    }

    @Test
    fun filesOpenInThePickedAppFromThenOn() {
        someFiles()
        addViewer("Alpha", "application/pdf")
        addViewer("Beta", "application/pdf")
        val c = openFiles()
        tapFile(c, "Downloads")
        holdFile(c, "ship plans.pdf")
        press(panel(), "Open with")
        press(panel(), "Beta")
        var opened = shadowOf(c.get()).nextStartedActivity
        assertEquals("com.example.Beta", opened.component!!.packageName)
        assertEquals("application/pdf", opened.type)
        assertTrue(opened.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, opened.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        tapFile(c, "Receipts")
        tapFile(c, "tea.pdf")
        opened = shadowOf(c.get()).nextStartedActivity
        assertEquals("com.example.Beta", opened.component!!.packageName)
        // The other app can read the file and its name through the address it was given.
        val resolver = context.contentResolver
        assertEquals(45_000, resolver.openInputStream(opened.data!!)!!.use { it.readBytes().size })
        resolver.query(opened.data!!, null, null, null, null)!!.use {
            it.moveToFirst()
            assertEquals("tea.pdf", it.getString(0))
        }
    }

    @Test
    fun theProviderNeverGivesOutTheLaunchersOwnFiles() {
        val own = File(context.filesDir, "private.txt").apply { writeText("x") }
        for (path in listOf(own, File(phone, "../../../../../../../../.." + own.path))) {
            org.junit.Assert.assertThrows(java.io.FileNotFoundException::class.java) {
                context.contentResolver.openInputStream(FileProvider.uriFor(path))
            }
        }
        org.junit.Assert.assertThrows(SecurityException::class.java) {
            FileProvider().openFile(FileProvider.uriFor(own), "rw")
        }
    }

    private fun fileScreens(prefix: String) {
        someFiles()
        addVolume("card", File(phone.parentFile, "card").apply { mkdirs() }, "SanDisk SD card", primary = false)
        val c = openFiles()
        assertTrue("SanDisk SD card" in fileNames(c))
        shot(root(c), "$prefix-files")
        tapFile(c, "Downloads")
        shot(root(c), "$prefix-files-folder")
        holdFile(c, "ship plans.pdf")
        shot(root(c), "$prefix-files-menu")
        press(panel(), "Move")
        tapFile(c, "Receipts")
        shot(root(c), "$prefix-files-move")
    }

    @Test
    fun screenshotsFilesPhone() = fileScreens("phone")

    @Test
    @Config(qualifiers = "w360dp-h640dp-320dpi")
    fun screenshotsFilesSmallPhone() = fileScreens("small")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun screenshotsFilesLandscape() = fileScreens("land")

    private fun screens(prefix: String) {
        pinSome()
        val c = start()
        fakeIcons(c)
        setBattery(12, charging = false)
        shot(root(c), "$prefix-home-low")
        setBattery(100, charging = true)
        shot(root(c), "$prefix-home-full")
        setBattery(73, charging = false)
        shot(root(c), "$prefix-home-learning")
        for (name in listOf("Weather", "Spotify", "Slack", "YouTube Music")) {
            UsageHistory(context).record(key(name), LocalDateTime.now())
        }
        press(root(c), "Home")
        shot(root(c), "$prefix-home")
        press(root(c), "Apps")
        shot(root(c), "$prefix-apps")
        press(root(c), "Search")
        type(c, "CA")
        val (x, y) = middle(keys(c)) { it.text == "L" }
        touch(keys(c), MotionEvent.ACTION_DOWN, x, y)
        shot(root(c), "$prefix-search")
        touch(keys(c), MotionEvent.ACTION_CANCEL, x, y)
        press(root(c), "Home")
        grid(c).onItemLongClickListener!!.onItemLongClick(grid(c), null, 1, 0)
        settle()
        shot(root(c), "$prefix-menu")
        press(panel(), "Close")
        makeFolder(c, "Media", "Spotify", "Netflix", "YouTube", "YouTube Music")
        shot(root(c), "$prefix-choose")
        makeFolder(c, "Work", "Slack", "Zoom")
        makeFolder(c, "Entertainment")
        hold(root(c), "Media")
        shot(root(c), "$prefix-folder-menu")
        press(panel(), "Close")
        press(root(c), "Media")
        shot(root(c), "$prefix-folder")
        press(root(c), "+ Folder")
        shot(root(c), "$prefix-new-folder")
        press(root(c), "Setup")
        press(panel(), "Colors: Galaxy Class")
        shot(root(c), "$prefix-colors")
        AppRepository(context).paletteIndex = 1
        val other = start()
        fakeIcons(other)
        shot(root(other), "$prefix-home-e")
    }

    @Test
    fun screenshotsPhone() = screens("phone")

    @Test
    @Config(qualifiers = "w360dp-h780dp-480dpi")
    fun screenshotsNarrowPhone() = screens("narrow")

    @Test
    @Config(qualifiers = "w891dp-h411dp-land-420dpi")
    fun screenshotsLandscape() = screens("land")
}
