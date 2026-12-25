package com.istarvin.cloudstream.ui

import desktop.api.HistoryEntry
import java.text.DateFormat
import java.util.Date

/** How much of something is still to watch, as web/src/lib/history-format.ts says it; null when its length isn't known. */
fun timeLeft(position: Double, duration: Double): String? {
    if (!duration.isFinite() || duration <= 0) return null
    val seconds = duration - (position.takeIf { it.isFinite() } ?: 0.0)
    if (seconds < 60) return "Under 1 min left"
    val minutes = Math.round(seconds / 60)
    if (minutes < 60) return "$minutes min left"
    val rest = minutes % 60
    return "${minutes / 60} h${if (rest > 0) " $rest min" else ""} left"
}

/** [timeLeft] in the little room of a card's corner: "19m left", "1h 5m left". */
fun shortTimeLeft(position: Double, duration: Double): String? {
    if (!duration.isFinite() || duration <= 0) return null
    val minutes = Math.round((duration - (position.takeIf { it.isFinite() } ?: 0.0)) / 60).coerceAtLeast(1)
    if (minutes < 60) return "${minutes}m left"
    val rest = minutes % 60
    return "${minutes / 60}h${if (rest > 0) " ${rest}m" else ""} left"
}

/** When something was watched: relative for a day, then the date. */
fun watchedAgo(time: Long, now: Long = System.currentTimeMillis()): String {
    val minutes = Math.round((now - time) / 60_000.0)
    return when {
        minutes < 1 -> "Just now"
        minutes < 60 -> "$minutes min ago"
        minutes < 1440 -> "${Math.round(minutes / 60.0)} h ago"
        else -> DateFormat.getDateInstance(DateFormat.SHORT).format(Date(time))
    }
}

/** The share watched, for a progress bar; null when there is nothing to draw it from. */
fun watchedFraction(position: Double, duration: Double): Float? =
    if (duration.isFinite() && duration > 0 && position.isFinite()) (position / duration).toFloat().coerceIn(0f, 1f) else null

/** A history row's second line: "S1 E4 · 28 min left". */
fun historyMeta(entry: HistoryEntry): String =
    listOfNotNull(entry.episodeLabel?.takeIf { it.isNotBlank() }, timeLeft(entry.position, entry.duration)).joinToString(" · ")

/** Its third line: "Dulo · 34 min ago". */
fun historyNote(entry: HistoryEntry, now: Long = System.currentTimeMillis()): String =
    "${entry.provider} · ${watchedAgo(entry.lastWatched, now)}"
