package app.lcars.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.UserHandle
import android.os.UserManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.LruCache
import java.text.Collator

class AppEntry(val key: String, val label: String, val info: LauncherActivityInfo) {
    val component: ComponentName get() = info.componentName
    val user: UserHandle get() = info.user
    val isSystem: Boolean get() = info.applicationInfo.flags and ApplicationInfo.FLAG_SYSTEM != 0

    val searchText: String = plain(label)
    val section: Char = searchText.firstOrNull()?.takeIf { it.isLetter() } ?: '#'
}

/** Reads installed apps, and stores which are pinned or hidden. */
class AppRepository(private val context: Context) {
    private val launcherApps = context.service<LauncherApps>()
    private val userManager = context.service<UserManager>()
    private val prefs = context.getSharedPreferences("lcars", Context.MODE_PRIVATE)
    private val icons = LruCache<String, Drawable>(400)

    /** Slow; call off the main thread. */
    fun loadApps(): List<AppEntry> {
        val collator = Collator.getInstance()
        return userManager.userProfiles.flatMap { user ->
            val serial = userManager.getSerialNumberForUser(user)
            launcherApps.getActivityList(null, user)
                .filter { it.componentName.packageName != context.packageName }
                .map { AppEntry("${it.componentName.flattenToString()}|$serial", it.label.toString().trim(), it) }
        }.sortedWith(
            compareBy<AppEntry> { it.section == '#' }.thenComparator { a, b -> collator.compare(a.label, b.label) },
        )
    }

    fun cachedIcon(app: AppEntry): Drawable? = icons.get(app.key)

    /** Slow; call off the main thread. */
    fun loadIcon(app: AppEntry, sizePx: Int): Drawable {
        icons.get(app.key)?.let { return it }
        val source = app.info.getBadgedIcon(0)
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        source.setBounds(0, 0, sizePx, sizePx)
        source.draw(Canvas(bitmap))
        return BitmapDrawable(context.resources, bitmap).also { icons.put(app.key, it) }
    }

    fun clearIcons() = icons.evictAll()

    var pinned: List<String>
        get() = prefs.getString("pinned", "").orEmpty().split('\n').filter { it.isNotEmpty() }
        set(value) = prefs.edit().putString("pinned", value.joinToString("\n")).apply()

    var hidden: Set<String>
        get() = prefs.getStringSet("hidden", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("hidden", value).apply()

    var paletteIndex: Int
        get() = prefs.getInt("palette", 0).coerceIn(Palette.ALL.indices)
        set(value) = prefs.edit().putInt("palette", value).apply()

    val usage = UsageHistory(context)

    /** Whether the home screen predicts apps. While off, nothing is recorded either. */
    var predicting: Boolean
        get() = prefs.getBoolean("predicting", true)
        set(value) = prefs.edit().putBoolean("predicting", value).apply()

    /** Apps the user asked never to see predicted. */
    var unpredicted: Set<String>
        get() = prefs.getStringSet("unpredicted", emptySet()).orEmpty().toSet()
        set(value) = prefs.edit().putStringSet("unpredicted", value).apply()

    var folders: List<Folder>
        get() = foldersFromJson(prefs.getString("folders", null) ?: "[]")
        set(value) = prefs.edit().putString("folders", foldersToJson(value)).apply()

    /** Changes one folder and saves it. Does nothing if the folder is gone. */
    fun updateFolder(id: String, change: (Folder) -> Folder) {
        folders = folders.map { if (it.id == id) change(it) else it }
    }

    /** On first run, pins the phone's own dialer, messages, browser and so on. */
    fun pinDefaultsOnce(apps: List<AppEntry>) {
        if (prefs.contains("pinned") || apps.isEmpty()) return
        val pm = context.packageManager
        fun category(name: String) = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, name)
        val wanted = listOf(
            Intent(Intent.ACTION_DIAL),
            category(Intent.CATEGORY_APP_MESSAGING),
            category(Intent.CATEGORY_APP_BROWSER),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            category(Intent.CATEGORY_APP_EMAIL),
            category(Intent.CATEGORY_APP_CALENDAR),
            category(Intent.CATEGORY_APP_MAPS),
            category(Intent.CATEGORY_APP_GALLERY),
            category(Intent.CATEGORY_APP_MUSIC),
            category(Intent.CATEGORY_APP_MARKET),
            Intent(Settings.ACTION_SETTINGS),
        )
        pinned = wanted.mapNotNull { intent ->
            val candidates = listOfNotNull(pm.resolveActivity(intent, 0)) + pm.queryIntentActivities(intent, 0)
            candidates.firstNotNullOfOrNull { match ->
                val sameApp = apps.filter { it.component.packageName == match.activityInfo.packageName }
                sameApp.firstOrNull { it.component.className == match.activityInfo.name } ?: sameApp.firstOrNull()
            }?.key
        }.distinct()
    }

    fun launch(app: AppEntry) = launcherApps.startMainActivity(app.component, app.user, null, null)

    fun showInfo(app: AppEntry) = launcherApps.startAppDetailsActivity(app.component, app.user, null, null)

    fun uninstallIntent(app: AppEntry): Intent =
        Intent(Intent.ACTION_DELETE, Uri.fromParts("package", app.component.packageName, null))
            .putExtra(Intent.EXTRA_USER, app.user)
}
