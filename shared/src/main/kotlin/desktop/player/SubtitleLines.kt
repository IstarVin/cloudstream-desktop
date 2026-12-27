package desktop.player

import kotlin.math.abs

/** A line of a subtitle with the times its file gives it, in milliseconds. */
data class SubtitleLine(val start: Long, val end: Long, val text: String)

/**
 * A subtitle as the list to sync it by: the viewer picks the line they hear. A delay is in milliseconds too, and a
 * positive one shows the lines later. The web UI has the same rules in `web/src/lib/player/subtitle-lines.ts`.
 */
object SubtitleLines {
    /** Two pieces of one line can be this far apart, as ASS rounds its times. */
    private const val JOIN_MS = 10L
    private val TAGS = Regex("""\{[^}]*\}""")
    private val DRAWING = Regex("""\\p[1-9]""")

    /**
     * [lines] in the order they are said, without the empty ones. One that is given in pieces, as an animated sign is or
     * a WebVTT line that others overlap, is a single line.
     */
    fun tidy(lines: List<SubtitleLine>): List<SubtitleLine> {
        val tidy = mutableListOf<SubtitleLine>()
        val last = mutableMapOf<String, Int>()
        for (line in lines.sortedBy { it.start }) {
            val text = line.text.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("\n")
            if (text.isEmpty()) continue
            val at = last[text]
            if (at != null && line.start <= tidy[at].end + JOIN_MS) {
                tidy[at] = tidy[at].copy(end = maxOf(tidy[at].end, line.end))
            } else {
                last[text] = tidy.size
                tidy += SubtitleLine(line.start, line.end, text)
            }
        }
        return tidy
    }

    /** The words of an ASS event, which has none if it draws a shape. */
    fun assText(raw: String): String {
        if (TAGS.findAll(raw).any { DRAWING.containsMatchIn(it.value) }) return ""
        return raw.replace(TAGS, "").replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " ")
    }

    /** The place in [lines] of the last one that has started at [time] in the file, or -1 before the first. */
    fun at(lines: List<SubtitleLine>, time: Long): Int {
        var from = 0
        var to = lines.size
        while (from < to) {
            val middle = (from + to) / 2
            if (lines[middle].start <= time) from = middle + 1 else to = middle
        }
        return from - 1
    }

    /** How much of [line] has been said at [time] in the file, from 0 to 1; null before it and once it is over. */
    fun progress(line: SubtitleLine, time: Long): Float? =
        if (time < line.start || time >= line.end) null else (time - line.start).toFloat() / (line.end - line.start)

    /** The delay that has [line] start now, at [position] in the video. */
    fun delay(line: SubtitleLine, position: Long): Long = position - line.start

    /** "1.25 s later" */
    fun describe(delay: Long): String {
        val hundredths = (abs(delay) + 5) / 10
        if (hundredths == 0L) return "No delay"
        val rest = (hundredths % 100).toString().padStart(2, '0').trimEnd('0')
        return "${hundredths / 100}${if (rest.isEmpty()) "" else ".$rest"} s ${if (delay > 0) "later" else "earlier"}"
    }
}
