package app.lcars.launcher

import java.text.Normalizer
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

/** [text] in capitals and without accents, so "É" files under "E" and "cafe" finds "Café". */
fun plain(text: String): String =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(COMBINING_MARKS, "").uppercase()

private val COMBINING_MARKS = Regex("\\p{Mn}+")

/** Whether a word in [name] starts with [query], which may run on into the next words. Both are [plain]. */
private fun hasWordStart(name: String, query: String): Boolean {
    var i = name.indexOf(query)
    while (i >= 0) {
        if (i == 0 || !name[i - 1].isLetterOrDigit()) return true
        i = name.indexOf(query, i + 1)
    }
    return false
}

/**
 * Apps with a word that starts with [query]; names that start with it come first. Letters inside a
 * word do not count, so each letter typed narrows the list like a branch of a tree.
 */
fun search(apps: List<AppEntry>, query: String): List<AppEntry> {
    val q = plain(query.trim())
    if (q.isEmpty()) return apps
    return apps.filter { hasWordStart(it.searchText, q) }.sortedBy { if (it.searchText.startsWith(q)) 0 else 1 }
}

/** Whether typing [query] still leads to an app. Unlike in [search], a space at the end counts. */
fun leadsToApp(apps: List<AppEntry>, query: String): Boolean {
    val q = plain(query)
    return q.isNotBlank() && apps.any { hasWordStart(it.searchText, q) }
}

/** A system service that every phone has. */
inline fun <reified T : Any> android.content.Context.service(): T =
    checkNotNull(getSystemService(T::class.java))
