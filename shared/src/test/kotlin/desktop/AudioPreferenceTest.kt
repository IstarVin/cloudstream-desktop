package desktop

import desktop.player.AudioPreference
import desktop.player.AudioTrackInfo
import desktop.player.EmbeddedSubInfo
import desktop.player.EmbeddedSubtitlePreference
import desktop.player.Languages
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioPreferenceTest {
    @Serializable data class LanguageCase(val code: String? = null, val label: String? = null, val expected: String? = null)
    @Serializable data class OriginalCase(val name: String, val type: String? = null, val tags: List<String> = emptyList(), val expected: String? = null)
    @Serializable data class TrackCase(
        val lang: String? = null,
        val label: String? = null,
        val default: Boolean = false,
        val main: Boolean = false,
        val dub: Boolean = false,
        val auxiliary: Boolean = false,
        val forced: Boolean = false,
    )
    @Serializable data class AudioCase(
        val name: String,
        val type: String? = null,
        val tags: List<String> = emptyList(),
        val dubbed: Boolean = false,
        val chosen: String? = null,
        val tracks: List<TrackCase>,
        val expected: Int? = null,
    )
    @Serializable data class Cases(
        val languages: List<LanguageCase>,
        val original: List<OriginalCase>,
        val audio: List<AudioCase>,
        val embeddedSubs: List<AudioCase>,
    )

    // The web UI's tests read the same file (web/src/lib/player/audio.test.ts).
    private val cases = Json.decodeFromString<Cases>(File("../testdata/audio-cases.json").readText())

    @Test
    fun normalizesLanguages() {
        for (c in cases.languages) assertEquals(c.expected, Languages.normalize(c.code, c.label), "${c.code} / ${c.label}")
    }

    @Test
    fun infersTheOriginalLanguage() {
        for (c in cases.original) assertEquals(c.expected, AudioPreference.originalLanguage(c.type, c.tags), c.name)
    }

    @Test
    fun picksAudio() {
        for (c in cases.audio) {
            val tracks = c.tracks.map { AudioTrackInfo(it.lang, it.label, it.default, it.main, it.dub, it.auxiliary) }
            val original = AudioPreference.originalLanguage(c.type, c.tags)
            assertEquals(c.expected, AudioPreference.pick(tracks, original, c.type, c.dubbed, c.chosen), c.name)
        }
    }

    @Test
    fun picksEmbeddedSubtitles() {
        for (c in cases.embeddedSubs) {
            val tracks = c.tracks.map { EmbeddedSubInfo(it.lang, it.label, it.default, it.forced) }
            assertEquals(c.expected, EmbeddedSubtitlePreference.pick(tracks, c.dubbed), c.name)
        }
    }
}
