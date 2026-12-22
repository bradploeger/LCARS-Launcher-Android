package app.lcars.launcher

import java.time.LocalDate
import java.util.Locale

/** Film-style stardate: the year, then the day of the year. */
fun stardate(date: LocalDate): String =
    String.format(Locale.ROOT, "%d.%03d", date.year, date.dayOfYear)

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
