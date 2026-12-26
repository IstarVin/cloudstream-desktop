package com.istarvin.cloudstream.ui

import desktop.api.HistoryEntry
import desktop.api.Labels
import java.text.DateFormat
import java.util.Date

/** How much of something is still to watch, in the words for a screen reader; null when its length isn't known. */
fun timeLeft(position: Double, duration: Double): String? {
    if (!duration.isFinite() || duration <= 0) return null
    val seconds = duration - (position.takeIf { it.isFinite() } ?: 0.0)
    if (seconds < 60) return "Under 1 min left"
    val minutes = Math.round(seconds / 60)
    if (minutes < 60) return "$minutes min left"
    val rest = minutes % 60
    return "${minutes / 60} h${if (rest > 0) " $rest min" else ""} left"
}

/** [timeLeft] as it is shown, the same as in web/src/lib/history-format.ts: "19m left", "1h 5m left". */
fun shortTimeLeft(position: Double, duration: Double): String? {
    if (!duration.isFinite() || duration <= 0) return null
    val minutes = Math.round((duration - (position.takeIf { it.isFinite() } ?: 0.0)) / 60).coerceAtLeast(1)
    if (minutes < 60) return "${minutes}m left"
    val rest = minutes % 60
    return "${minutes / 60}h${if (rest > 0) " ${rest}m" else ""} left"
}

/** When something was watched: relative for a day, then the date. [spoken] has the units a screen reader says right. */
fun watchedAgo(time: Long, now: Long = System.currentTimeMillis(), spoken: Boolean = false): String {
    val minutes = Math.round((now - time) / 60_000.0)
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> if (spoken) "$minutes min ago" else "${minutes}m ago"
        minutes < 1440 -> Math.round(minutes / 60.0).let { if (spoken) "$it h ago" else "${it}h ago" }
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(time))
    }
}

/** The share watched, for a progress bar; null when there is nothing to draw it from. */
fun watchedFraction(position: Double, duration: Double): Float? =
    if (duration.isFinite() && duration > 0 && position.isFinite()) (position / duration).toFloat().coerceIn(0f, 1f) else null

/** An episode's code and name, as the web's `episodeLine`: a name that only repeats the number ("Episode 4" beside "S1 E4") is left out. */
fun episodeLine(label: String?): Pair<String?, String?> {
    val (number, name) = Labels.split(label)
    val repeated = name?.let { RepeatedNumber.matchEntire(it.trim()) }?.groupValues?.get(1)
    return number to name.takeUnless { repeated != null && number?.endsWith("E$repeated") == true }
}

private val RepeatedNumber = Regex("episode 0*(\\d+)", RegexOption.IGNORE_CASE)

/** A history row's last line: "28m left · 34m ago · Dulo". It wraps between these rather than inside one. */
fun historyNote(entry: HistoryEntry, now: Long = System.currentTimeMillis()): String =
    listOfNotNull(shortTimeLeft(entry.position, entry.duration), watchedAgo(entry.lastWatched, now), entry.provider)
        .joinToString("\u00a0· ") { it.replace(' ', '\u00a0') }

/** [historyNote] for a screen reader. */
fun spokenHistoryNote(entry: HistoryEntry, now: Long = System.currentTimeMillis()): String =
    listOfNotNull(timeLeft(entry.position, entry.duration), watchedAgo(entry.lastWatched, now, spoken = true), entry.provider).joinToString(", ")
