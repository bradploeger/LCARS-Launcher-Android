package app.lcars.launcher

import android.content.Context
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow

private const val DAY = 24 * 60L

/** Openings older than this are forgotten. */
private const val KEEP_DAYS = 90L

/** Opening an app again this soon is one visit, not a second habit. */
private const val SAME_VISIT_MINUTES = 5L

/** An opening counts half as much after this many days, so new habits take over from old ones. */
private const val HALF_LIFE_DAYS = 14.0

/** How far from the usual time of day an app still counts as "about now". */
private const val SPREAD_MINUTES = 60.0

/** What an opening at any other time is worth, so that everyday apps fill the places left over. */
private const val ANY_TIME = 0.1

/**
 * Minutes on the local clock, not the world's. Habits follow the clock on the wall, so a morning app
 * stays a morning app in another time zone.
 */
fun localMinutes(time: LocalDateTime): Long = time.toEpochSecond(ZoneOffset.UTC) / 60

/**
 * The [count] apps most likely to be wanted at [now], best first. [history] has the [localMinutes] of
 * each time an app was opened. Each opening adds to its app's score: more if it was at this time of
 * day, on this day of the week, and recent.
 */
fun predict(history: Map<String, List<Long>>, now: LocalDateTime, count: Int): List<String> {
    val minutes = localMinutes(now)
    fun score(times: List<Long>) = times.sumOf { time ->
        val age = (minutes - time).coerceAtLeast(0) / DAY.toDouble()
        val apart = abs(Math.floorMod(time, DAY) - Math.floorMod(minutes, DAY)).let { min(it, DAY - it) }
        val closeness = exp(-(apart / SPREAD_MINUTES).pow(2) / 2)
        0.5.pow(age / HALF_LIFE_DAYS) * (ANY_TIME + closeness * dayMatch(time, minutes))
    }
    return history.filterValues { it.isNotEmpty() }.mapValues { score(it.value) }
        .entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        .take(count).map { it.key }
}

private fun dayMatch(a: Long, b: Long): Double {
    // Day 0 was a Thursday, so with Monday as 0 it is day 3 of its week.
    val dayA = Math.floorMod(Math.floorDiv(a, DAY) + 3, 7L)
    val dayB = Math.floorMod(Math.floorDiv(b, DAY) + 3, 7L)
    return when {
        dayA == dayB -> 1.0
        (dayA >= 5) == (dayB >= 5) -> 0.7
        else -> 0.25
    }
}

/** [next] in an order where everything that was already in [previous] keeps its place. */
fun keepPlaces(previous: List<String>, next: List<String>): List<String> {
    val newcomers = ArrayDeque(next.filter { it !in previous })
    val kept = previous.take(next.size).map { if (it in next) it else null }
    // Anything kept from beyond the new, shorter length has lost its place.
    newcomers.addAll(previous.drop(next.size).filter { it in next })
    return List(next.size) { i -> kept.getOrNull(i) ?: newcomers.removeFirst() }
}

/**
 * When each app was opened from this launcher. It is kept in its own file on the phone, which the
 * backup rules leave out, and this app has no internet permission to send it anywhere.
 */
class UsageHistory(context: Context) {
    private val prefs = context.getSharedPreferences("usage", Context.MODE_PRIVATE)

    fun all(): Map<String, List<Long>> = prefs.all.mapValues { (_, times) -> parse(times) }

    fun record(key: String, time: LocalDateTime) {
        val minutes = localMinutes(time)
        val edit = prefs.edit()
        val history = all()
        for ((app, times) in history) {
            val kept = times.filter { it > minutes - KEEP_DAYS * DAY }
            if (kept.isEmpty()) edit.remove(app) else if (kept.size < times.size) edit.putString(app, kept.joinToString(","))
        }
        val times = history[key].orEmpty().filter { it > minutes - KEEP_DAYS * DAY }
        if (times.none { abs(minutes - it) < SAME_VISIT_MINUTES }) {
            edit.putString(key, (times + minutes).joinToString(","))
        }
        edit.apply()
    }

    fun forget(key: String) = prefs.edit().remove(key).apply()

    fun forgetAll() = prefs.edit().clear().apply()

    private fun parse(times: Any?) = (times as? String).orEmpty().split(',').mapNotNull { it.toLongOrNull() }
}
