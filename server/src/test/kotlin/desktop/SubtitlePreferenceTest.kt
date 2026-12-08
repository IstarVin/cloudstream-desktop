package desktop

import com.lagradost.cloudstream3.SubtitleFile
import desktop.links.ResolvedSubtitle
import desktop.player.SubtitlePreference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SubtitlePreferenceTest {
    @Suppress("DEPRECATION")
    private fun sub(id: String, label: String) = ResolvedSubtitle(id, SubtitleFile(label, "https://example.com/$id"))

    @Test
    fun matchesSourceLabelsAtWordBoundaries() {
        assertTrue(SubtitlePreference.matchesSource("English (Reanime)", "Reanime HD-1 SUB", ""))
        assertTrue(SubtitlePreference.matchesSource("English [AnimeX]", "other", "animex SUB"))
        assertFalse(SubtitlePreference.matchesSource("English (Anime)", "AnimeX SUB", ""))
        assertFalse(SubtitlePreference.matchesSource("English", "Reanime HD-1 SUB", ""))
    }

    @Test
    fun waitsForMatchingSubtitlesAndFallsBackAfterResolution() {
        val other = sub("1", "English (AnimeX)")
        val matching = sub("2", "English (Reanime)")
        assertEquals(emptyList(), SubtitlePreference.order(listOf(other), "Reanime HD-1", "", false) { it.sub.lang })
        assertEquals(listOf(matching), SubtitlePreference.order(listOf(other, matching), "Reanime HD-1", "", false) { it.sub.lang })
        assertEquals(listOf(matching, other), SubtitlePreference.order(listOf(other, matching), "Reanime HD-1", "", true) { it.sub.lang })
        assertEquals(listOf(other), SubtitlePreference.order(listOf(other), "Reanime HD-1", "", true) { it.sub.lang })
    }

    @Test
    fun putsEnglishFirstBeforeSourceWithinEachGroup() {
        val french = sub("1", "French (Reanime)")
        val otherEnglish = sub("2", "English (AnimeX)")
        val englishHere = sub("3", "English (Reanime)")
        val ordered = SubtitlePreference.order(listOf(french, otherEnglish, englishHere), "Reanime HD-1", "", true) { it.sub.lang }
        assertEquals(listOf(englishHere, otherEnglish, french), ordered)
    }

    @Test
    fun splitsLanguageFromSourceLabel() {
        assertEquals("English" to "Reanime", SubtitlePreference.split("English (Reanime)"))
        assertEquals("Português [BR]" to "AnimeX", SubtitlePreference.split("Português [BR] [AnimeX]"))
        assertEquals("English" to null, SubtitlePreference.split("English"))
        assertEquals("(Reanime)" to "Reanime", SubtitlePreference.split("(Reanime)"))
    }

    @Test
    fun sectionsGroupByLanguageWithTheLinksSourceFirst() {
        val subs = listOf("Spanish", "English (AnimeX)", "Arabic (AnimeX)", "French (Reanime)", "English (Reanime)", "German")
        val sections = SubtitlePreference.sections(subs, "Reanime HD-1", "") { it }
        assertEquals(listOf("English (Reanime)", "English (AnimeX)"), sections.preferred)
        assertEquals(listOf("French (Reanime)", "Arabic (AnimeX)", "German", "Spanish"), sections.other)
    }
}
