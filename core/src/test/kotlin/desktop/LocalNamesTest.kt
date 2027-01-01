package desktop

import desktop.local.LocalKind
import desktop.local.LocalName
import desktop.local.LocalNames
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalNamesTest {
    @Serializable
    private data class Case(
        val path: String, val title: String, val root: String = "Media", val kind: String = "auto", val year: Int? = null, val show: Boolean? = null,
        val season: Int? = null, val episode: Int? = null, val lastEpisode: Int? = null, val episodeName: String? = null, val quality: Int? = null,
        val tmdbId: Int? = null, val imdbId: String? = null,
    )

    @Test
    fun `names are read as people and release groups write them`() {
        val cases = Json.decodeFromString<List<Case>>(File("../testdata/local-name-cases.json").readText())
        val wrong = cases.mapNotNull { c ->
            val parts = c.path.split('/')
            val expected = LocalName(
                c.title, c.year, c.show ?: (c.episode != null), c.season, c.episode, c.lastEpisode, c.episodeName, c.quality, c.tmdbId, c.imdbId,
            )
            val read = LocalNames.parse(c.root, parts.dropLast(1), parts.last(), LocalKind.of(c.kind))
            if (read == expected) null else "${c.path}\n  expected $expected\n  but was  $read"
        }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    @Test
    fun `samples and trailers are no titles`() {
        assertTrue(LocalNames.isExtra(listOf("Film (2000)", "Sample"), "film.mkv"))
        assertTrue(LocalNames.isExtra(listOf("Film (2000)"), "film-trailer.mkv"))
        assertTrue(LocalNames.isExtra(emptyList(), "sample.mkv"))
        assertFalse(LocalNames.isExtra(listOf("Film (2000)"), "Trailer Park Boys.mkv"))
    }

    @Test
    fun `titles are compared without accents and signs`() {
        assertEquals(LocalNames.key("Amélie & Co."), LocalNames.key("amelie and co"))
        assertEquals("進撃の巨人", LocalNames.key("進撃の巨人"))
    }
}
