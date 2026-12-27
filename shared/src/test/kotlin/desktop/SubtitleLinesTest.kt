package desktop

import desktop.player.SubtitleLine
import desktop.player.SubtitleLines
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class SubtitleLinesTest {
    @Serializable data class Line(val start: Long, val end: Long, val text: String)
    @Serializable data class TidyCase(val name: String, val lines: List<Line>, val expected: List<Line>)
    @Serializable data class AssCase(val raw: String, val expected: String)
    @Serializable data class AtCase(val time: Long, val expected: Int)
    @Serializable data class ProgressCase(val start: Long, val end: Long, val time: Long, val expected: Float?)
    @Serializable data class DelayCase(val start: Long, val position: Long, val expected: Long)
    @Serializable data class DescriptionCase(val delay: Long, val expected: String)
    @Serializable data class Cases(
        val tidy: List<TidyCase>,
        val ass: List<AssCase>,
        val at: List<AtCase>,
        val starts: List<Long>,
        val progress: List<ProgressCase>,
        val delays: List<DelayCase>,
        val descriptions: List<DescriptionCase>,
    )

    // The web UI's tests read the same file (web/src/lib/player/subtitle-lines.test.ts).
    private val cases = Json.decodeFromString<Cases>(File("../testdata/subtitle-line-cases.json").readText())

    private fun List<Line>.lines() = map { SubtitleLine(it.start, it.end, it.text) }

    @Test
    fun tidiesTheList() {
        for (c in cases.tidy) assertEquals(c.expected.lines(), SubtitleLines.tidy(c.lines.lines()), c.name)
    }

    @Test
    fun readsAssText() {
        for (c in cases.ass) assertEquals(c.expected, SubtitleLines.assText(c.raw), c.raw)
    }

    @Test
    fun findsTheLineAtATime() {
        val lines = cases.starts.map { SubtitleLine(it, it + 500, "Line") }
        for (c in cases.at) assertEquals(c.expected, SubtitleLines.at(lines, c.time), "${c.time}")
        assertEquals(-1, SubtitleLines.at(emptyList(), 5))
    }

    @Test
    fun tellsHowMuchOfALineWasSaid() {
        for (c in cases.progress) assertEquals(c.expected, SubtitleLines.progress(SubtitleLine(c.start, c.end, "Line"), c.time), "$c")
    }

    @Test
    fun delaysToThePickedLine() {
        for (c in cases.delays) assertEquals(c.expected, SubtitleLines.delay(SubtitleLine(c.start, c.start + 1000, "Line"), c.position))
        for (c in cases.descriptions) assertEquals(c.expected, SubtitleLines.describe(c.delay))
    }
}
