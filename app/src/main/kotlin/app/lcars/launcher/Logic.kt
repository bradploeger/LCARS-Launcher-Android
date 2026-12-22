package app.lcars.launcher

import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Stardate in the style of The Next Generation: 1000 units a year, with one decimal.
 *
 * On the show's own calendar, stardate 0 is in the year 2323, so today would be negative. This
 * counts from the broadcast year instead: 1987, when the show began with stardates of 41000, is 41000.
 */
fun stardate(now: LocalDateTime): String {
    val yearStart = now.toLocalDate().withDayOfYear(1).atStartOfDay()
    val minutes = ChronoUnit.MINUTES.between(yearStart, now)
    val minutesInYear = now.toLocalDate().lengthOfYear() * 24L * 60
    // Whole tenths, rounded down, so the year never shows as finished early.
    val tenths = (now.year - 1946) * 10_000L + minutes * 10_000 / minutesInYear
    return String.format(Locale.ROOT, "%d.%d", tenths / 10, tenths % 10)
}

/** Apps whose name matches [query]: names that start with it first, then word starts, then the rest. */
fun search(apps: List<AppEntry>, query: String): List<AppEntry> {
    val q = java.text.Normalizer.normalize(query.trim(), java.text.Normalizer.Form.NFD)
        .replace(Regex("\\p{Mn}+"), "").uppercase()
    if (q.isEmpty()) return apps
    fun rank(app: AppEntry) = when {
        app.searchText.startsWith(q) -> 0
        app.searchText.contains(" $q") -> 1
        app.searchText.contains(q) -> 2
        else -> 3
    }
    return apps.filter { rank(it) < 3 }.sortedBy { rank(it) }
}

/** A system service that every phone has. */
inline fun <reified T : Any> android.content.Context.service(): T =
    checkNotNull(getSystemService(T::class.java))
