package desktop.api

import desktop.plugins.SettingField
import kotlinx.serialization.Serializable

// Stable shapes for the web UI, the mpv script and the Android app. Nothing here mirrors Cloudstream's classes directly, so a library
// update can't change what the UI sees.

@Serializable
data class ProviderDto(
    /** The provider's id: its name, plus its repo's name when an earlier repo has a provider of the same name. */
    val name: String,
    /** The id of the plugin that registered it ([PluginDto.id]). */
    val plugin: String,
    val mainUrl: String,
    val lang: String,
    val types: List<String>,
    val nsfw: Boolean,
    val hasMainPage: Boolean,
    val iconUrl: String?,
    /** When its plugin was first installed, kept across updates (repo mode); null in dev mode. Picks between providers that share a site. */
    val installedAt: Long? = null,
)

/** Plays a title on a device without choosing an episode: the movie, or the episode to resume or watch next. */
@Serializable
data class PlayTitleRequest(
    val provider: String,
    val url: String,
    /** A device id from /api/cast/devices; the server's mpv when null. */
    val device: String? = null,
)

@Serializable
data class PluginDto(
    /** Unique among the plugins: the name, qualified by the repo in repo mode. API paths take this. */
    val id: String,
    val name: String,
    val version: Int?,
    val description: String?,
    val status: String,
    val error: String?,
    val nsfw: Boolean,
    val tvTypes: List<String>,
    val enabled: Boolean,
    val providers: List<String>,
    val lastUsed: Long,
    /** Preference files the plugin opened; the settings form edits these. */
    val settingsFiles: List<String>,
    /** References into the runtime that won't link, found at load (see LinkageCheck). */
    val linkage: List<String> = emptyList(),
    /** The first linkage error a call into the plugin hit. */
    val runtimeLinkage: String? = null,
    /** Repo mode: the version the repo offers (when it publishes a desktop jar). */
    val available: Int? = null,
    /** Repo mode: the version a rollback would restore. */
    val previous: Int? = null,
    /** Labelled settings the plugin declares; the form shows any other keys below them. */
    val settingsSchema: List<SettingField> = emptyList(),
    /** Icon declared by the plugin source; available even when the plugin is disabled. */
    val iconUrl: String? = null,
    /** Repo mode: the URL of the repo it comes from. */
    val repo: String? = null,
)

/** A configured plugin repo. */
@Serializable
data class RepoDto(
    val url: String,
    /** The `name` from its `repo.json`, once read. */
    val name: String? = null,
    /** Why its index couldn't be read on the last check. */
    val error: String? = null,
    /** The icon declared by the repository, if available. */
    val iconUrl: String? = null,
)

@Serializable
data class PluginSourceDto(
    /** `dev` (the local extensions repo, built with gradle) or `repo` (published jars). */
    val mode: String,
    val devPath: String,
    val devAvailable: Boolean,
    /** Repo URLs in priority order: the earlier one wins when two publish the same plugin. */
    val repoUrls: List<String>,
    val repoName: String? = null,
    /** When the repo's index was last read, or 0. */
    val checkedAt: Long = 0,
    val error: String? = null,
    /** Ids of installed plugins with a newer version in their repo. */
    val updates: List<String> = emptyList(),
    /** The repos in [repoUrls] order, with their names; plugins are grouped by these. */
    val repos: List<RepoDto> = emptyList(),
)

@Serializable
data class UpdateResult(val failed: Map<String, String>, val source: PluginSourceDto)

@Serializable
data class BrowserCheckDto(val id: String, val kind: String, val host: String, val url: String, val since: Long, val solving: Boolean)

@Serializable
data class BrowserStatusDto(
    val running: Boolean,
    /** The mode Chromium is running in (a manual check switches it to `headed`). */
    val mode: String?,
    val configuredMode: String,
    val executable: String?,
    val userAgent: String?,
    val error: String?,
    val checks: List<BrowserCheckDto>,
    /** Hosts with a saved Cloudflare clearance. */
    val clearances: List<String>,
)

@Serializable
data class SearchItem(
    val provider: String,
    val name: String,
    val url: String,
    val type: String?,
    val poster: String?,
    val posterHeaders: Map<String, String>? = null,
    val quality: String? = null,
    val year: Int? = null,
    val score: Double? = null,
)

@Serializable
data class HomeSection(val index: Int, val name: String, val horizontal: Boolean)

@Serializable
data class HomeRow(val name: String, val horizontal: Boolean, val items: List<SearchItem>)

@Serializable
data class HomePage(val rows: List<HomeRow>, val hasNext: Boolean)

@Serializable
data class Actor(val name: String, val image: String?, val role: String?)

@Serializable
data class Season(val season: Int, val name: String?, val displaySeason: Int?)

@Serializable
data class Episode(
    val data: String,
    val name: String?,
    val season: Int?,
    val episode: Int?,
    val poster: String?,
    val description: String?,
    val date: Long?,
    val runtime: Int?,
    /** "Dubbed"/"Subbed" for anime, null otherwise. */
    val dub: String? = null,
    val progress: Progress? = null,
)

@Serializable
data class Progress(val position: Double, val duration: Double, val watched: Boolean, val updated: Long)

@Serializable
data class Details(
    val provider: String,
    val url: String,
    val name: String,
    val type: String,
    /** movie | series | anime | live | torrent | other */
    val kind: String,
    val poster: String?,
    val posterHeaders: Map<String, String>? = null,
    val background: String?,
    val logo: String?,
    val plot: String?,
    val year: Int?,
    val tags: List<String>,
    val score: Double?,
    val duration: Int?,
    val contentRating: String?,
    val showStatus: String?,
    val actors: List<Actor>,
    val trailers: List<String>,
    val recommendations: List<SearchItem>,
    val seasons: List<Season>,
    val episodes: List<Episode>,
    /** For movies and live streams: the `data` passed to loadLinks. */
    val movieData: String?,
    val movieProgress: Progress? = null,
    val nsfw: Boolean,
    val bookmarked: String? = null,
    /** MyAnimeList and AniList ids, when the provider sets them (anime); used for AniSkip. */
    val malId: Int? = null,
    val aniListId: Int? = null,
    /** IMDb id (tt…), when the provider sets it; used for IntroDB on TV shows. */
    val imdbId: String? = null,
    /** Put together from the downloads so it could be played at once: `/load` without `play` has the rest. */
    val partial: Boolean = false,
    /** False for what is a file on the server already. */
    val downloadable: Boolean = true,
)

/** The library of files on the server, for its settings. */
@Serializable
data class LocalLibraryDto(
    val folders: List<LocalFolderDto>,
    val scanning: Boolean,
    val tmdb: LocalTmdbDto,
    /** `GET /local/browse` can look for folders. */
    val browsable: Boolean = false,
    /** Another number whenever the source shows something else than before, which the counts don't always tell. */
    val version: Long = 0,
)

/** The folders in one folder of the server; without a [location] the places to start from. */
@Serializable
data class LocalPlaceDto(val location: String?, /** The folder around it, null at a place to start from. */ val parent: String?, val folders: List<LocalPlace>) {
    @Serializable
    data class LocalPlace(val name: String, val location: String)
}

/** How looking titles up in TMDB goes. */
@Serializable
data class LocalTmdbDto(
    /** own | builtin: whose API key is used. */
    val key: String,
    /** Why it couldn't be asked last time. */
    val error: String? = null,
    /** Titles that are still to be looked up in the current run. */
    val left: Int = 0,
    val matched: Int = 0,
    /** Titles without an entry that somebody could pick one for. */
    val unsure: Int = 0,
)

/** A title by the name of its files, and what it was taken for in TMDB. */
@Serializable
data class LocalTitleDto(
    val id: Long,
    val name: String,
    val year: Int? = null,
    val show: Boolean,
    /** One of its files, below the folder. */
    val file: String,
    /** new | auto | picked | unsure | none */
    val match: String,
    val found: LocalMatchDto? = null,
)

/** An entry in TMDB that a title is or could be. */
@Serializable
data class LocalMatchDto(val tmdbId: Int, val name: String, val year: Int? = null, val poster: String? = null, val plot: String? = null)

/** What a title is: the entry with [tmdbId], or none; with [again] what looking it up once more finds. */
@Serializable
data class LocalMatchRequest(val tmdbId: Int? = null, val again: Boolean = false)

@Serializable
data class LocalFolderDto(
    val id: Long,
    val location: String,
    /** What its section on Home is called. */
    val name: String,
    /** auto | movies | shows | other */
    val kind: String,
    val onHome: Boolean,
    /** added | name | year */
    val sort: String,
    /** Landscape pictures instead of posters. */
    val wide: Boolean,
    val titles: Int,
    /** When it was last read, in milliseconds; 0 for not yet. */
    val scannedAt: Long,
    /** Why it couldn't be read last time. */
    val error: String? = null,
)

@Serializable
data class LocalFolderRequest(val location: String, val name: String? = null, val kind: String = "auto")

/** What to change about a folder; the rest stays. */
@Serializable
data class LocalFolderChange(
    val name: String? = null, val kind: String? = null, val onHome: Boolean? = null, val sort: String? = null, val wide: Boolean? = null,
)

@Serializable
data class LinkDto(
    val id: String,
    val source: String,
    val name: String,
    val quality: Int,
    val qualityLabel: String,
    /** VIDEO | M3U8 | DASH | TORRENT | MAGNET */
    val type: String,
    val drm: Boolean,
    val playable: Boolean,
    /** Played through the header-injecting proxy instead of directly. */
    val proxied: Boolean,
    val host: String,
    /** Arrival order within its episode's links. */
    val order: Int = 0,
    /** The source's success ratio for this provider, smoothed so a new source starts at 0.5. */
    val score: Double = 0.5,
    val successes: Int = 0,
    val failures: Int = 0,
)

@Serializable
data class SubtitleDto(
    val id: String,
    val lang: String,
    val url: String,
    /** ass | vtt | srt | ttml, from the URL; null when it doesn't say (`/api/subtitle` sniffs the content). */
    val format: String? = null,
)

@Serializable
data class LinkEvent(val provider: String, val data: String, val link: LinkDto? = null, val subtitle: SubtitleDto? = null)

@Serializable
data class HistoryEntry(
    val provider: String,
    val url: String,
    val title: String,
    val poster: String?,
    val type: String?,
    val lastWatched: Long,
    val episodeLabel: String? = null,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    /** The title's wide picture; null when its source has none, or it was last played before these were kept. */
    val background: String? = null,
    /** The picture of the episode in [episodeLabel]. */
    val episodeImage: String? = null,
    /** What to hand the player for the episode in [episodeLabel], or the film; null when nothing of it was saved. */
    val episodeData: String? = null,
) {
    /** What to show in a wide frame, best first: the next stands in when one doesn't load. */
    val wideImages: List<String> get() = listOfNotNull(episodeImage, background, poster).distinct()
}

@Serializable
data class ContinueEntry(
    val provider: String,
    val url: String,
    val title: String,
    val poster: String?,
    val episodeData: String,
    val episodeLabel: String?,
    val position: Double,
    val duration: Double,
    val updated: Long,
    /** As in [HistoryEntry]. */
    val background: String? = null,
    val episodeImage: String? = null,
    /** The episode wasn't started: it follows the one watched last, which is finished. */
    val upNext: Boolean = false,
) {
    val wideImages: List<String> get() = listOfNotNull(episodeImage, background, poster).distinct()
}

@Serializable
data class Bookmark(
    val provider: String,
    val url: String,
    val title: String,
    val poster: String?,
    val type: String?,
    val list: String,
    val added: Long,
)

@Serializable
data class BookmarkRequest(
    val provider: String,
    val url: String,
    val title: String = "",
    val poster: String? = null,
    val type: String? = null,
    /** watching | planned | completed | dropped; null removes the bookmark. */
    val list: String? = null,
)

/** What to play: an episode (or movie) of a title. The server resolves links and picks one unless [linkId] is set. */
@Serializable
data class PlayRequest(
    val provider: String,
    val url: String,
    val data: String,
    val linkId: String? = null,
    val subtitleIds: List<String> = emptyList(),
    val startAt: Double? = null,
)

/**
 * The arguments of a player command. For "speed", [type] is hold, lock, unlock or release, and [value] the rate to hold.
 *
 * A "seek" of [type] [SCRUB] is one point of a drag along a remote's progress bar: the player holds still and shows that
 * point, until a "seek" without the type says where the drag ended. The remote repeats the point while the finger rests,
 * so a player that hears nothing for [SCRUB_TIMEOUT_MS] takes the remote to be gone and carries on.
 */
@Serializable
data class PlayerCommand(
    val seconds: Double? = null,
    val relative: Boolean = false,
    val type: String? = null,
    val id: String? = null,
    val value: Double? = null,
    val linkId: String? = null,
) {
    companion object {
        const val SCRUB = "scrub"
        const val SCRUB_TIMEOUT_MS = 3000L
        /** The commands that leave a drag going. Any other ends it: they pause, or change what plays. */
        val BESIDE_SCRUB = setOf("seek", "volume", "speed", "track", "sub-add")
    }
}

@Serializable
data class PluginSettingsDto(val files: Map<String, List<PrefEntry>>)

@Serializable
data class PrefEntry(
    val key: String,
    /** string | boolean | int | long | float | stringSet */
    val type: String,
    val value: String?,
    /** Default the plugin passed when it last read the key. */
    val default: String? = null,
)

@Serializable
data class DeviceAuthorization(
    val userCode: String,
    val deviceCode: String,
    val verificationUri: String,
    val expiresIn: Int,
    val interval: Int,
    /** RFC 8628: [verificationUri] with the user code filled in (`…/activate?code=ABC123`), for a QR code. Local mode only. */
    val verificationUriComplete: String? = null,
)

@Serializable
data class AuthSession(val id: String, val name: String, val createdAt: Long, val expiresAt: Long, val current: Boolean)

@Serializable
data class AuthResult(val status: String, val token: String? = null, val expiresAt: Long? = null)

@Serializable
data class SearchResults(val provider: String, val items: List<SearchItem>)

@Serializable
data class StatusDto(
    val building: Boolean,
    val plugins: Int,
    val loaded: Int,
    val providers: Int,
    val mpvRunning: Boolean,
    /** Whether the server can play in mpv (off on a headless host such as Docker). */
    val mpvAvailable: Boolean = false,
    val authed: Boolean,
    val loopback: Boolean,
    /** What the server can download with; older servers omit it. */
    val downloads: DownloadToolsDto = DownloadToolsDto(),
)

@Serializable
data class AuthStatus(
    val authed: Boolean,
    val loopback: Boolean,
    /** This and [workerUrl] matter only with servers up to 1.1, which could sign in through a central Worker. */
    val configured: Boolean = true,
    val workerUrl: String = "",
    val serverName: String = "Cloudstream server",
    /** `local`: this server approves devices itself, as all do now; `worker`: the central Worker does. Older servers omit it. */
    val mode: String = "worker",
    /** Whether direct password sign-in is available. */
    val passwordSet: Boolean = false,
    /** Nobody is signed in and no password is set, so the server log shows a one-time sign-in link. */
    val claimable: Boolean = false,
)

/** Whether and how this server shares its data with others through a hub, see docs/SYNC.md. Counts are by kind of item. */
@Serializable
data class SyncStatusDto(
    /** `off`; `choose`: connected, but somebody has to say how to join; `joined`. */
    val state: String,
    val url: String = "",
    /** The hub is set by the server's environment and can't be changed through the API. */
    val fixed: Boolean = false,
    /** When the last exchange with the hub worked, or 0 if none did since the server started. */
    val lastSync: Long = 0,
    /** Why the last one didn't. */
    val error: String? = null,
    /** How many changes wait to be sent. */
    val pending: Int = 0,
    /** What the hub had when it was looked at for joining. */
    val hub: Map<String, Int>? = null,
    val local: Map<String, Int> = emptyMap(),
    /** Why a server that was joined isn't any more: `emptied` (the hub has nothing now) or `restored` (a backup was put back). */
    val paused: String? = null,
    /** What was here before something took its place, newest first. */
    val backups: List<SyncBackupDto> = emptyList(),
)

@Serializable
data class SyncBackupDto(
    val id: String,
    val at: Long,
    /** What it was made before: `join` (the hub's data was used), `merge`, `replaced` (another server replaced the hub's data) or `restore`. */
    val reason: String,
    val counts: Map<String, Int>,
)

@Serializable
data class SyncConnectRequest(val url: String, val key: String)

@Serializable
data class SyncJoinRequest(
    /** `hub`: its data in place of what is here; `merge`: both together. */
    val use: String,
    /** With `merge`, whether this server's source profiles stay instead of the hub's. */
    val keepProfiles: Boolean = false,
)

@Serializable
data class SyncRestoreRequest(val id: String)

/** A pending device sign-in, as shown to the person approving it (local mode). */
@Serializable
data class DeviceRequest(val deviceName: String, val address: String, val requestedAt: Long)

/**
 * A pending device sign-in offered to signed-in devices without typing its code (local mode). The approver must pick
 * the code the new device shows from [choices] (the real code and two decoys, shuffled, fixed per request); a wrong
 * pick declines the request, so a stray or spoofed request can't be approved by tapping through.
 */
@Serializable
data class PendingDevice(val id: String, val deviceName: String, val address: String, val requestedAt: Long, val choices: List<String>)

/**
 * Marks an episode watched or not, or (with [position]) saves how far a client's own player got. Saving a position
 * also records the title in the history, as playing it in mpv does.
 */
@Serializable
data class ProgressRequest(
    val provider: String,
    val url: String,
    val data: String,
    val watched: Boolean = false,
    val position: Double? = null,
    val duration: Double? = null,
    val label: String? = null,
)

/** Marks several episodes of a title watched or not, such as a season. [data] is in play order. */
@Serializable
data class MarksRequest(val provider: String, val url: String, val data: List<String>, val watched: Boolean)

@Serializable
data class ResumeDto(val position: Double?)

/** A link a client played (or failed to), for its source's success history. */
@Serializable
data class LinkReport(val link: String, val success: Boolean)

/** A ClearKey content key, as the 32-hex-digit key id and key. */
@Serializable
data class ClearKeyDto(val kid: String?, val key: String)

/** What a client's own player opens for a link: usually a server proxy path, relative to the server root. */
@Serializable
data class StreamDto(
    val url: String,
    /** VIDEO | M3U8 | DASH */
    val type: String,
    /** Request headers the player must send; empty for proxied URLs (the proxy adds them). */
    val headers: Map<String, String> = emptyMap(),
    val proxied: Boolean,
    val clearKey: ClearKeyDto? = null,
)

/** One audio track of a file the server can convert for a browser; [index] counts audio tracks only. */
@Serializable
data class ConvertTrackDto(
    val index: Int,
    val codec: String,
    val channels: Int? = null,
    val lang: String? = null,
    val title: String? = null,
    val default: Boolean = false,
    /** Commentary or audio description. */
    val auxiliary: Boolean = false,
)

/**
 * A file whose audio the server can convert to AAC. [offset] is how many seconds the converted stream's times run ahead.
 * [videoRange] is DOLBY_VISION, HDR10 or HLG, and null for SDR or unknown.
 */
@Serializable
data class ConvertInfoDto(val duration: Double, val offset: Int, val audio: List<ConvertTrackDto>, val videoRange: String? = null)

/** A text subtitle track muxed into a Matroska stream. [header] is the ASS script header for an ASS/SSA track. */
@Serializable
data class EmbeddedTrackDto(
    val number: Long,
    val codec: String,
    val ass: Boolean,
    val lang: String? = null,
    val name: String? = null,
    val header: String? = null,
    val default: Boolean = false,
    val forced: Boolean = false,
)

/** One block of an embedded track: plain or WebVTT cue text, or for ASS the event line without its times. */
@Serializable
data class EmbeddedCueDto(val track: Long, val start: Long, val duration: Long, val text: String)

/**
 * Embedded subtitles read so far from a proxied stream. [matroska] is null while unknown and false when the stream
 * isn't Matroska (nothing will ever come). [tracks] is sent only when the client's count is out of date.
 */
@Serializable
data class EmbeddedSubsDto(
    val matroska: Boolean?,
    val version: Int,
    val next: Int,
    val tracks: List<EmbeddedTrackDto>? = null,
    val cues: List<EmbeddedCueDto> = emptyList(),
)

/**
 * A download on the server, the way Cloudstream's downloader tracks one: a queued episode or movie, found again by
 * (provider, data). [status] is pending | resolving | downloading | paused | done | failed | stopped.
 */
@Serializable
data class DownloadDto(
    val id: Long,
    val provider: String,
    /** The title's url, for opening its page. */
    val url: String,
    /** The episode's (or movie's) `data`. */
    val data: String,
    val title: String,
    val poster: String? = null,
    /** The provider's TvType name. */
    val type: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeName: String? = null,
    /** "Dubbed" or "Subbed" for anime, as the episode's list showed it: both versions of an episode can be downloaded. */
    val dub: String? = null,
    /** auto (the download profile picks the link) | mirror (the user picked one). */
    val mode: String,
    val status: String,
    /** The link being (or last) downloaded. */
    val source: String? = null,
    val quality: String? = null,
    val bytesDone: Long = 0,
    /** 0 while unknown; an estimate for HLS. */
    val bytesTotal: Long = 0,
    /** Bytes a second, while downloading. */
    val speed: Long = 0,
    /** Seconds left, when known. */
    val eta: Long? = null,
    /** Why it failed; on a `pending` row, what it waits for before the server tries again by itself. */
    val error: String? = null,
    /** The finished file's name, once done. */
    val fileName: String? = null,
    /** A finished download whose file is no longer on the server's disk (moved or deleted outside the app); starting it again downloads it anew. */
    val missing: Boolean = false,
    val position: Int = 0,
    val created: Long,
    val updated: Long,
)

/**
 * What changed since the last event of one `/api/downloads/events?delta=1` stream (its `changes` event; the first event is
 * always the whole list): [rows] are new or changed, [removed] are gone. The list is ordered by position, then id.
 */
@Serializable
data class DownloadChanges(val rows: List<DownloadDto> = emptyList(), val removed: List<Long> = emptyList())

/**
 * Starts a download of one episode or movie. With [linkId] (from /api/links) that link is downloaded, as Cloudstream's "download mirror".
 * An item already downloaded is left as it is unless [replace] is set: then its file is deleted and it downloads again.
 */
@Serializable
data class DownloadRequest(
    val provider: String,
    val url: String,
    val data: String,
    val linkId: String? = null,
    val replace: Boolean = false,
)

/**
 * One action on several downloads at once (`POST /api/downloads/bulk`): `pause`, `resume`, `retry`, `cancel` (stop and delete
 * what each has) or `clear` (remove failed and stopped rows with their partial files). Rows the action doesn't apply to are skipped.
 */
@Serializable
data class DownloadBulkRequest(val action: String, val ids: List<Long>)

/** How many rows a bulk action changed. */
@Serializable
data class DownloadBulkResult(val changed: Int)

/** Whether this server can download, and with what (version strings of the tools found; null when missing). */
@Serializable
data class DownloadToolsDto(
    val enabled: Boolean = false,
    val ytDlp: String? = null,
    val aria2c: String? = null,
    val ffmpeg: String? = null,
    /** The server in the app downloads by itself, without any of them. */
    val builtIn: Boolean = false,
) {
    /** Both downloaders are needed: aria2c for files, yt-dlp for HLS. */
    val available get() = enabled && (builtIn || ytDlp != null && aria2c != null)
}
