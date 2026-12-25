package desktop.player

import desktop.links.ResolvedSubtitle
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** One entry of mpv's `track-list`. */
internal class MpvTrack(val id: Int, val type: String, t: JsonObject) {
    val title = (t["title"] as? JsonPrimitive)?.contentOrNull
    val lang = (t["lang"] as? JsonPrimitive)?.contentOrNull
    val external = t.flag("external")
    val selected = t.flag("selected")
    /** Selected as the track of its type; mpv also marks the second subtitle (`secondary-sid`) as selected. */
    val current = selected && (t["main-selection"] as? JsonPrimitive)?.intOrNull != 1
    val hlsBitrate = (t["hls-bitrate"] as? JsonPrimitive)?.longOrNull ?: 0
    /** The id of the subtitle the server added as this track, from the address it gave mpv. */
    val subtitleId = (t["external-filename"] as? JsonPrimitive)?.contentOrNull?.let { SUBTITLE_ID.find(it) }?.groupValues?.get(1)
    val language get() = Languages.normalize(lang, title)
    val audioInfo = AudioTrackInfo(lang, title, default = t.flag("default"), auxiliary = t.flag("visual-impaired") || t.flag("commentary"))

    fun dto() = Track(id, type, title, lang, selected, external)

    /** Whether this is the track the server means by [key]: a track id, or the id of a subtitle it added. */
    fun matches(key: String) = key == id.toString() || key == subtitleId

    companion object {
        private val SUBTITLE_ID = Regex("/api/subtitle\\?id=([^&]+)")

        private fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull == true

        fun list(data: JsonElement?): List<MpvTrack> = (data as? JsonArray).orEmpty().mapNotNull {
            val t = it as? JsonObject ?: return@mapNotNull null
            MpvTrack((t["id"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null, (t["type"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null, t)
        }
    }
}

/**
 * Which track of one type plays in the loaded file, to tell a switch the viewer made inside mpv from the server's own.
 * `track-list` events come some time after the change they report, so one that still shows the track from before the
 * server's change must not count as a switch.
 */
internal class TrackSelection(private val type: String, tracks: List<MpvTrack>) {
    private var seen: MpvTrack? = current(tracks)
    /** What the server asked mpv to switch to and no event has shown yet, oldest first. */
    private val asked = ArrayDeque<String>()

    private fun current(tracks: List<MpvTrack>) = tracks.firstOrNull { it.type == type && it.current }

    private fun matches(track: MpvTrack?, key: String) = track?.matches(key) ?: (key == OFF)

    /** The server is about to switch to [key] (see [MpvTrack.matches], or [OFF]). */
    fun ask(key: String) {
        if (if (asked.isEmpty()) !matches(seen, key) else asked.last() != key) asked.addLast(key)
    }

    /** mpv refused the switch to [key]. */
    fun refused(key: String) {
        asked.remove(key)
    }

    /** Takes in a new track list; true when the viewer switched tracks. */
    fun switchedByViewer(tracks: List<MpvTrack>): Boolean {
        val now = current(tracks)
        val before = seen
        if (now?.id == before?.id) return false
        // The track went away with its file; nobody switched it off.
        if (now == null && tracks.none { it.type == type && it.id == before?.id }) return false
        seen = now
        val i = asked.indexOfFirst { matches(now, it) }
        repeat(i + 1) { asked.removeFirst() }
        return i < 0
    }

    companion object {
        /** mpv's value for `aid` and `sid` when no track plays. */
        const val OFF = "no"
    }
}

/** What the viewer chose to read; it holds for the item's next link too. */
internal sealed interface SubtitleChoice {
    data object Off : SubtitleChoice
    /** One of the provider's subtitles, added to the file by the server. */
    class Added(val sub: ResolvedSubtitle) : SubtitleChoice
    /** A track that came with the file. */
    class InFile(val track: MpvTrack) : SubtitleChoice {
        /** The one of [tracks] that stands for it: itself when the same file plays again, else the likeliest of another link's file. */
        fun among(tracks: List<MpvTrack>): MpvTrack? {
            val alike = tracks.filter { it.language == track.language && it.title == track.title }
            return alike.firstOrNull { it.id == track.id } ?: alike.firstOrNull() ?: tracks.firstOrNull { track.language != null && it.language == track.language }
        }
    }
}

/** What mpv's own configuration says about track selection, read when the connection opens. */
internal class TrackDefaults(val aid: String = "auto", val sid: String = "auto", alang: Boolean = false) {
    /** The user told mpv which audio to play. */
    val audioConfigured = alang || aid != "auto"
}
