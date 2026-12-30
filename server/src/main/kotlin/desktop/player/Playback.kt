package desktop.player

import com.lagradost.cloudstream3.utils.ExtractorLinkType
import desktop.api.Catalog
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Labels
import desktop.api.Mapper
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.config.Settings
import desktop.db.Store
import desktop.links.LinkHeaders
import desktop.links.LinkService
import desktop.links.LinkSet
import desktop.links.ResolvedLink
import desktop.links.ResolvedSubtitle
import desktop.links.StreamProxy
import desktop.plugins.PluginHost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory

/** One title being played: its details and episode list (one dub for anime), and which entry is current. */
class Item(
    val details: Details,
    val episodes: List<Episode>,
    val index: Int,
    val data: String,
    /** Built from finished downloads because the provider couldn't be reached: only the downloaded copy plays, no plugin calls. */
    val localOnly: Boolean = false,
) {
    val provider get() = details.provider
    val url get() = details.url
    val episode get() = episodes.getOrNull(index)
    val hasNext get() = index >= 0 && index + 1 < episodes.size
    val hasPrev get() = index > 0

    val label: String?
        get() = episode?.let { Labels.episode(it, index) }

    fun at(i: Int) = Item(details, episodes, i, episodes[i].data, localOnly)
}

/** How far a subtitle has come in the loaded file. */
private enum class SubtitleLoad { LOADING, LOADED, FAILED }

private class Session(var item: Item, set: LinkSet, val generation: Int, var startAt: Double?) {
    /** The episode's links. A newer list can take its place: resolved again after they expired, or by the sources sheet. */
    @Volatile var set: LinkSet = set
    /** The connection to the mpv this item plays in, once that runs. */
    var ipc: MpvIpc? = null
    /** What the viewer picked while mpv was still starting. */
    var early: ResolvedLink? = null
    /** mpv couldn't be started for this item. */
    var mpvFailed = false
    val tried = mutableSetOf<String>()
    val failed = mutableSetOf<String>()
    var link: ResolvedLink? = null
    /** mpv's playlist entry of [link]; null from the moment another link is picked until mpv has taken that one. */
    var entryId: Long? = null
    /** The list the loaded file's link came from. */
    var fileSet: LinkSet? = null
    /** The subtitles added to the loaded file, by id. */
    val subs = mutableMapOf<String, SubtitleLoad>()
    /** The subtitles the item was started with. */
    var chosenSubs: List<ResolvedSubtitle> = emptyList()
    /** What the viewer chose; null leaves it to the automatic pick. Links come and go, this stays. */
    var subtitle: SubtitleChoice? = null
    /** Whether it's settled which subtitle shows in the loaded file. */
    var subtitleSelectionMade = false
    /** The selected tracks of the loaded file, once known. */
    var audioSelection: TrackSelection? = null
    var subSelection: TrackSelection? = null
    var playStartedAt: Double? = null
    var recordedSuccess = false
    /** The viewer picked [link] themselves. */
    var pickedByHand = false
    /** The next episode's links, once the prefetch near the end has started. */
    var nextSet: LinkSet? = null
    /** AniSkip ranges for the loaded file, and the ones already skipped in it. */
    var skips: List<SkipRange> = emptyList()
    val skipped = mutableSetOf<SkipRange>()
    var skipsRequested = false
    var lastSaved = 0L
    var finished = false
    /** True once mpv has loaded the current link; position events before that belong to the previous file. */
    var fileLoaded = false
    /** Waits for the file to load, then looks after it (tracks, subtitles, a host that goes silent), until another file or item takes its place. */
    var fileJob: Job? = null
    /** Bumped whenever a link starts being picked, by hand or automatically; a pick or load that's out of date gives up. */
    var pickToken = 0
}

/**
 * The source of truth for playback. The web UI and the mpv script both send intents here; this decides what mpv
 * plays and tells both what's happening, so they can't disagree.
 *
 * Everything here runs on one thread at a time ([scope]), so the session only changes hands where a function suspends;
 * whatever continues after that checks that its session and pick are still the current ones.
 */
class Playback internal constructor(
    parent: CoroutineScope,
    private val provider: (String) -> PluginHost.Provider?,
    private val catalog: Catalog,
    private val links: LinkService,
    private val proxy: StreamProxy,
    private val mpv: MpvManager,
    private val store: Store,
    private val settings: Settings,
    private val port: Int,
    private val skipTimes: SkipTimes,
    private val now: () -> Long = System::currentTimeMillis,
    /** How long a host may leave the viewer waiting without sending anything. */
    private val silenceMs: Long = 15_000,
) {
    constructor(
        scope: CoroutineScope, host: PluginHost, catalog: Catalog, links: LinkService, proxy: StreamProxy, mpv: MpvManager,
        store: Store, settings: Settings, port: Int, skipTimes: SkipTimes,
    ) : this(scope, host::provider, catalog, links, proxy, mpv, store, settings, port, skipTimes)

    private val dispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(parent.coroutineContext + dispatcher)
    private val log = LoggerFactory.getLogger(Playback::class.java)
    private val json = Json { encodeDefaults = true }
    /** Held while a `loadfile` waits for its reply: until its entry id is known, nobody can tell which file an event is about. */
    private val loading = Mutex()
    private var generation = 0
    /** Bumped by whatever the viewer does to play or stop something: a title still being looked up for an earlier one is dropped. */
    private var requests = 0
    @Volatile private var session: Session? = null
    /** The playlist entry mpv started last; `file-loaded` doesn't say which file it means. */
    private var startedEntry: Long? = null
    private var tracks: List<MpvTrack> = emptyList()
    /** Whether nothing moves in mpv: it's paused, or has nothing to show yet or any more. */
    private var coreIdle = false
    private var defaults = TrackDefaults()
    /** The audio language the viewer chose by hand, by title (see [titleKey]). */
    private val audioChosen = mutableMapOf<String, String>()

    /** Debug aid: `-Dcs.debug.failSources=Dulo Pickle,…` makes those sources fail to load, to exercise fallback. */
    private val debugFailSources = System.getProperty("cs.debug.failSources")?.split(',')?.map(String::trim)?.toSet().orEmpty()

    private val _state = MutableStateFlow(PlayerState())
    private val speedHold = SpeedHold()
    /** Set while a remote drags along its progress bar; ends the drag if the remote goes quiet. */
    private var scrub: Job? = null
    private var scrubResumes = false
    private var scrubbedTo = 0.0
    val state: StateFlow<PlayerState> = _state

    init {
        mpv.onConnected = ::connected
    }

    private fun launch(block: suspend () -> Unit) = scope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log.warn("A playback step failed", e)
        }
    }

    private fun isCurrent(s: Session) = s.generation == generation

    /** Whether [token] (see [newPick]) still is the session's latest pick. */
    private fun isCurrent(s: Session, token: Int) = isCurrent(s) && s.pickToken == token

    private fun endSession() {
        saveProgress()
        session?.fileJob?.cancel()
        generation++
        session = null
    }

    // ---- starting playback -------------------------------------------------------------------------------------

    val mpvAvailable get() = mpv.available

    suspend fun play(req: PlayRequest) = withContext(dispatcher) {
        mpv.checkAvailable()
        val request = ++requests
        // The route already checked visibility. When the plugin can't deliver, a downloaded episode still plays from disk.
        var localOnly = false
        // A downloaded episode plays at once; the source is asked about the title afterwards (see [complete]).
        val details = catalog.downloadedDetails(req.provider, req.url, req.data, nsfw = true)
            ?.also { localOnly = !catalog.isLoaded(req.provider) }
            ?: try {
                val (p, r) = catalog.loadRaw(req.provider, req.url, nsfw = true)
                Mapper.details(p.id, r, p.nsfw, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                localOnly = true
                catalog.offlinePlayable(req.provider, req.url, req.data) ?: throw e
            }
        if (request != requests) return@withContext
        if (localOnly) log.info("Playing {} from its download alone: {} isn't there to ask", req.data, req.provider)
        val item = itemOf(details, req.data, localOnly) ?: throw IllegalArgumentException("Episode not found")
        start(item, req.linkId, req.subtitleIds, req.startAt)
    }

    /** [data] of a title, among the episodes of its dub; null when the title has episodes and none is [data]. */
    private fun itemOf(details: Details, data: String, localOnly: Boolean): Item? {
        if (details.movieData == data || details.episodes.isEmpty()) return Item(details, emptyList(), -1, data, localOnly)
        val target = details.episodes.firstOrNull { it.data == data } ?: return null
        val list = details.episodes.filter { it.dub == target.dub }
        return Item(details, list, list.indexOf(target), data, localOnly)
    }

    /**
     * Asks the source about a title that started from its download alone, for the rest of its episodes and what skip
     * times need. Playback doesn't wait, and goes on as it is when the source can't be asked.
     */
    private fun complete(s: Session) {
        if (!s.item.details.partial) return
        launch {
            val found = try {
                val (p, r) = catalog.loadRaw(s.item.provider, s.item.url, nsfw = true)
                Mapper.details(p.id, r, p.nsfw, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log.debug("Couldn't complete {}: {}", s.item.details.name, e.toString())
                return@launch
            }
            if (!isCurrent(s)) return@launch
            // It stays the title the download names, or history and progress would be kept twice.
            val d = found.copy(provider = s.item.provider, url = s.item.url)
            val item = itemOf(d, s.item.data, localOnly = false) ?: return@launch
            if (s.item.index >= 0 && item.index < 0) return@launch
            s.item = item
            s.nextSet = null
            store.touchHistory(d.provider, d.url, d.name, d.poster, d.type, d.nsfw, d.background)
            _state.update {
                it.copy(
                    title = d.name, episodeLabel = item.label, poster = d.poster, hasNext = item.hasNext, hasPrev = item.hasPrev,
                    next = if (item.hasNext) NextEpisode(item.at(item.index + 1).label, "waiting") else null,
                )
            }
            // Looked for without the title's ids, which found nothing.
            val duration = _state.value.duration
            if (s.skipsRequested && s.skips.isEmpty() && duration > 0) loadSkips(s, duration)
        }
    }

    private suspend fun start(
        item: Item, linkId: String? = null, subtitleIds: List<String> = emptyList(), startAt: Double? = null, subtitle: SubtitleChoice? = null,
    ) {
        val provider = if (item.localOnly) null else provider(item.provider) ?: throw IllegalStateException("Provider ${item.provider} isn't loaded")
        val local = if (item.localOnly) links.resolveLocal(item.provider, item.data) ?: throw IllegalStateException("The downloaded file is gone") else null
        endSession()
        val set = local ?: links.resolve(provider!!, item.data)
        val s = Session(item, set, generation, startAt ?: store.resumePosition(item.provider, item.data))
        s.chosenSubs = subtitleIds.mapNotNull(links::subtitle)
        s.subtitle = subtitle ?: s.chosenSubs.firstOrNull()?.let(SubtitleChoice::Added)
        session = s
        val d = item.details
        store.touchHistory(d.provider, d.url, d.name, d.poster, d.type, d.nsfw, d.background)
        _state.update {
            it.copy(
                status = "resolving", message = "Resolving links…", position = 0.0, duration = 0.0, paused = false, skip = null,
                title = d.name, episodeLabel = item.label, provider = d.provider, url = d.url, data = item.data,
                poster = d.poster, link = null, audioTracks = emptyList(), subTracks = emptyList(),
                hasNext = item.hasNext, hasPrev = item.hasPrev, failedLinks = emptyList(),
                next = if (item.hasNext) NextEpisode(item.at(item.index + 1).label, if (item.localOnly) "ready" else "waiting") else null,
            )
        }
        complete(s)
        val ipc = try {
            mpv.ensureRunning()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            s.mpvFailed = true
            fail(s, e.message ?: "mpv failed to start")
            return
        }
        _state.update { it.copy(mpvRunning = true) }
        if (!isCurrent(s)) return
        s.ipc = ipc
        // Stop whatever was playing so its position updates can't leak into this item; mpv shows the overlay meanwhile.
        try {
            ipc.command("stop")
        } catch (e: MpvError) {
            log.debug("mpv didn't stop: {}", e.message)
        }
        if (!isCurrent(s) || ipc.closed) return
        // mpv stays paused from file to file; that's right for another link of this item, not for a new one.
        ipc.post("set_property", "pause", false)
        script("loading", mapOf("title" to d.name, "label" to item.label, "provider" to d.provider))

        // A source picked in the meantime comes first; with mpv there in time it's on its way already.
        val chosen = s.early ?: linkId?.takeIf { s.pickToken == 0 }?.let(links::link)
        when {
            chosen != null -> playLink(s, chosen, newPick(s), byHand = true)
            s.pickToken > 0 -> {}
            settings.bool(Settings.AUTOPLAY_BEST) -> startAutoPick(s, fallback = false)
            else -> {
                // A downloaded copy plays also when auto-play is off.
                val saved = s.set.links.firstOrNull { it.playable && it.link.source == SourceProfile.DOWNLOADED_SOURCE }
                if (saved != null) playLink(s, saved, newPick(s))
                else {
                    _state.update { it.copy(message = "Pick a source") }
                    script("pick-source", null)
                }
            }
        }
    }

    /** Takes over from any pick or load under way. The file still playing no longer counts: its end mustn't start another pick. */
    private fun newPick(s: Session): Int {
        s.entryId = null
        s.early = null
        return ++s.pickToken
    }

    /** Picks a link by itself; [again] is the link to look for in a list that was resolved again. */
    private fun startAutoPick(s: Session, fallback: Boolean, again: ResolvedLink? = null) {
        val token = newPick(s)
        launch { autoPick(s, token, fallback, again) }
    }

    /**
     * Waits for a link with auto-play priority (links keep resolving meanwhile), or for all of them, then plays the
     * best untried one. In fallback mode it takes the next one as soon as any is available. Picking a source by hand
     * (or another auto-pick starting) ends the wait. The same link as [again] is waited for before any other counts.
     */
    private suspend fun autoPick(s: Session, token: Int, fallback: Boolean, again: ResolvedLink?) {
        val started = System.nanoTime()
        while (isCurrent(s, token)) {
            val set = s.set
            // Read before the links, or one that arrives in between could be missed.
            val v = set.version.value
            val done = set.done
            val same = again?.link?.let { old -> set.links.firstOrNull { it.playable && it.link.source == old.source && it.link.name == old.name && it.link.quality == old.quality } }
            if (same != null) {
                playLink(s, same, token)
                return
            }
            if (again != null && !done && System.nanoTime() - started < LinkExpiry.SAME_SOURCE_WAIT_MS * 1_000_000) {
                withTimeoutOrNull(250) { set.version.first { it != v } }
                continue
            }
            val profile = settings.activeSourceProfile()
            val candidates = ranked(s, profile).filter { it.id !in s.tried }
            val ready = AutoPlay.ready(fallback, done, candidates.firstOrNull()?.let { profile.priority(it.link.source, it.link.quality, it.link.name) } ?: 0, profile)
            if (ready && candidates.isNotEmpty()) {
                playLink(s, candidates.first(), token)
                return
            }
            if (done && candidates.isEmpty()) {
                fail(s, if (s.tried.isEmpty()) (set.error?.let { "No links: $it" } ?: "No playable links match this source profile. Pick another profile or source.") else "All links failed")
                return
            }
            withTimeoutOrNull(250) { set.version.first { it != v } }
        }
    }

    private fun ranked(s: Session, profile: SourceProfile = settings.activeSourceProfile()): List<ResolvedLink> =
        links.ranked(s.set, profile).filter {
            profile.visible(it.id, profile.priority(it.link.source, it.link.quality, it.link.name), s.failed, s.link?.id)
        }

    private fun othersLeft(s: Session) = ranked(s).any { it.id !in s.tried }

    /** Where another file of the item goes on. */
    private fun resumeAt(s: Session) = _state.value.position.takeIf { it > 5 } ?: s.startAt

    /**
     * Loads [link] for the pick [token]. Preparing it takes a while, so nothing is stored or sent before that's done and the pick
     * still stands. One picked [byHand] plays, also when the video was paused.
     */
    private suspend fun playLink(s: Session, link: ResolvedLink, token: Int, startAt: Double? = s.startAt, byHand: Boolean = false) {
        if (!isCurrent(s, token)) return
        val ipc = s.ipc ?: run { s.early = link; return }
        val l = link.link
        val lh = LinkHeaders.of(l)
        val headers = lh.extra
        val ua = lh.userAgent
        val referer = lh.referer
        // The host didn't answer when the server read its playlist.
        var silent = false
        // mpv splits header lists on commas, and ffmpeg cuts URLs at 4096 bytes; anything it can't express goes
        // through the proxy.
        val needsProxy = link.proxied || headers.values.any { ',' in it } || l.url.length > 4000 || settings.bool(Settings.PROXY_ALL) ||
            (l.type == ExtractorLinkType.M3U8 && proxy.hasTextSubtitles(l.url, lh.all).also { silent = it == null } == true)
        var sampleAesKey: String? = null
        val url = if (l.source in debugFailSources) {
            "http://127.0.0.1:9/debug-failed-source"
        } else if (needsProxy) {
            val path = proxy.register(l.url, lh.all, link.interceptor)
            if (l.type == ExtractorLinkType.M3U8) {
                sampleAesKey = runCatching { proxy.sampleAesKey(path) }.onFailure { log.info("Couldn't read {}'s playlists ahead: {}", l.source, it.toString()) }.getOrNull()
            }
            // FFmpeg's DASH demuxer reads one period; mpv joins a multi-period manifest's periods itself.
            val periods = if (link.clearKey != null) {
                runCatching { proxy.periodPaths(path) }.onFailure { log.info("Couldn't read {}'s manifest ahead: {}", l.source, it.toString()) }.getOrNull()
            } else null
            if (periods != null) {
                "edl://" + periods.joinToString(";") { "http://127.0.0.1:$port$it".let { u -> "%${u.toByteArray().size}%$u" } }
            } else "http://127.0.0.1:$port$path"
        } else l.url
        // A live stream has no position to return to; it starts at the live edge.
        val start = startAt?.takeIf { it > 0 && s.item.details.kind != "live" }
        val title = listOfNotNull(s.item.details.name, s.item.label).joinToString(" · ")
        val opts = buildMap {
            put("force-media-title", title)
            if (needsProxy) {
                put("http-header-fields", "${desktop.auth.Auth.INTERNAL_HEADER}: ${desktop.auth.Auth.INTERNAL_TOKEN}")
            } else {
                put("user-agent", ua)
                referer?.let { put("referrer", it) }
                if (headers.isNotEmpty()) put("http-header-fields", headers.entries.joinToString(",") { "${it.key}: ${it.value}" })
            }
            start?.let { put("start", "%.1f".format(java.util.Locale.ROOT, it)) }
            // Per file, or mpv takes the tracks selected in this file over to the next one.
            put("aid", defaults.aid)
            put("sid", if (s.subtitle is SubtitleChoice.Off) TrackSelection.OFF else defaults.sid)
            // These are media addresses already. mpv would hand each one that fails to yt-dlp, and only then report it.
            put("ytdl", "no")
            link.clearKey?.let { put("demuxer-lavf-o", "cenc_decryption_key=$it") }
            sampleAesKey?.let { put("demuxer-lavf-o", "seg_format_options=decryption_key=$it") }
        }
        loading.withLock {
            if (!isCurrent(s, token)) return
            s.fileJob?.cancel()
            s.tried.add(link.id)
            s.link = link
            s.pickedByHand = byHand
            s.playStartedAt = null
            s.recordedSuccess = false
            s.finished = false
            s.fileLoaded = false
            s.fileSet = s.set
            s.subs.clear()
            s.subtitleSelectionMade = s.subtitle is SubtitleChoice.Off
            s.audioSelection = null
            s.subSelection = null
            s.skips = emptyList()
            s.skipped.clear()
            s.skipsRequested = false
            log.info("Playing {} [{}] {} via {}", l.source, Mapper.qualityLabel(l.quality), if (needsProxy) "proxy" else "direct", brief(l.url))
            _state.update { it.copy(status = "resolving", message = "Loading ${l.source} ${Mapper.qualityLabel(l.quality)}…", link = links.dto(link), position = start ?: 0.0, duration = 0.0, skip = null) }
            val skip = silent && othersLeft(s)
            // Or the last file would play on until the next link is there.
            if (skip) ipc.post("stop")
            if (byHand) ipc.post("set_property", "pause", false)
            if (skip) return onLinkFailed(s, "no answer")
            try {
                val reply = ipc.command("loadfile", url, "replace", -1, opts)
                if (isCurrent(s, token)) {
                    s.entryId = (reply as? JsonObject)?.get("playlist_entry_id")?.jsonPrimitive?.longOrNull
                    s.fileJob = launch { awaitStart(s, token) }
                }
            } catch (e: MpvError) {
                if (isCurrent(s, token) && !ipc.closed) onLinkFailed(s, e.message ?: "mpv error")
            }
        }
    }

    /** Moves on from a link that stopped working. Doesn't suspend, so nothing can come between the failure and the next pick. */
    private fun onLinkFailed(s: Session, reason: String) {
        val failed = s.link ?: return
        s.fileJob?.cancel()
        s.startAt = resumeAt(s)
        val age = linkAge(s)
        if (!s.item.localOnly && LinkExpiry.renew(age, wanted = s.recordedSuccess || s.pickedByHand, othersLeft(s)) && renewLinks(s, failed, reason)) return
        // An address that has expired says nothing about its source.
        if (age <= LinkExpiry.TTL_MS) store.recordLink(s.item.provider, failed.link.source, success = false)
        s.failed.add(failed.id)
        _state.update { it.copy(failedLinks = s.failed.toList()) }
        val next = ranked(s).firstOrNull { it.id !in s.tried }
        log.info("Link {} failed ({}); next: {}", failed.link.source, reason, next?.link?.source)
        val msg = if (next != null) "Link failed, trying ${next.link.source} ${Mapper.qualityLabel(next.link.quality)}…" else "Link failed, waiting for more links…"
        osd(msg)
        _state.update { it.copy(status = "resolving", message = msg) }
        startAutoPick(s, fallback = true)
    }

    /** How long ago the link's own list was made; a newer one may have become the session's since. */
    private fun linkAge(s: Session) = now() - (s.fileSet ?: s.set).created

    /** Resolves the item's links again, because they have probably expired, and goes on with the same source; false when it can't. */
    private fun renewLinks(s: Session, link: ResolvedLink, reason: String): Boolean {
        val provider = provider(s.item.provider) ?: return false
        log.info("Link {} failed ({}) after its list got old; resolving again", link.link.source, reason)
        // The sources sheet may have done so already.
        val again = links.existing(s.item.provider, s.item.data) === s.fileSet
        useLinks(s, links.resolve(provider, s.item.data, fresh = again))
        val msg = "Links expired, loading them again…"
        osd(msg)
        _state.update { it.copy(status = "resolving", message = msg) }
        startAutoPick(s, fallback = true, again = link)
        return true
    }

    /** Makes [set] the session's list; what was tried or failed in the old one no longer matters. */
    private fun useLinks(s: Session, set: LinkSet) {
        s.set = set
        s.tried.clear()
        s.failed.clear()
        _state.update { it.copy(failedLinks = emptyList()) }
    }

    /**
     * Whether what a client picked is in the item's list. The sources sheet may have resolved a newer list for the same
     * episode, which then becomes the session's.
     */
    private fun inItem(s: Session, picked: (LinkSet) -> Boolean): Boolean {
        if (picked(s.set)) return true
        val newer = links.existing(s.item.provider, s.item.data)?.takeIf(picked) ?: return false
        useLinks(s, newer)
        return true
    }

    private fun fail(s: Session, message: String) {
        if (!isCurrent(s)) return
        _state.update { it.copy(status = "error", message = message) }
        script("loading-done", null)
        osd(message)
    }

    // ---- silent hosts ------------------------------------------------------------------------------------------

    /**
     * mpv waits for a host that doesn't answer for as long as the connection stays open, so this gives up on a link that doesn't
     * start. One the viewer picked, or with nothing else to play, may take longer.
     */
    private suspend fun awaitStart(s: Session, token: Int) {
        val step = silenceMs / 15
        var waited = 0L
        while (waited < if (s.pickedByHand || !othersLeft(s)) silenceMs * 3 else silenceMs) {
            delay(step)
            waited += step
        }
        if (isCurrent(s, token)) giveUp(s, "it didn't start")
    }

    /**
     * Watches for a host that goes silent midway, which mpv waits for just the same. When the viewer has waited long enough, the link
     * is opened again where it stood (the connection may be all that was lost), or given up if it hadn't played for long.
     */
    private suspend fun watchData(s: Session, ipc: MpvIpc, token: Int) {
        val step = silenceMs / 15
        var seen: JsonObject? = null
        var waited = 0L
        // To find a place in a file without an index, mpv reads everything before it, and doesn't tell how far it has got.
        while (waited < if (seen?.containsKey("debug-seeking") == true) silenceMs * 3 else silenceMs) {
            delay(step)
            val cache = if (coreIdle && !_state.value.paused) readSoFar(ipc) else null
            // The viewer has picked another link, which is being prepared.
            if (!isCurrent(s, token)) return
            waited = if (cache != null && cache == seen) waited + step else 0
            seen = cache
        }
        val link = s.link ?: return
        if (!s.recordedSuccess || linkAge(s) > LinkExpiry.TTL_MS) return giveUp(s, "no more data")
        log.info("Link {} went silent; opening it again", link.link.source)
        osd("No more data, opening the link again…")
        val token = newPick(s)
        // Not in here: loading a file ends this.
        launch { playLink(s, link, token, resumeAt(s)) }
    }

    /** What mpv has read of the loaded file, while it wants more of it. Its `cache-speed` can't tell: that keeps its last value. */
    private suspend fun readSoFar(ipc: MpvIpc): JsonObject? = try {
        (ipc.command("get_property", "demuxer-cache-state") as? JsonObject)?.takeIf { (it["idle"] as? JsonPrimitive)?.booleanOrNull != true }
    } catch (e: MpvError) {
        null
    }

    /** Moves on from a link mpv is still waiting for. */
    private fun giveUp(s: Session, reason: String) {
        s.ipc?.post("stop")
        onLinkFailed(s, reason)
    }

    // ---- tracks and subtitles ----------------------------------------------------------------------------------

    private fun titleKey(item: Item) = item.provider + "\n" + item.url

    private fun rememberAudio(s: Session, track: MpvTrack) {
        track.language?.let { audioChosen[titleKey(s.item)] = it }
    }

    private fun subtitleChoice(s: Session, track: MpvTrack?): SubtitleChoice {
        if (track == null) return SubtitleChoice.Off
        val added = track.subtitleId?.let { id -> s.set.subtitles.firstOrNull { it.id == id } ?: links.subtitle(id) }
        return if (added != null) SubtitleChoice.Added(added) else SubtitleChoice.InFile(track)
    }

    private fun chooseSubtitle(s: Session, choice: SubtitleChoice, settled: Boolean) {
        s.subtitle = choice
        s.subtitleSelectionMade = settled
    }

    private suspend fun setTrack(ipc: MpvIpc, prop: String, id: String, selection: TrackSelection?) {
        selection?.ask(id)
        try {
            ipc.command("set_property", prop, id)
        } catch (e: MpvError) {
            selection?.refused(id)
            throw e
        }
    }

    /** Switches the file that just loaded to the audio and subtitle it should start with, where mpv chose others. */
    private suspend fun pickTracks(s: Session, ipc: MpvIpc) {
        try {
            val list = MpvTrack.list(ipc.command("get_property", "track-list"))
            val audio = TrackSelection("audio", list).also { s.audioSelection = it }
            val subs = TrackSelection("sub", list).also { s.subSelection = it }
            preferredAudio(s, list.filter { it.type == "audio" })?.let { setTrack(ipc, "aid", it.id.toString(), audio) }
            val sub = (s.subtitle as? SubtitleChoice.InFile)?.among(list.filter { it.type == "sub" && it.subtitleId == null })
            if (sub != null && !s.subtitleSelectionMade) {
                s.subtitleSelectionMade = true
                if (!sub.current) setTrack(ipc, "sid", sub.id.toString(), subs)
            }
        } catch (e: MpvError) {
            log.info("Couldn't pick tracks: {}", e.message)
        }
    }

    /** The audio track to switch to by the rule the other players use (see [AudioPreference]); null when mpv's choice is fine. */
    private fun preferredAudio(s: Session, audio: List<MpvTrack>): MpvTrack? {
        val d = s.item.details
        val chosen = audioChosen[titleKey(s.item)]
        if (defaults.audioConfigured && audio.none { chosen != null && it.language == chosen }) return null
        val infos = audio.map { it.audioInfo }
        val best = AudioPreference.pick(infos, AudioPreference.originalLanguage(d.type, d.tags), d.type, s.item.episode?.dub == "Dubbed", chosen)
            ?.let(infos::get) ?: return null
        // HLS can list the same audio once per bitrate, and mpv starts with the one that suits the video.
        if (audio.any { it.current && it.audioInfo == best }) return null
        return audio.filter { it.audioInfo == best }.maxByOrNull { it.hlsBitrate }
    }

    /** Adds the item's subtitles to the loaded file, and those that are found later. */
    private suspend fun keepSubtitles(s: Session, ipc: MpvIpc) {
        while (true) {
            val set = s.set
            val v = set.version.value
            val subs = listOfNotNull(wantedSubtitle(s)) + chosenSubtitles(s) + autoSubtitles(s)
            for (sub in subs.distinctBy { it.id }) addSubtitle(s, ipc, sub)
            withTimeoutOrNull(1000) { set.version.first { it != v } }
        }
    }

    /** The subtitle in the session's list that stands for [sub]: ids change when links are resolved again, labels don't. */
    private fun currentOf(s: Session, sub: ResolvedSubtitle): ResolvedSubtitle? =
        s.set.subtitles.firstOrNull { it.id == sub.id }
            ?: s.set.subtitles.firstOrNull { it.sub.lang == sub.sub.lang }
            ?: sub.takeIf { s.set.done && links.subtitle(it.id) != null }

    private fun chosenSubtitles(s: Session) = s.chosenSubs.mapNotNull { currentOf(s, it) }

    /** Up to three subtitles in the preferred languages, besides the chosen ones. */
    private fun autoSubtitles(s: Session): List<ResolvedSubtitle> {
        val link = s.link?.link ?: return emptyList()
        // A newer list has the same subtitles again under other ids.
        if (s.set !== s.fileSet) return emptyList()
        val chosen = chosenSubtitles(s)
        val preferred = s.set.subtitles.filter { SubtitlePreference.preferredLanguage(it.sub.lang, it.sub.langTag) && it !in chosen && s.subs[it.id] != SubtitleLoad.FAILED }
        return SubtitlePreference.order(preferred, link.source, link.name, s.set.done) { it.sub.lang }.take(3)
    }

    /** The subtitle the loaded file should switch to: the viewer's, else the first preferred one, except for dubs. Null once that's settled. */
    private fun wantedSubtitle(s: Session): ResolvedSubtitle? {
        if (s.subtitleSelectionMade) return null
        return when (val choice = s.subtitle) {
            SubtitleChoice.Off -> null
            is SubtitleChoice.Added -> currentOf(s, choice.sub)
            is SubtitleChoice.InFile -> s.set.subtitles.firstOrNull { choice.track.language != null && Languages.normalize(it.sub.langTag, it.sub.lang) == choice.track.language }
                ?: autoSubtitles(s).firstOrNull()?.takeIf { s.set.done }
            null -> autoSubtitles(s).firstOrNull()?.takeIf { s.item.episode?.dub != "Dubbed" && defaults.sid != TrackSelection.OFF }
        }
    }

    /**
     * Loads [sub] into mpv and shows it if it's the one wanted. Loading may take a while and the viewer may choose
     * something else meanwhile, so it's only switched to afterwards.
     */
    private suspend fun addSubtitle(s: Session, ipc: MpvIpc, sub: ResolvedSubtitle, retry: Boolean = false) {
        // Share the client's cached fetch and provider interceptor: GoPlay subtitle URLs work only once.
        val url = "http://127.0.0.1:$port/api/subtitle?id=${sub.id}&internal=${desktop.auth.Auth.INTERNAL_TOKEN}"
        val token = s.pickToken
        val entry = s.entryId
        if (s.subs[sub.id] == null || (retry && s.subs[sub.id] == SubtitleLoad.FAILED)) {
            s.subs[sub.id] = SubtitleLoad.LOADING
            val loaded = try {
                ipc.commandAsync("sub-add", url, "auto", sub.sub.lang, sub.sub.langTag ?: "")
                SubtitleLoad.LOADED
            } catch (e: MpvError) {
                log.debug("sub-add {} failed: {}", sub.sub.url, e.message)
                SubtitleLoad.FAILED
            }
            if (!isCurrent(s, token) || s.entryId != entry) return
            s.subs[sub.id] = loaded
        }
        if (s.subs[sub.id] != SubtitleLoad.LOADED || wantedSubtitle(s)?.id != sub.id) return
        s.subtitleSelectionMade = true
        s.subSelection?.ask(sub.id)
        try {
            // mpv has this file already, so "cached" only selects it.
            ipc.command("sub-add", url, "cached", sub.sub.lang, sub.sub.langTag ?: "")
        } catch (e: MpvError) {
            s.subSelection?.refused(sub.id)
            log.debug("Couldn't show {}: {}", sub.sub.url, e.message)
        }
    }

    // ---- mpv events --------------------------------------------------------------------------------------------

    /** Nothing plays on [ipc] before this is done. Its events wait in a queue, so observing can't get ahead of the reader. */
    private suspend fun connected(ipc: MpvIpc) {
        scope.launch {
            for (e in ipc.events) {
                try {
                    loading.withLock { handle(ipc, e) }
                } catch (e2: CancellationException) {
                    throw e2
                } catch (t: Throwable) {
                    log.warn("mpv event {} failed", e, t)
                }
            }
        }
        coreIdle = false
        listOf("time-pos", "duration", "pause", "volume", "track-list", "idle-active", "core-idle", "speed").forEachIndexed { i, p -> ipc.post("observe_property", i + 1, p) }
        defaults = TrackDefaults()
        try {
            defaults = TrackDefaults(trackOption(ipc, "aid"), trackOption(ipc, "sid"), alang = (ipc.command("get_property", "alang") as? JsonArray)?.isNotEmpty() == true)
        } catch (e: MpvError) {
            log.warn("Couldn't read mpv's track options: {}", e.message)
        }
    }

    /** `aid` or `sid` as configured: "auto", a track number, or "no", which mpv reports as false. */
    private suspend fun trackOption(ipc: MpvIpc, name: String): String =
        (ipc.command("get_property", name) as? JsonPrimitive)?.content?.let { if (it == "false") TrackSelection.OFF else it } ?: "auto"

    /** Doesn't suspend: an event is dealt with at once, and anything that takes longer is launched, so no event waits for it. */
    private fun handle(ipc: MpvIpc, e: JsonObject) {
        val s = session
        when (e["event"]?.jsonPrimitive?.content) {
            "property-change" -> onProperty(s, e["name"]!!.jsonPrimitive.content, e["data"])
            "start-file" -> startedEntry = e["playlist_entry_id"]?.jsonPrimitive?.longOrNull
            "file-loaded" -> if (s != null && s.entryId != null && s.entryId == startedEntry) onFileLoaded(s, ipc)
            "end-file" -> {
                val entry = e["playlist_entry_id"]?.jsonPrimitive?.longOrNull
                if (s == null || entry == null || entry != s.entryId) return
                val reason = e["reason"]?.jsonPrimitive?.content
                // The link was a playlist; mpv goes on with what's in it.
                if (reason == "redirect") {
                    s.entryId = e["playlist_insert_id"]?.jsonPrimitive?.longOrNull
                    return
                }
                s.fileJob?.cancel()
                when (reason) {
                    "error" -> onLinkFailed(s, e["file_error"]?.jsonPrimitive?.contentOrNull ?: "playback error")
                    // mpv reports a stream the host cut short as an ordinary end, too.
                    "eof" -> _state.value.let { if (Watched.endedEarly(it.position, it.duration)) onLinkFailed(s, "stream ended early") else onFinished(s) }
                }
            }
            "client-message" -> {
                val args = e["args"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty()
                if (args.firstOrNull() != "cs-event") return
                val event = args.getOrNull(1)?.let { Json.parseToJsonElement(it).jsonObject } ?: return
                launch { onScriptEvent(event) }
            }
            "ipc-closed" -> {
                // The next item is starting mpv again already.
                if (s != null && s.ipc !== ipc) return
                endSession()
                speedHold.clear()
                _state.value = PlayerState()
            }
        }
    }

    private fun onFileLoaded(s: Session, ipc: MpvIpc) {
        val link = s.link?.link ?: return
        s.fileLoaded = true
        _state.update { it.copy(status = if (it.paused) "paused" else "playing", message = null) }
        script("item", mapOf("title" to s.item.details.name, "label" to s.item.label, "provider" to s.item.provider,
            "source" to "${link.source} ${Mapper.qualityLabel(link.quality)}"))
        s.fileJob?.cancel()
        val token = s.pickToken
        s.fileJob = launch {
            coroutineScope {
                this.launch { watchData(s, ipc, token) }
                pickTracks(s, ipc)
                keepSubtitles(s, ipc)
            }
        }
    }

    private fun onProperty(s: Session?, name: String, data: kotlinx.serialization.json.JsonElement?) {
        when (name) {
            "time-pos" -> {
                if (s?.fileLoaded != true) return
                val pos = (data as? JsonPrimitive)?.doubleOrNull ?: return
                _state.update { it.copy(position = pos) }
                onTick(s, pos)
            }
            "duration" -> if (s?.fileLoaded == true) (data as? JsonPrimitive)?.doubleOrNull?.let { d ->
                _state.update { it.copy(duration = d) }
                if (d > 0 && !s.skipsRequested) {
                    s.skipsRequested = true
                    launch { loadSkips(s, d) }
                }
            }
            "pause" -> (data as? JsonPrimitive)?.booleanOrNull?.let { p ->
                // A drag holds the video still, which isn't the viewer pausing.
                if (scrub != null && p) return@let
                _state.update { it.copy(paused = p, status = if (it.status == "playing" || it.status == "paused") (if (p) "paused" else "playing") else it.status) }
            }
            "volume" -> (data as? JsonPrimitive)?.doubleOrNull?.let { v -> _state.update { it.copy(volume = v) } }
            "speed" -> (data as? JsonPrimitive)?.doubleOrNull?.let { v ->
                speedHold.changedElsewhere(v)
                _state.update { it.copy(speed = v, speedLocked = speedHold.locked) }
            }
            "core-idle" -> coreIdle = (data as? JsonPrimitive)?.booleanOrNull == true
            "track-list" -> {
                tracks = MpvTrack.list(data)
                _state.update { st -> st.copy(audioTracks = tracks.filter { it.type == "audio" }.map { it.dto() }, subTracks = tracks.filter { it.type == "sub" }.map { it.dto() }) }
                // Switched inside mpv (a key, uosc): the viewer's choice, just like one made in the web UI.
                if (s?.audioSelection?.switchedByViewer(tracks) == true) tracks.firstOrNull { it.type == "audio" && it.current }?.let { rememberAudio(s, it) }
                if (s?.subSelection?.switchedByViewer(tracks) == true) chooseSubtitle(s, subtitleChoice(s, tracks.firstOrNull { it.type == "sub" && it.current }), settled = true)
            }
            "idle-active" -> if ((data as? JsonPrimitive)?.booleanOrNull == true && _state.value.status in setOf("playing", "paused")) {
                _state.update { it.copy(status = "idle", message = null) }
            }
        }
    }

    private fun onTick(s: Session, pos: Double) {
        val duration = _state.value.duration
        if (s.playStartedAt == null) s.playStartedAt = pos
        // A link counts as working once it has played 15 s.
        if (!s.recordedSuccess && pos - (s.playStartedAt ?: pos) > 15) {
            s.recordedSuccess = true
            s.link?.let { store.recordLink(s.item.provider, it.link.source, success = true) }
        }
        val now = System.currentTimeMillis()
        if (now - s.lastSaved > 5000) {
            s.lastSaved = now
            saveProgress()
        }
        updateSkip(s, pos)
        // Resolve the next episode's links in the background near the end, and again if they go stale (a long pause)
        // so the next episode always starts from fresh links.
        if (duration > 0 && pos > duration * 0.85 && s.item.hasNext && s.nextSet?.stale != false) prefetchNext(s)
    }

    /** Fetches skip ranges (AniSkip for anime, IntroDB for TV) once the episode's length is known, and hands them to the script. */
    private suspend fun loadSkips(s: Session, duration: Double) {
        val d = s.item.details
        val episode = s.item.episode?.episode
        if (episode == null || !SkipRule.eligible(d.kind, d.malId, d.aniListId, d.imdbId)) return
        if (settings.string(Settings.SKIP_SEGMENTS) == "off") return
        val entry = s.entryId
        val ranges = skipTimes.forEpisode(d.malId, d.aniListId, episode, duration, d.imdbId, s.item.episode?.season)
        if (ranges.isEmpty() || s.generation != generation || s.entryId != entry) return
        log.info("Skip times for {} {}: {}", d.name, s.item.label, ranges.joinToString { "${it.type} ${it.start.toInt()}–${it.end.toInt()}" })
        s.skips = ranges
        script("skips", mapOf("ranges" to ranges.map { mapOf("type" to it.type, "label" to it.label, "start" to it.start, "end" to it.end) },
            "auto" to (settings.string(Settings.SKIP_SEGMENTS) == "auto")))
    }

    /** Publishes the range the position is in, and in auto mode seeks past it (once per range per file). */
    private fun updateSkip(s: Session, pos: Double) {
        if (s.skips.isEmpty()) return
        val mode = settings.string(Settings.SKIP_SEGMENTS)
        // A range already skipped stays hidden, so the prompt doesn't flash back while the seek lands.
        val current = SkipRule.current(s.skips, pos)?.takeIf { mode != "off" && it !in s.skipped }
        if (_state.value.skip != current) _state.update { it.copy(skip = current) }
        // Not under a drag, which only passes through.
        if (mode == "auto" && scrub == null) SkipRule.autoSkip(s.skips, pos, s.skipped)?.let { skipTo(s, it, auto = true) }
    }

    private fun skipTo(s: Session, range: SkipRange, auto: Boolean) {
        s.skipped.add(range)
        mpv.ipc?.post("seek", range.end, "absolute")
        _state.update { it.copy(skip = null) }
        if (auto) osd("Skipped ${range.label.lowercase()}")
    }

    private fun prefetchNext(s: Session) {
        if (s.item.localOnly) return
        val provider = provider(s.item.provider) ?: return
        val next = s.item.at(s.item.index + 1)
        val set = links.resolve(provider, next.data)
        s.nextSet = set
        scope.launch {
            while (s.generation == generation && s.nextSet === set) {
                val v = set.version.value
                val playable = set.links.count { it.playable }
                val status = when {
                    !set.done -> "resolving"
                    playable > 0 -> "ready"
                    else -> "failed"
                }
                _state.update { it.copy(next = NextEpisode(next.label, status, playable)) }
                if (set.done) return@launch
                withTimeoutOrNull(1000) { set.version.first { it != v } }
            }
        }
    }

    private fun saveProgress() {
        val s = session ?: return
        val st = _state.value
        if (s.link == null || !s.fileLoaded || st.duration <= 0 || st.position <= 0) return
        store.saveProgress(s.item.provider, s.item.url, s.item.data, s.item.label, st.position, st.duration, st.position >= st.duration * 0.9, s.item.episode?.poster)
    }

    private fun onFinished(s: Session) {
        if (s.finished) return
        s.finished = true
        val st = _state.value
        store.saveProgress(s.item.provider, s.item.url, s.item.data, s.item.label, st.duration, st.duration, true, s.item.episode?.poster)
        if (settings.bool(Settings.AUTOPLAY_NEXT) && s.item.hasNext) {
            launch { if (isCurrent(s)) start(s.item.at(s.item.index + 1)) }
        } else {
            _state.update { it.copy(status = "idle", message = "Finished") }
        }
    }

    // ---- intents from the UI and the script --------------------------------------------------------------------

    /** The viewer goes to another episode. */
    private suspend fun moveTo(s: Session, index: Int) {
        requests++
        start(s.item.at(index))
    }

    suspend fun command(cmd: String, body: PlayerCommand): Unit = withContext(dispatcher) {
        val ipc = mpv.ipc
        val s = session
        // What pauses or changes what plays ends a drag first.
        if (cmd !in PlayerCommand.BESIDE_SCRUB) endScrub(ipc)
        when (cmd) {
            "toggle" -> ipc?.command("cycle", "pause")
            "pause" -> ipc?.command("set_property", "pause", true)
            "resume" -> ipc?.command("set_property", "pause", false)
            "seek" -> if (body.type == PlayerCommand.SCRUB) {
                if (ipc != null) scrubTo(ipc, body.seconds ?: 0.0)
            } else {
                ipc?.command("seek", body.seconds ?: 0.0, if (body.relative) "relative" else "absolute")
                endScrub(ipc)
            }
            "volume" -> ipc?.command("set_property", "volume", body.value ?: 100.0)
            "speed" -> if (ipc != null) {
                val rate = speedHold.command(body.type, body.value, _state.value.speed)
                // Said at once, not when mpv reports it: a command right behind this one goes by it.
                _state.update { it.copy(speed = rate ?: it.speed, speedLocked = speedHold.locked) }
                if (rate != null) ipc.command("set_property", "speed", rate)
            }
            "stop" -> {
                requests++
                endSession()
                // mpv keeps its speed for the next file.
                val back = speedHold.end()
                _state.update { PlayerState(mpvRunning = mpv.running, volume = it.volume, speed = back ?: it.speed) }
                if (back != null) ipc?.command("set_property", "speed", back)
                script("loading-done", null)
                ipc?.command("stop")
            }
            "next" -> if (s != null && s.item.hasNext) { markIfNearEnd(s); moveTo(s, s.item.index + 1) }
            "prev" -> if (s != null && s.item.hasPrev) moveTo(s, s.item.index - 1)
            "watched-next" -> if (s != null) {
                store.setWatched(s.item.provider, s.item.url, s.item.data, true)
                if (s.item.hasNext) moveTo(s, s.item.index + 1)
            }
            "episode" -> if (s != null) body.value?.toInt()?.takeIf { it in s.item.episodes.indices }?.let { moveTo(s, it) }
            "skip" -> if (s != null) SkipRule.current(s.skips, _state.value.position)?.let { skipTo(s, it, auto = false) }
            "track" -> {
                val prop = when (body.type) { "audio" -> "aid"; "sub" -> "sid"; else -> throw IllegalArgumentException("type must be audio or sub") }
                val id = body.id ?: TrackSelection.OFF
                val track = tracks.firstOrNull { it.type == body.type && it.id.toString() == id }
                if (s != null && body.type == "audio") track?.let { rememberAudio(s, it) }
                if (s != null && body.type == "sub" && (track != null || id == TrackSelection.OFF)) chooseSubtitle(s, subtitleChoice(s, track), settled = true)
                if (ipc != null) setTrack(ipc, prop, id, if (body.type == "audio") s?.audioSelection else s?.subSelection)
            }
            "source" -> {
                val link = s?.set?.links?.firstOrNull { it.id == body.linkId } ?: body.linkId?.let(links::link) ?: throw IllegalArgumentException("Unknown link")
                if (s != null && inItem(s) { it.links.contains(link) }) {
                    if (s.mpvFailed) start(s.item, link.id, s.chosenSubs.map { it.id }, s.startAt, s.subtitle)
                    else playLink(s, link, newPick(s), resumeAt(s), byHand = true)
                }
            }
            "sub-add" -> {
                val sub = s?.set?.subtitles?.firstOrNull { it.id == body.id } ?: body.id?.let(links::subtitle) ?: throw IllegalArgumentException("Unknown subtitle")
                if (s != null && inItem(s) { it.subtitles.contains(sub) }) {
                    chooseSubtitle(s, SubtitleChoice.Added(sub), settled = false)
                    // Without a loaded file the next one starts with it.
                    if (ipc != null && s.fileLoaded && s.entryId != null) addSubtitle(s, ipc, sub, retry = true)
                }
            }
            else -> throw IllegalArgumentException("Unknown player command $cmd")
        }
    }

    private suspend fun scrubTo(ipc: MpvIpc, seconds: Double) {
        val began = scrub == null
        if (began) scrubResumes = !_state.value.paused
        val moved = began || seconds != scrubbedTo
        scrubbedTo = seconds
        scrub?.cancel()
        scrub = launch {
            delay(PlayerCommand.SCRUB_TIMEOUT_MS)
            endScrub(mpv.ipc)
        }
        if (began && scrubResumes) ipc.command("set_property", "pause", true)
        // mpv shows a frame for one seek before it takes the next, so these can come as fast as the finger moves.
        if (moved) ipc.command("seek", seconds, "absolute")
    }

    /** Carries on playing, if it was when the drag began. */
    private fun endScrub(ipc: MpvIpc?) {
        val timeout = scrub ?: return
        scrub = null
        timeout.cancel()
        // Not waited for: this also runs in the job just cancelled.
        if (scrubResumes) ipc?.post("set_property", "pause", false)
    }

    private fun markIfNearEnd(s: Session) {
        val st = _state.value
        if (st.duration > 0 && st.position > st.duration * 0.85) store.setWatched(s.item.provider, s.item.url, s.item.data, true)
    }

    /**
     * Distinguishing detail from a link name like `4KHDHub [Stream] HubCloud FSL · 1080p WEB-DL H.264 · 8.42 GB`:
     * the server variant (`HubCloud FSL`) and the release details (`WEB-DL H.264 · 8.42 GB`), minus what the label already shows.
     */
    private fun sourceExtras(source: String, name: String, quality: String): String {
        val parts = name.split(" · ")
        val head = parts[0].removePrefix(source).replace(Regex("\\[[^\\]]*]"), "").trim()
        val details = parts.drop(1).joinToString(" · ") { it.trim().removePrefix(quality).trim() }.trim()
        return listOf(head, details).filter { it.isNotEmpty() }.joinToString(" · ", prefix = " · ").takeIf { it != " · " } ?: ""
    }

    private suspend fun onScriptEvent(e: JsonObject) {
        val s = session
        when (e["type"]?.jsonPrimitive?.content) {
            "next" -> command("next", PlayerCommand())
            "prev" -> command("prev", PlayerCommand())
            "watched-next" -> command("watched-next", PlayerCommand())
            "skip" -> command("skip", PlayerCommand())
            "sources" -> if (s != null) {
                val stats = store.linkStats(s.item.provider)
                val profile = settings.activeSourceProfile()
                val list = ranked(s, profile).map { l ->
                    val quality = Mapper.qualityLabel(l.link.quality)
                    val failed = if (l.id in s.failed && l != s.link) " (failed)" else ""
                    val record = stats[l.link.source]?.let { "worked ${it.successes} of ${it.successes + it.failures}" } ?: "new"
                    mapOf("id" to l.id, "label" to "${l.link.source} · $quality${sourceExtras(l.link.source, l.link.name, quality)}$failed", "current" to (l == s.link),
                        "title" to "${l.link.source}${sourceExtras(l.link.source, l.link.name, quality)}", "hint" to "$quality$failed · priority ${profile.priority(l.link.source, l.link.quality, l.link.name)} · $record")
                }
                script("sources", mapOf("items" to list, "loading" to !s.set.done))
            }
            "source" -> e["id"]?.jsonPrimitive?.contentOrNull?.let { command("source", PlayerCommand(linkId = it)) }
            "episodes" -> if (s != null) {
                val season = s.item.episode?.season
                val progress = store.progressFor(s.item.provider)
                val list = s.item.episodes.withIndex().filter { it.value.season == season }.map { (i, ep) ->
                    mapOf("index" to i, "label" to (s.item.at(i).label ?: "Episode ${i + 1}"), "current" to (i == s.item.index), "watched" to (progress[ep.data]?.watched == true))
                }
                script("episodes", mapOf("items" to list))
            }
            "episode" -> e["index"]?.jsonPrimitive?.intOrNull?.let { command("episode", PlayerCommand(value = it.toDouble())) }
        }
    }

    private fun script(cmd: String, payload: Any?) {
        mpv.ipc?.post("script-message-to", "cloudstream", cmd, payload?.let { json.encodeToString(toJson(it)) } ?: "{}")
    }

    private fun osd(text: String) = script("osd", mapOf("text" to text))

    private fun toJson(v: Any?): kotlinx.serialization.json.JsonElement = when (v) {
        null -> kotlinx.serialization.json.JsonNull
        is String -> JsonPrimitive(v)
        is Number -> JsonPrimitive(v)
        is Boolean -> JsonPrimitive(v)
        is Map<*, *> -> JsonObject(v.entries.associate { (k, x) -> k.toString() to toJson(x) })
        is List<*> -> JsonArray(v.map(::toJson))
        else -> JsonPrimitive(v.toString())
    }

    /** Current link set for the sources sheet (the item being played), if any. */
    fun currentSet(): LinkSet? = session?.set

    /** [url] short enough for the log: no query, and a long path cut (proxy URLs pack signed headers into it). */
    private fun brief(url: String): String = runCatching {
        val uri = java.net.URI(url)
        val path = uri.rawPath.orEmpty()
        "${uri.scheme}://${uri.host}" + if (path.length > 48) path.take(48) + "…" else path
    }.getOrDefault(url.take(80))
}
