@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.util.UnstableApi
import android.app.Application
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Labels
import desktop.api.LinkDto
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.api.ProgressRequest
import desktop.api.SubtitleDto
import desktop.api.SubtitleFormat
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ApiException
import com.istarvin.cloudstream.data.CastReceiver
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.error
import com.istarvin.cloudstream.data.link
import com.istarvin.cloudstream.data.subtitle
import com.istarvin.cloudstream.ui.ProfileEditor
import com.istarvin.cloudstream.ui.SettingsSaver
import com.istarvin.cloudstream.ui.episodeTitle
import desktop.links.LinkRanking
import desktop.player.AudioPreference
import desktop.player.AudioTrackInfo
import desktop.player.AutoPlay
import desktop.player.EmbeddedSubInfo
import desktop.player.EmbeddedSubtitlePreference
import desktop.player.Languages
import desktop.player.LinkExpiry
import desktop.player.PlayerState
import desktop.player.SpeedHold
import desktop.player.Track
import desktop.player.SkipRange
import desktop.player.SkipRule
import desktop.player.SourceProfile
import desktop.player.SubtitleLine
import desktop.player.SubtitleLines
import desktop.player.SubtitlePreference
import desktop.player.Watched
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import java.io.File
import java.io.IOException

/** One title being played: its episodes (one dub for anime) and which one is current; movies have none. */
data class Item(val details: Details, val episodes: List<Episode>, val index: Int, val data: String) {
    val episode get() = episodes.getOrNull(index)
    val hasNext get() = index >= 0 && index + 1 < episodes.size
    val hasPrev get() = index > 0
    val isLive get() = details.kind == "live"
    val label get() = episode?.let { Labels.episode(it, index) }
    val displayLabel get() = episode?.let { episodeTitle(it, index) }

    fun at(i: Int) = copy(index = i, data = episodes[i].data)

    companion object {
        fun of(details: Details, data: String): Item {
            val target = details.episodes.firstOrNull { it.data == data }
            if (target == null || details.movieData == data) return Item(details, emptyList(), -1, data)
            val list = details.episodes.filter { it.dub == target.dub }
            return Item(details, list, list.indexOf(target), data)
        }
    }
}

/** What the player screen shows besides the video. */
data class Session(
    val item: Item? = null,
    /** resolving | loading | playing | error | ended */
    val status: String = "resolving",
    val message: String? = null,
    val links: List<LinkDto> = emptyList(),
    val subtitles: List<SubtitleDto> = emptyList(),
    val linksDone: Boolean = false,
    val current: LinkDto? = null,
    val failed: Set<String> = emptySet(),
    /** The side-loaded subtitle on screen, or null for an embedded track or none. */
    val subtitle: String? = null,
    val subtitlesOff: Boolean = false,
    val subtitleError: String? = null,
    val skips: List<SkipRange> = emptyList(),
    /** The opening/ending the position is in, while the player offers to skip it. */
    val skip: SkipRange? = null,
    /** Seconds until the next episode starts, while the end card counts down. */
    val upNext: Int? = null,
    /** Asks the screen to open the source picker (auto-play is off, or every link failed). */
    val pickSource: Boolean = false,
    /** Nothing plays until the viewer picks a source, whether or not the picker is still open. */
    val viewerPicks: Boolean = false,
)

/** The subtitle on screen and how many milliseconds [delay] it is shown after the times in its file. */
data class SubtitleTiming(
    /** The side-loaded subtitle's id; null for one of the stream's own. */
    val subtitle: String?,
    val format: Format,
    val delay: Long,
)

class PlayerViewModel(application: Application) : AndroidViewModel(application), CastReceiver {
    private val api = application.app.api
    private val cast = application.app.cast
    private val prefs = application.app.prefs
    private val appScope = application.app.scope
    private val openedOn = api.server
    private val serverAway = if (openedOn?.onDevice == true) "This device's server isn't answering, trying again…" else "Can't reach the server, trying again…"
    /** The server this title plays from, with its current session; progress must never land on one switched to since. */
    private val progressServer get() = api.server?.takeIf { it.baseUrl == openedOn?.baseUrl } ?: openedOn
    val engine = Engine(application, api.http)
    val player get() = engine.player
    private val speedHold = SpeedHold()
    /** A drag along a remote's progress bar, and what ends it if the remote goes quiet. */
    private var castScrubber: Scrubber? = null
    private var castScrubTimeout: Job? = null
    /** A held speed was locked on, here or by a remote. */
    var speedLocked by mutableStateOf(false)
        private set
    /** The player as the notification and media buttons see it, with next/previous moving between episodes. */
    val sessionPlayer by lazy {
        EpisodePlayer(
            engine.player,
            hasNext = { _session.value.item?.hasNext == true },
            hasPrev = { _session.value.item?.hasPrev == true },
            onNext = ::next,
            onPrev = ::prev,
        )
    }
    private val audio = application.getSystemService(AudioManager::class.java)

    private val _session = MutableStateFlow(Session())
    val session: StateFlow<Session> = _session

    /** The server's settings; what the source picker changes in them shows at once. */
    private val settingsSaver = SettingsSaver(api::updateSettings)
    /** The source picker's. Edits outlive the panel, as the picture can shrink into its small window meanwhile. */
    internal val profiles = ProfileEditor(settingsSaver, api::settings, viewModelScope, { Toast.makeText(application, it, Toast.LENGTH_LONG).show() })
    private val settings get() = settingsSaver.shown ?: ServerSettings()
    val profile: SourceProfile get() = settings.activeProfile

    private var linksJob: Job? = null
    private var pickJob: Job? = null
    private var completeJob: Job? = null
    /** Fetches the current link's stream and hands it to the player (see [play]). */
    private var playJob: Job? = null
    /** The player holds the current link's stream. While [play] still fetches it, the previous one stays loaded and its events say nothing about the current link. */
    private var linkLoaded = false
    private var prefetchJob: Job? = null
    /** When the next episode's links were last asked for ahead of time. */
    private var prefetchedAt: Long? = null
    private var countdownJob: Job? = null
    /** Waits to try the current link again after a dropped connection, or until the server is back. */
    private var retryJob: Job? = null
    /** How often the current link was tried again since it last played. */
    private var connectionRetries = 0
    /** Wait for the link and the subtitle another device picked to turn up in the list. */
    private var findLinkJob: Job? = null
    private var findSubtitleJob: Job? = null
    /** Whether the current link got as far as playing. */
    private var reachedReady = false
    /** Whether a link that finishes loading starts by itself: not while the video is paused. */
    private var playWanted = true
    /** There is no screen and background playback is off: nothing may start playing, and the countdown holds. */
    private var hidden = false
    /** When the list of links was asked for, on the clock that runs through sleep. */
    private var linksLoadedAt = 0L
    /** When the list the current link came from was. */
    private var linkListedAt = 0L
    /** The server can't be reached for the list; it's asked again as soon as it answers. */
    private var linksAway = false
    private val tried = mutableSetOf<String>()
    /** Where the next link starts: where the episode was left, the viewer last went, or the last link got to. */
    private var startAt: Double? = null
    private var playStartedAt: Long? = null
    private var recordedSuccess = false
    /** The viewer picked the current link, here or on another device. */
    private var pickedByHand = false
    private var skipsRequested = false
    private val skipped = mutableSetOf<SkipRange>()
    private var lastSaved = 0L
    /** Subtitles explicitly chosen in the picker this episode. */
    private val chosenSubs = mutableListOf<String>()
    /** The languages of those chosen from a list since replaced, to find them again in the new one. */
    private var chosenLabels = emptyList<String>()
    /** Side-loaded subtitles, downloaded once, by id: the file and its format. */
    private val subtitleFiles = mutableMapOf<String, Pair<File, SubtitleFormat>>()
    private val failedSubtitles = mutableSetOf<String>()
    private val subtitleDownloads = mutableMapOf<String, Job>()
    private var subtitleJob: Job? = null
    /** [subtitleJob] adds a subtitle the player picked, not the viewer. */
    private var subtitleJobAutomatic = false
    /** One of the stream's own subtitles is on screen. */
    private var embeddedOn = false
    /** The language and label of the one the viewer picked: it is shown in every link that has it, until they pick something else. */
    private var embeddedChosen: Pair<String?, String?>? = null
    /** Whether the audio track and the stream's own subtitle have been chosen for the current link. */
    private var audioPicked = false
    private var embeddedPicked = false
    /** The language the viewer picked by hand for this title, with the title's key; it follows them to the next episode and link. */
    private var audioChosen: Pair<String, String>? = null

    private val _timing = MutableStateFlow<SubtitleTiming?>(null)
    /** Null without a subtitle, or with one that can't be shown at another time (closed captions in the video). */
    val timing: StateFlow<SubtitleTiming?> = _timing
    /** The delays set for this episode's subtitles, by [delayKey]. */
    private val delays = mutableMapOf<String, Long>()
    /** Those set for subtitles from a list since replaced, by their label. */
    private val replacedDelays = mutableMapOf<String, Long>()
    /** The side-loaded subtitle last read as a whole, by id. */
    private var wholeFile: Pair<String, Job>? = null

    private var lastRequest: PlayRequest? = null
    private var requestJob: Job? = null
    /** Whether anything was asked for yet; a recreated activity then keeps what is running or loading. */
    val requested get() = lastRequest != null
    private val _loadError = MutableStateFlow<Throwable?>(null)
    /** Why the title last asked for couldn't be loaded. */
    val loadError: StateFlow<Throwable?> = _loadError

    private val _closed = MutableStateFlow(false)
    /** A device controlling this one sent Stop; the screen closes. */
    val closed: StateFlow<Boolean> = _closed

    init {
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (!linkLoaded) return
                when (state) {
                    Player.STATE_BUFFERING -> leaveEnd()
                    Player.STATE_READY -> {
                        leaveEnd()
                        reachedReady = true
                        connectionRetries = 0
                        if (_session.value.status == "loading") _session.update { it.copy(status = "playing", message = null) }
                        maybeAddSubtitle()
                    }
                    Player.STATE_ENDED -> onEnded()
                    else -> {}
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (!linkLoaded) return
                when {
                    // The live stream moved on past where we were: go on from where it is now.
                    error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                        player.seekToDefaultPosition()
                        player.prepare()
                    }
                    retriesConnection(error.errorCode, reachedReady, connectionRetries) -> retryConnection()
                    else -> onLinkFailed(error.errorCodeName + (error.cause?.message?.let { ": $it" } ?: ""))
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // The notification, a headset or another device can ask to play while there's no screen.
                if (playWhenReady && hidden) player.pause()
                else if (!hidden) {
                    playWanted = playWhenReady
                    // What plays takes the screen back from a title that couldn't be loaded.
                    if (playWhenReady) _loadError.value = null
                }
            }

            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // Also between two links, when there is only what is left of the last one to seek in: the next starts there.
                if (reason == Player.DISCONTINUITY_REASON_SEEK && player.currentMediaItem != null) startAt = newPosition.positionMs / 1000.0
            }

            override fun onTracksChanged(tracks: Tracks) {
                pickAudio(tracks)
                pickEmbeddedSubtitle(tracks)
                applySubtitleChoice(tracks)
                followSubtitle(tracks)
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (!isPlaying) saveProgress(force = true)
            }
        })
        viewModelScope.launch { while (isActive) { tick(); delay(500) } }
        viewModelScope.launch { _session.map { it.item?.index to it.item?.episodes?.size }.distinctUntilChanged().collect { sessionPlayer.refresh() } }
        cast.receiverPlayer = this
    }

    /**
     * Plays what [req] names, in place of anything playing or still loading. [known] saves loading the title's details.
     * A cast or a move from another device may name the link to play and the subtitles chosen there.
     */
    fun request(req: PlayRequest, known: Details? = null) {
        lastRequest = req
        requestJob?.cancel()
        _loadError.value = null
        fun Details.matches() = provider == req.provider && url == req.url
        requestJob = viewModelScope.launch {
            val details = known?.takeIf { it.matches() } ?: _session.value.item?.details?.takeIf { it.matches() && !it.partial } ?: try {
                api.details(req.provider, req.url, req.data)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The error takes the screen; what was playing mustn't go on behind it.
                cancelUpNext()
                pause()
                _loadError.value = e
                return@launch
            }
            loadSettings()
            ensureActive()
            open(Item.of(details, req.data), req.startAt, req.linkId, req.subtitleIds)
        }
    }

    /** Reads the settings again; the ones from before stay when the server doesn't answer. */
    suspend fun loadSettings() {
        runCatching { settingsSaver.load(api::settings) }
        profiles.rebase()
    }

    fun retryRequest() {
        lastRequest?.let { request(it) }
    }

    private fun open(item: Item, at: Double?, linkId: String? = null, subtitleIds: List<String> = emptyList()) {
        saveProgress(force = true)
        _loadError.value = null
        linksJob?.cancel()
        pickJob?.cancel()
        playJob?.cancel()
        linkLoaded = false
        prefetchJob?.cancel()
        prefetchedAt = null
        countdownJob?.cancel()
        retryJob?.cancel()
        findLinkJob?.cancel()
        findSubtitleJob?.cancel()
        playWanted = true
        player.stop()
        player.clearMediaItems()
        tried.clear()
        chosenSubs.clear()
        chosenLabels = emptyList()
        forgetSubtitles()
        delays.clear()
        replacedDelays.clear()
        embeddedOn = false
        embeddedChosen = null
        if (audioChosen?.first != titleKey(item)) audioChosen = null
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .build()
        skipped.clear()
        skipsRequested = false
        startAt = at
        chosenSubs.addAll(subtitleIds)
        _session.value = Session(item = item, status = "resolving", message = "Finding links…")
        completeJob?.cancel()
        if (item.details.partial) completeJob = viewModelScope.launch { complete(item.details) }

        linksJob = viewModelScope.launch {
            if (startAt == null && !item.isLive) startAt = resumePosition(item)
            collectLinks(item)
        }
        when {
            linkId != null -> pickWhenFound(linkId)
            settings.autoplayBest -> autoPick(fallback = false)
            else -> offerSources()
        }
    }

    /**
     * Asks the source about a title that started from its download alone, for the rest of its episodes and what skip times
     * need. Playback doesn't wait, and goes on as it is when the source can't be asked.
     */
    private suspend fun complete(partial: Details) {
        val found = try {
            api.details(partial.provider, partial.url)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return
        }
        val now = _session.value.item ?: return
        // It stays the title the download names, or history and progress would be kept twice.
        val item = Item.of(found.copy(provider = partial.provider, url = partial.url), now.data)
        if (now.index >= 0 && item.index < 0) return
        _session.update { it.copy(item = item) }
        prefetchedAt = null
        // Looked for without the title's ids, which found nothing.
        if (_session.value.skips.isEmpty()) skipsRequested = false
    }

    /**
     * Asks the viewer to pick, except that a downloaded copy plays by itself. The server names that one at once, so the
     * picker waits a moment for the first link.
     */
    private fun offerSources() {
        _session.update { it.copy(message = "Choose a source") }
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            withTimeoutOrNull(SAVED_WAIT_MS) { _session.first { it.links.isNotEmpty() || it.linksDone } }
            val saved = _session.value.links.firstOrNull { it.source == SourceProfile.DOWNLOADED_SOURCE && it.playable }
            if (saved != null) load(saved) else _session.update { it.copy(pickSource = true, viewerPicks = true) }
        }
    }

    /** Where [item] was left. A server that can't be reached is waited for: from the start would lose the viewer's place. */
    private suspend fun resumePosition(item: Item): Double? {
        var askedAgain = false
        while (true) try {
            return api.resume(item.details.provider, item.data)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (refused(e)) return null
            if (serverThereForList()) {
                if (askedAgain) return null
                askedAgain = true
            }
        }
    }

    private suspend fun collectLinks(item: Item, fresh: Boolean = false) {
        var askFresh = fresh
        var askedAgain = false
        while (true) {
            linksAway = false
            linksLoadedAt = SystemClock.elapsedRealtime()
            try {
                receiveLinks(item, askFresh)
                break
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // An answer that broke off, or none at all, doesn't mean that there are no links: the server is asked again.
                val there = refused(e) || serverThereForList()
                if (refused(e) || there && askedAgain) {
                    // One that is playing goes on without a list.
                    _session.update { if (it.links.isEmpty() && it.status == "resolving") it.copy(status = "error", message = "Couldn't load links: ${e.message}") else it }
                    break
                }
                askedAgain = askedAgain || there
                askFresh = false
                clearLinks()
            }
        }
        _session.update { it.copy(linksDone = true) }
        maybeAddSubtitle()
    }

    /** Adds [item]'s links and subtitles to the list as the server finds them. Throws if its answer ends before it is done. */
    private suspend fun receiveLinks(item: Item, fresh: Boolean) {
        var done = false
        api.links(item.details.provider, item.data, fresh).collect { ev ->
            when (ev.event) {
                "link" -> {
                    val l = ev.link()
                    _session.update { s -> s.copy(links = (s.links + l).sortedWith(LinkRanking.comparator(profile))) }
                }
                "subtitle" -> {
                    val sub = ev.subtitle()
                    _session.update { s -> s.copy(subtitles = s.subtitles + sub) }
                    maybeAddSubtitle()
                }
                "error" -> _session.update { it.copy(message = ev.error()) }
                "done" -> done = true
            }
        }
        if (!done) throw IOException("Connection lost")
    }

    /** As [serverReached], for the list of links: it says so only while nothing else is going on. */
    private suspend fun serverThereForList(): Boolean {
        val said = _session.value.message
        val there = serverReached {
            linksAway = true
            _session.update { if (it.status == "resolving") it.copy(message = serverAway) else it }
        }
        _session.update { if (it.status == "resolving" && it.message == serverAway) it.copy(message = said) else it }
        return there
    }

    /** Empties the list for another, whose ids can be new: the viewer's subtitles are found again by their language then. */
    private fun clearLinks() {
        val s = _session.value
        chosenLabels = chosenLabels + chosenSubs.mapNotNull { id -> s.subtitles.firstOrNull { it.id == id }?.lang }
        s.subtitles.forEach { sub -> delays[sub.id]?.let { replacedDelays[sub.lang] = it } }
        _session.update { it.copy(links = emptyList(), subtitles = emptyList(), linksDone = false) }
    }

    /**
     * Loads the current episode's list again, without interrupting what's playing: from the plugin, or with [fresh] off
     * whatever the server has by now.
     */
    fun reloadLinks(fresh: Boolean = true) {
        val item = _session.value.item ?: return
        linksJob?.cancel()
        clearLinks()
        linksJob = viewModelScope.launch { collectLinks(item, fresh) }
    }

    /**
     * Hands [use] what another device picked, once it is in the list; until then the job returned waits for it. That device can
     * have a newer list, which the server then has for this one too.
     */
    private fun <T : Any> whenListed(find: (Session) -> T?, use: (T) -> Unit): Job? {
        val now = _session.value
        find(now)?.let {
            use(it)
            return null
        }
        if (now.linksDone) reloadLinks(fresh = false)
        // By its data: the title's details can be filled in meanwhile (see [complete]).
        return viewModelScope.launch {
            val s = _session.first { it.item?.data != now.item?.data || it.linksDone || find(it) != null }
            if (s.item?.data == now.item?.data) find(s)?.let(use)
        }
    }

    /** Plays the link another device picked once it streams in; auto-picks if it never does. */
    private fun pickWhenFound(linkId: String) {
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            while (isActive) {
                val s = _session.value
                val link = s.links.firstOrNull { it.id == linkId && it.playable }
                if (link != null) {
                    load(link, byHand = true)
                    return@launch
                }
                if (s.linksDone) {
                    autoPick(fallback = false)
                    return@launch
                }
                delay(250)
            }
        }
    }

    /** Playable links the profile shows, best first. */
    fun ranked(s: Session = _session.value): List<LinkDto> =
        s.links.filter { it.playable && profile.visible(it.id, profile.priority(it), s.failed, s.current?.id) }
            .sortedWith(LinkRanking.comparator(profile))

    /** Hidden by the profile (negative priority or failed), for the picker's "show hidden" toggle. */
    fun hiddenCount(s: Session) = s.links.count { it.playable && !profile.visible(it.id, profile.priority(it), s.failed, s.current?.id) }

    fun priority(link: LinkDto) = profile.priority(link)

    private fun autoPick(fallback: Boolean) {
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            while (isActive) {
                val s = _session.value
                val candidates = ranked(s).filter { it.id !in tried }
                val ready = AutoPlay.ready(fallback, s.linksDone, candidates.firstOrNull()?.let(profile::priority) ?: 0, profile)
                if (ready && candidates.isNotEmpty()) {
                    load(candidates.first())
                    return@launch
                }
                if (s.linksDone && candidates.isEmpty()) {
                    val msg = when {
                        tried.isNotEmpty() -> "All links failed"
                        s.links.none { it.playable } -> s.message?.takeIf { s.links.isEmpty() } ?: "No playable links"
                        else -> "No playable links match this source profile. Pick one yourself."
                    }
                    _session.update { it.copy(status = "error", message = msg, pickSource = true) }
                    return@launch
                }
                delay(250)
            }
        }
    }

    /** Plays [link], picked by hand, from the current position when switching sources mid-episode. */
    fun play(link: LinkDto, from: Double? = null) {
        findLinkJob?.cancel()
        playWanted = true
        load(link, from, byHand = true)
    }

    private fun load(link: LinkDto, from: Double? = null, byHand: Boolean = false) {
        pickJob?.cancel()
        // The viewer's subtitle carries over to this link; one picked for them is picked again.
        if (subtitleJobAutomatic) subtitleJob?.cancel()
        countdownJob?.cancel()
        retryJob?.cancel()
        val s = _session.value
        val item = s.item ?: return
        // An earlier switch still fetching would load its stream over this one.
        playJob?.cancel()
        startAt = from ?: startAt
        linkLoaded = false
        reachedReady = false
        connectionRetries = 0
        // Played again after the server was away, it can be from a list since replaced.
        if (s.links.any { it.id == link.id }) linkListedAt = linksLoadedAt
        tried.add(link.id)
        playStartedAt = null
        // One that played well before stays worth looking up again.
        recordedSuccess = recordedSuccess && s.current?.id == link.id
        pickedByHand = byHand
        _session.update {
            it.copy(current = link, failed = it.failed - link.id, status = "loading", message = "Loading ${link.source} ${link.qualityLabel}…", pickSource = false, viewerPicks = false, upNext = null)
        }
        playJob = viewModelScope.launch {
            try {
                val direct = prefs.player.first().directLinks
                // Subtitles download beside the stream request.
                defaultSubtitles(link).forEach(::fetchSubtitle)
                val stream = api.stream(link.id, direct)
                // Listed again: more may have arrived meanwhile.
                val wanted = defaultSubtitles(link)
                selectDefault(wanted)
                // A slow one doesn't hold up the video; it is added when it arrives.
                withTimeoutOrNull(SUBTITLE_WAIT_MS) { wanted.map(::fetchSubtitle).joinAll() }
                val metadata = MediaMetadata.Builder()
                    .setTitle(item.details.name)
                    .setDisplayTitle(listOfNotNull(item.details.name, item.displayLabel).joinToString(" · "))
                    .setArtist(item.displayLabel)
                    .setArtworkUri((item.episode?.poster ?: item.details.poster)?.let { runCatching { Uri.parse(api.resolve(it)) }.getOrNull() })
                    .build()
                val url = api.resolve(stream.url)
                val access = engine.probe(stream, url, othersLeft())
                val subs = wanted.mapNotNull(::subtitleConfig)
                if (subs.none { it.id == SUB_PREFIX + _session.value.subtitle }) {
                    _session.update { it.copy(subtitle = null) }
                }
                val media = engine.item(stream, url, subs, metadata, access, others = othersLeft())
                // Reset only now: until here the old item is still loaded (and stays if this link fails), and its tracks
                // would use up the new link's automatic picks.
                audioPicked = false
                embeddedPicked = false
                embeddedOn = false
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                    .setPreferredAudioLanguages()
                    .build()
                linkLoaded = true
                if (hidden) playWanted = false
                player.setMediaItem(media, startPosition(startAt, item.isLive))
                player.playWhenReady = playWanted
                player.prepare()
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                if (forgotten(e)) {
                    // The server forgot these links (they expire); resolve again from where we were.
                    notePosition()
                    renewLinks(link)
                } else onLinkFailed(e.message ?: "error")
            } catch (e: Exception) {
                onLinkFailed(e.message ?: e.javaClass.simpleName)
            }
        }
    }

    private fun onLinkFailed(reason: String) {
        val failed = _session.value.current ?: return
        if (failed.id in _session.value.failed) return
        notePosition()
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            // Without the server no link can play, so this one isn't to blame.
            val there = serverReached { _session.update { it.copy(status = "loading", message = serverAway) } }
            if (there) leaveLink(failed, reason) else load(failed, byHand = pickedByHand)
        }
    }

    /** Has the next link start where the video is, unless that is the very start: a link that can't seek begins there. */
    private fun notePosition() {
        currentPosition().takeIf { it > 5 }?.let { startAt = it }
    }

    /** Whether [error] is the server's own answer. A gateway in front of it can also answer, for a server that is away. */
    private fun refused(error: Exception) = error is ApiException && error.code !in 502..504

    /** Whether [error] says that the server doesn't know the current link any more. If its list is new it is just a bad link. */
    private fun forgotten(error: Exception) =
        error is ApiException && error.code == 410 && SystemClock.elapsedRealtime() - linkListedAt > FORGOTTEN_AFTER_MS

    /** Whether the server answers. If it doesn't, [onAway] is called, and this is false once the server is back. */
    private suspend fun serverReached(onAway: () -> Unit): Boolean {
        if (api.reachable()) return true
        onAway()
        var wait = SERVER_RETRY_MS.first
        do {
            delay(wait)
            wait = (wait * 3 / 2).coerceAtMost(SERVER_RETRY_MS.last)
        } while (!api.reachable())
        return false
    }

    /** Whether there is, or may still come, another link to go on with. */
    private fun othersLeft(s: Session = _session.value) = !s.linksDone || ranked(s).any { it.id !in tried }

    /** Tries the next link, or looks the links up again. */
    private suspend fun leaveLink(failed: LinkDto, reason: String) {
        val s = _session.value
        // An old address has probably just run out, which says nothing against its source.
        val left = othersLeft(s)
        val age = SystemClock.elapsedRealtime() - linkListedAt
        if (LinkExpiry.renew(age, wanted = recordedSuccess || pickedByHand, left) || !reportFailure(failed)) return renewLinks(failed)
        _session.update { it.copy(failed = it.failed + failed.id) }
        val next = ranked(_session.value).firstOrNull { it.id !in tried }
        android.util.Log.i("Player", "Link ${failed.source} failed ($reason); next: ${next?.source}")
        _session.update {
            it.copy(status = "resolving", message = if (next != null) "Link failed, trying ${next.source} ${next.qualityLabel}…" else "Link failed, waiting for more links…")
        }
        autoPick(fallback = true)
    }

    /**
     * Counts a failure of [link] for its source. False if the server doesn't know the link any more: it was restarted,
     * which ended every address it had given out, so the failure says nothing.
     */
    private suspend fun reportFailure(link: LinkDto): Boolean {
        try {
            api.report(link.id, success = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return !forgotten(e)
        }
        return true
    }

    /** Resolves the episode's links again and goes on with [link]'s source, where and as the video was. */
    private fun renewLinks(link: LinkDto) {
        android.util.Log.i("Player", "Links expired, loading them again for ${link.source}")
        retryJob?.cancel()
        countdownJob?.cancel()
        linkLoaded = false
        player.stop()
        // The viewer may have had them looked up again since, which gave them other ids.
        val s = _session.value
        val renewed = s.linksDone && SystemClock.elapsedRealtime() - linksLoadedAt <= LinkExpiry.TTL_MS &&
            s.links.any { it.playable } && s.links.none { it.id == link.id }
        if (!renewed) reloadLinks()
        forgetSubtitles()
        tried.clear()
        _session.update {
            it.copy(status = "resolving", message = "Links expired, loading them again…", failed = emptySet(), subtitle = null, upNext = null)
        }
        pickAgain(link)
    }

    /** Waits a while for [link]'s source to turn up in the list being loaded; without it, picks as usual. */
    private fun pickAgain(link: LinkDto) {
        pickJob?.cancel()
        pickJob = viewModelScope.launch {
            while (isActive) {
                val s = _session.value
                val same = sameLink(s.links, link)
                if (same != null) {
                    load(same, byHand = pickedByHand)
                    return@launch
                }
                // Counted from when the server was asked, which is again once it's back.
                val waited = !linksAway && SystemClock.elapsedRealtime() - linksLoadedAt >= LinkExpiry.SAME_SOURCE_WAIT_MS
                if (s.linksDone || waited) {
                    autoPick(fallback = true)
                    return@launch
                }
                delay(250)
            }
        }
    }

    private fun retryConnection() {
        connectionRetries++
        _session.update { it.copy(status = "loading", message = "Connection lost, trying again…") }
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            delay(CONNECTION_RETRY_MS)
            // Goes on from the same position.
            player.prepare()
        }
    }

    // ---- subtitles ---------------------------------------------------------------------------------------------

    /** The viewer's choices that are in the list, the latest first. */
    private fun chosen(s: Session = _session.value) = chosenSubtitles(chosenLabels, chosenSubs, s.subtitles)

    /** Chosen ones, plus up to three in the preferred language. */
    private fun defaultSubtitles(link: LinkDto): List<SubtitleDto> {
        val s = _session.value
        val chosen = chosen(s)
        val preferred = s.subtitles.filter { it !in chosen && it.id !in failedSubtitles && SubtitlePreference.preferredLanguage(it.lang) }
        return chosen + SubtitlePreference.order(preferred, link.source, link.name, s.linksDone) { it.lang }.take(3)
    }

    /** Turns on the first of [subs] unless one of them is on; for a dub only one the viewer chose. */
    private fun selectDefault(subs: List<SubtitleDto>) {
        val s = _session.value
        if (s.subtitlesOff || embeddedChosen != null || subs.any { it.id == s.subtitle }) return
        val select = subs.firstOrNull()?.takeIf { s.item?.episode?.dub != "Dubbed" || it in chosen(s) }
        _session.update { it.copy(subtitle = select?.id) }
    }

    /**
     * Subtitles arriving, or downloaded, after the link started: the viewer's choice in any language, else the first
     * preferred one if none is on yet and it's not a dub.
     */
    private fun maybeAddSubtitle() {
        val s = _session.value
        val link = s.current ?: return
        if (s.status != "playing" || s.subtitlesOff || embeddedOn || subtitleJob?.isActive == true) return
        // What's on came from the list before this one: it stays for as long as this link plays.
        if (s.subtitle != null && s.subtitles.none { it.id == s.subtitle }) return
        val chosen = chosen(s)
        if (chosen.any { it.id == s.subtitle }) return
        // One picked for the viewer gives way to their own, which can arrive after it.
        val pick = chosen.firstOrNull { it.id !in failedSubtitles } ?: run {
            if (s.subtitle != null || s.item?.episode?.dub == "Dubbed") return
            SubtitlePreference.order(s.subtitles.filter { it.id !in failedSubtitles && SubtitlePreference.preferredLanguage(it.lang) }, link.source, link.name, s.linksDone) { it.lang }
                .firstOrNull() ?: return
        }
        selectSubtitle(pick, automatic = true)
    }

    /**
     * Downloads a side-loaded subtitle into [subtitleFiles], once: whoever wants it meanwhile waits for the same
     * download. The server sniffs the format and serves it with the right type.
     */
    private fun fetchSubtitle(sub: SubtitleDto): Job = subtitleDownloads[sub.id]?.takeIf { it.isActive || sub.id in subtitleFiles }
        ?: viewModelScope.launch {
            try {
                subtitleFiles[sub.id] = withContext(Dispatchers.IO) {
                    val dir = File(getApplication<Application>().cacheDir, "subs").apply { mkdirs() }
                    api.http.newCall(Request.Builder().url(api.subtitleUrl(sub)).build()).execute().use { res ->
                        if (!res.isSuccessful) throw IOException("Subtitle server answered ${res.code}")
                        val type = res.header("Content-Type").orEmpty().substringBefore(';').trim()
                        val format = SubtitleFormat.entries.firstOrNull { it.mime == type } ?: SubtitleFormat.SRT
                        val f = File(dir, "${sub.id}.${format.extension}")
                        f.writeBytes(res.body.bytes())
                        f to format
                    }
                }
                failedSubtitles.remove(sub.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Player", "Couldn't load subtitle ${sub.id}", e)
                failedSubtitles.add(sub.id)
                _session.update { it.copy(subtitleError = "Couldn't load ${sub.lang}. Select it to retry.") }
            }
        }.also { subtitleDownloads[sub.id] = it }

    /** Drops the downloads of a list of subtitles that is gone. */
    private fun forgetSubtitles() {
        subtitleJob?.cancel()
        subtitleDownloads.values.forEach { it.cancel() }
        subtitleDownloads.clear()
        subtitleFiles.clear()
        failedSubtitles.clear()
        wholeFile?.second?.cancel()
        wholeFile = null
        engine.sync.files.clear()
    }

    /** [sub] as part of a media item, once it is downloaded. */
    private fun subtitleConfig(sub: SubtitleDto): MediaItem.SubtitleConfiguration? {
        val (file, format) = subtitleFiles[sub.id] ?: return null
        return MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(file))
            .setId(SUB_PREFIX + sub.id)
            .setMimeType(format.mime)
            .setLanguage(sub.lang)
            .setLabel(sub.lang)
            .setSelectionFlags(if (sub.id == _session.value.subtitle) C.SELECTION_FLAG_DEFAULT else 0)
            .build()
    }

    /** Shows a side-loaded subtitle, downloading it first if need be. */
    fun selectSubtitle(sub: SubtitleDto, automatic: Boolean = false) {
        subtitleJob?.cancel()
        subtitleJobAutomatic = automatic
        if (!automatic) {
            findSubtitleJob?.cancel()
            embeddedChosen = null
            chosenSubs.remove(sub.id)
            chosenSubs.add(sub.id)
        }
        if (sub.id in subtitleFiles) return showSubtitle(sub)
        subtitleJob = viewModelScope.launch {
            fetchSubtitle(sub).join()
            if (sub.id in subtitleFiles) showSubtitle(sub)
            else if (automatic) {
                subtitleJob = null
                maybeAddSubtitle()
            }
        }
    }

    /** Turns a downloaded subtitle on: re-opens the stream with it added, at the same position. */
    private fun showSubtitle(sub: SubtitleDto) {
        embeddedOn = false
        _session.update { it.copy(subtitle = sub.id, subtitlesOff = false, subtitleError = null) }
        // A link still on its way takes the choice with it; what the player holds until then is the previous one.
        if (!linkLoaded && _session.value.current != null) return
        val current = player.currentMediaItem ?: return
        val configs = current.localConfiguration?.subtitleConfigurations.orEmpty()
        if (configs.any { it.id == SUB_PREFIX + sub.id }) return applySubtitleChoice(player.currentTracks)
        val added = subtitleConfig(sub) ?: return
        val pos = startPosition(currentPosition(), _session.value.item?.isLive == true)
        player.setMediaItem(current.buildUpon().setSubtitleConfigurations(configs + added).build(), pos)
        player.prepare()
    }

    /** Shows an embedded text track (from the stream itself) that the viewer picked. */
    fun selectEmbedded(group: Tracks.Group, index: Int) {
        findSubtitleJob?.cancel()
        embeddedChosen = group.getTrackFormat(index).subtitleName()
        showEmbedded(group, index)
    }

    private fun showEmbedded(group: Tracks.Group, index: Int) {
        subtitleJob?.cancel()
        embeddedOn = true
        _session.update { it.copy(subtitle = null, subtitlesOff = false, subtitleError = null) }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }

    fun subtitlesOff() {
        findSubtitleJob?.cancel()
        subtitleJob?.cancel()
        embeddedOn = false
        embeddedChosen = null
        _session.update { it.copy(subtitle = null, subtitlesOff = true, subtitleError = null) }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    fun selectAudio(group: Tracks.Group, index: Int) {
        val format = group.getTrackFormat(index)
        val lang = Languages.normalize(format.language, format.label)
        val key = _session.value.item?.let(::titleKey)
        if (lang != null && key != null) audioChosen = key to lang
        audioPicked = true
        // The preferred language too, or a re-prepare that loses the override brings the automatic pick's language back.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .setPreferredAudioLanguages(*listOfNotNull(lang).toTypedArray())
            .build()
    }

    /** A null group restores adaptive video selection. */
    fun selectVideo(group: Tracks.Group? = null, index: Int = 0) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .apply { if (group != null) setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index)) }
            .build()
    }

    private fun titleKey(item: Item) = item.details.provider + "\n" + item.details.url

    private fun Format.audioInfo() = AudioTrackInfo(
        lang = language,
        label = label,
        default = selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
        main = roleFlags and C.ROLE_FLAG_MAIN != 0,
        dub = roleFlags and C.ROLE_FLAG_DUB != 0,
        auxiliary = roleFlags and (C.ROLE_FLAG_COMMENTARY or C.ROLE_FLAG_DESCRIBES_VIDEO) != 0,
    )

    /**
     * Starts with the audio in the title's original language (Japanese for anime, Chinese rather than a Hindi dub), or
     * English when the viewer picked the dubbed version of an episode; a language chosen by hand earlier wins. The
     * track is overridden outright and its language is also preferred, so the choice survives the stream being
     * re-prepared.
     */
    private fun pickAudio(tracks: Tracks) {
        if (audioPicked) return
        val s = _session.value
        val item = s.item ?: return
        val refs = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) }.map { g to it } }
        if (refs.size < 2) return
        audioPicked = true
        val d = item.details
        val i = AudioPreference.pick(
            refs.map { (g, i) -> g.getTrackFormat(i).audioInfo() },
            AudioPreference.originalLanguage(d.type, d.tags),
            d.type,
            dubbed = item.episode?.dub == "Dubbed",
            chosen = audioChosen?.takeIf { it.first == titleKey(item) }?.second,
        ) ?: return
        val (group, index) = refs[i]
        if (group.isTrackSelected(index)) return
        val format = group.getTrackFormat(index)
        val params = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
        Languages.normalize(format.language, format.label)?.let { params.setPreferredAudioLanguages(it) }
        player.trackSelectionParameters = params.build()
    }

    private fun Format.subtitleName() = language to label

    /**
     * The stream's own English subtitle is timed to the very file being played, so it is shown unless the viewer chose
     * something else: a full track, or for a dub only a forced (signs and songs) one. It replaces a side-loaded
     * subtitle picked automatically. One of the stream's own that the viewer picked is looked for in the next link.
     */
    private fun pickEmbeddedSubtitle(tracks: Tracks) {
        if (embeddedPicked || !linkLoaded || tracks.isEmpty) return
        val s = _session.value
        val refs = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
            .flatMap { g -> (0 until g.length).filter { g.isTrackSupported(it) && g.getTrackFormat(it).id?.contains(SUB_PREFIX) != true }.map { g to it } }
        if (refs.isEmpty()) return
        embeddedPicked = true
        if (s.subtitlesOff) return
        val same = refs.firstOrNull { (g, i) -> g.getTrackFormat(i).subtitleName() == embeddedChosen }
        if (same != null) return showEmbedded(same.first, same.second)
        // Without it one is picked as for any other link.
        if (chosenSubs.isNotEmpty() || chosenLabels.isNotEmpty()) return
        val i = EmbeddedSubtitlePreference.pick(
            refs.map { (g, i) ->
                val f = g.getTrackFormat(i)
                EmbeddedSubInfo(f.language, f.label, f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, f.selectionFlags and C.SELECTION_FLAG_FORCED != 0)
            },
            dubbed = s.item?.episode?.dub == "Dubbed",
        ) ?: return
        val (group, index) = refs[i]
        showEmbedded(group, index)
    }

    private fun applySubtitleChoice(tracks: Tracks) {
        val s = _session.value
        val id = s.subtitle ?: return
        val group = tracks.groups.firstOrNull { g ->
            g.type == C.TRACK_TYPE_TEXT && (0 until g.length).any { g.getTrackFormat(it).id?.substringAfterLast(':') == SUB_PREFIX + id }
        } ?: return
        if (group.isSelected) return
        val index = (0 until group.length).first { group.getTrackFormat(it).id?.substringAfterLast(':') == SUB_PREFIX + id }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }

    // ---- the subtitle's timing ---------------------------------------------------------------------------------

    /** Takes over the delay of the subtitle that is on screen now. Each has its own, as each can be timed to another cut. */
    private fun followSubtitle(tracks: Tracks) {
        val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }
        val format = group?.let { g -> (0 until g.length).firstOrNull(g::isTrackSelected)?.let(g::getTrackFormat) }?.takeIf { it.shiftable }
        val subtitle = format?.id?.substringAfterLast(':')?.takeIf { it.startsWith(SUB_PREFIX) }?.removePrefix(SUB_PREFIX)
        val delay = format?.let { delays[delayKey(subtitle, it)] ?: replacedDelays[it.label].takeIf { subtitle != null } } ?: 0
        showTiming(format?.let { SubtitleTiming(subtitle, it, delay) })
    }

    private fun delayKey(subtitle: String?, format: Format) = subtitle ?: "${format.language}\n${format.label}"

    private fun showTiming(timing: SubtitleTiming?) {
        _timing.value = timing
        engine.setSubtitleDelay(timing?.delay ?: 0)
        if (timing != null && timing.delay != 0L) readWholeFile(timing)
    }

    /** Has all lines of a side-loaded subtitle at hand, which a delay and the list of them need. */
    private fun readWholeFile(timing: SubtitleTiming) {
        val id = timing.subtitle ?: return
        val (file, format) = subtitleFiles[id] ?: return
        if (timing.format.ass || wholeFile?.first == id) return
        wholeFile?.second?.cancel()
        wholeFile = id to viewModelScope.launch {
            val cues = withContext(Dispatchers.IO) { runCatching { CueList.of(file.readBytes(), format.mime) } }
            cues.onSuccess { engine.sync.files[SUB_PREFIX + id] = it }
                // Then there are the lines the player itself reads of it.
                .onFailure { android.util.Log.w("Player", "Couldn't list subtitle $id", it) }
        }
    }

    /** Where the video is, by the clock the subtitles go by, in milliseconds. */
    fun subtitleClock(): Long {
        val timeline = player.currentTimeline
        val start = if (timeline.isEmpty) 0 else timeline.getPeriod(player.currentPeriodIndex, Timeline.Period()).positionInWindowMs
        return player.currentPosition - start
    }

    fun setSubtitleDelay(ms: Long) {
        val timing = _timing.value ?: return
        delays[delayKey(timing.subtitle, timing.format)] = ms
        showTiming(timing.copy(delay = ms))
    }

    /** Has [line] start now: the viewer hears it. */
    fun syncSubtitle(line: SubtitleLine) = setSubtitleDelay(SubtitleLines.delay(line, subtitleClock()))

    /** While [on] the lines still to come are read too, for [subtitleLines]. */
    fun listSubtitleLines(on: Boolean) = engine.listSubtitleLines(on)

    /** The lines of the subtitle on screen; of one in the stream, those that have loaded. */
    suspend fun subtitleLines(): List<SubtitleLine> {
        val timing = _timing.value ?: return emptyList()
        readWholeFile(timing)
        wholeFile?.second?.join()
        return withContext(Dispatchers.Default) { engine.subtitleLines(timing.format) }
    }

    // ---- progress, skips, the end ------------------------------------------------------------------------------

    private fun currentPosition() = player.currentPosition / 1000.0
    private fun duration() = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: 0.0

    private fun tick() {
        val s = _session.value
        val item = s.item ?: return
        if (s.status != "playing") return
        val pos = currentPosition()
        val dur = duration()
        if (player.isPlaying) {
            val started = playStartedAt ?: System.currentTimeMillis().also { playStartedAt = it }
            if (!recordedSuccess && System.currentTimeMillis() - started >= Watched.SUCCESS_AFTER_SECONDS * 1000) {
                recordedSuccess = true
                s.current?.let { l -> viewModelScope.launch { runCatching { api.report(l.id, success = true) } } }
            }
            saveProgress()
            prefetchNext(item, pos, dur)
        }
        if (dur > 0 && !skipsRequested) {
            skipsRequested = true
            loadSkips(item, dur)
        }
        val current = SkipRule.current(s.skips, pos)?.takeIf { settings.skipSegments != "off" && it !in skipped }
        // Not under a drag, which only passes through.
        if (settings.skipSegments == "auto" && !player.isScrubbingModeEnabled) SkipRule.autoSkip(s.skips, pos, skipped)?.let { skip(it) }
        if (current != s.skip) _session.update { it.copy(skip = current) }
    }

    /**
     * Has the server look up the next episode's links near the end, so it starts at once, and again when they have got too
     * old to be used.
     */
    private fun prefetchNext(item: Item, pos: Double, dur: Double) {
        if (!item.hasNext || dur <= 0 || pos <= dur * Watched.PREFETCH_FRACTION) return
        val now = SystemClock.elapsedRealtime()
        if (prefetchedAt?.let { now - it <= LinkExpiry.TTL_MS } == true) return
        prefetchedAt = now
        val next = item.at(item.index + 1)
        prefetchJob?.cancel()
        prefetchJob = viewModelScope.launch { runCatching { api.links(next.details.provider, next.data).collect {} } }
    }

    private fun loadSkips(item: Item, duration: Double) {
        val d = item.details
        val episode = item.episode?.episode ?: return
        if (!desktop.player.SkipRule.eligible(d.kind, d.malId, d.aniListId, d.imdbId) || settings.skipSegments == "off") return
        viewModelScope.launch {
            val ranges = runCatching { api.skips(d.malId, d.aniListId, episode, duration, d.imdbId, item.episode?.season) }.getOrDefault(emptyList())
            if (_session.value.item == item) _session.update { it.copy(skips = ranges) }
        }
    }

    fun skip(range: SkipRange? = _session.value.skip) {
        range ?: return
        skipped.add(range)
        player.seekTo((range.end * 1000).toLong())
        _session.update { it.copy(skip = null) }
    }

    private fun saveProgress(force: Boolean = false) {
        val s = _session.value
        val item = s.item ?: return
        val pos = currentPosition()
        val dur = duration()
        if (s.current == null || dur <= 0 || pos <= 0) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSaved < 5000) return
        lastSaved = now
        val req = ProgressRequest(item.details.provider, item.details.url, item.data, position = pos, duration = dur, label = item.label)
        val server = progressServer
        appScope.launch { runCatching { api.saveProgress(req, server) } }
    }

    private fun onEnded() {
        val s = _session.value
        val item = s.item ?: return
        val dur = duration()
        viewModelScope.launch {
            runCatching { api.saveProgress(ProgressRequest(item.details.provider, item.details.url, item.data, watched = true, position = dur, duration = dur, label = item.label), progressServer) }
        }
        if (settings.autoplayNext && item.hasNext) {
            countdownJob?.cancel()
            countdownJob = viewModelScope.launch {
                var n = 5
                while (n > 0) {
                    _session.update { it.copy(status = "ended", upNext = n) }
                    delay(1000)
                    // Holds while the screen is away, to go on when it's back.
                    if (!hidden) n--
                }
                next()
            }
        } else _session.update { it.copy(status = "ended", message = "Finished") }
    }

    /** A seek or a replay after the end: the countdown is off and the episode is playing again. */
    private fun leaveEnd() {
        if (_session.value.status != "ended") return
        countdownJob?.cancel()
        _session.update { it.copy(status = "playing", upNext = null, message = null) }
    }

    /** Whether the video stands still, or will once it has loaded, until the viewer plays it. */
    val paused: Boolean get() =
        if (linkLoaded) {
            !player.playWhenReady || player.playbackState == Player.STATE_ENDED ||
                player.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS
        } else !playWanted

    /** Play, which after the end means from the start again. */
    fun resume() {
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
        player.play()
    }

    /** Pauses the video, also one that is still loading. */
    fun pause() {
        playWanted = false
        player.pause()
    }

    fun cancelUpNext() {
        countdownJob?.cancel()
        _session.update { it.copy(upNext = null) }
    }

    fun next() {
        val item = _session.value.item ?: return
        if (item.hasNext) open(item.at(item.index + 1), null)
    }

    fun prev() {
        val item = _session.value.item ?: return
        if (item.hasPrev) open(item.at(item.index - 1), null)
    }

    fun episode(index: Int) {
        val item = _session.value.item ?: return
        if (index in item.episodes.indices) open(item.at(index), null)
    }

    fun retry() {
        val item = _session.value.item ?: return
        open(item, currentPosition().takeIf { it > 5 } ?: startAt)
    }

    /**
     * Whether [s] can stay as it is for long: it is the viewer's turn, with something to pick from, or the server is away. Not
     * while another device controls this one and may be where the pick is made: asleep, this one couldn't be reached.
     */
    fun waits(s: Session): Boolean = s.message == serverAway ||
        s.viewerPicks && (s.linksDone || s.links.any { it.playable }) && cast.devices.value.none { it.id == cast.id && it.controller != null }

    fun dismissPicker() = _session.update { it.copy(pickSource = false) }

    fun onStart() {
        hidden = false
        decodeVideo(true)
    }

    /** The screen is gone; [hide] when the sound goes with it (no background playback, or the player is closing). */
    fun onStop(hide: Boolean) {
        saveProgress(force = true)
        if (!hide) return decodeVideo(false)
        hidden = true
        // A video paused here stays paused; a link still on its way plays if the screen is back by then.
        if (linkLoaded) playWanted = false
        player.pause()
    }

    /** Without a screen only the sound goes on. The player would decode the picture all the same, and throw it away. */
    private fun decodeVideo(on: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build()
    }

    override fun onCleared() {
        saveProgress(force = true)
        if (cast.receiverPlayer === this) cast.receiverPlayer = null
        engine.release()
    }

    // ---- casting: this player as a device others control -------------------------------------------------------

    /** Audio or text tracks, numbered from 1 in the order the stream lists them: the ids other devices see. */
    private data class TrackRef(val id: Int, val group: Tracks.Group, val index: Int)

    private fun trackRefs(type: Int): List<TrackRef> {
        var n = 0
        return player.currentTracks.groups.filter { it.type == type }.flatMap { g ->
            (0 until g.length).filter { g.isTrackSupported(it) }.map { TrackRef(++n, g, it) }
        }
    }

    override val castReady get() = !hidden

    override fun castState(): PlayerState {
        val s = _session.value
        val error = _loadError.value
        // The title asked for is still being looked up, or couldn't be.
        val opening = lastRequest?.takeIf { error != null || requestJob?.isActive == true }
        if (opening != null) return PlayerState(
            status = if (error != null) "error" else "resolving",
            message = if (error != null) "Couldn't load the title: ${error.message}" else "Loading the title…",
            paused = true,
            volume = deviceVolume(),
            title = s.item?.details?.takeIf { it.provider == opening.provider && it.url == opening.url }?.name,
            provider = opening.provider,
            url = opening.url,
            data = opening.data,
        )
        val item = s.item ?: return PlayerState(paused = true)
        val status = when (s.status) {
            "resolving", "loading" -> "resolving"
            "error" -> "error"
            else -> if (paused) "paused" else "playing"
        }
        fun tracks(type: Int, name: String) = trackRefs(type).map { r ->
            val f = r.group.getTrackFormat(r.index)
            Track(r.id, name, f.label, f.language, r.group.isTrackSelected(r.index), f.id?.contains(SUB_PREFIX) == true)
        }
        return PlayerState(
            status = status,
            message = s.message,
            position = currentPosition(),
            duration = duration(),
            paused = paused,
            volume = deviceVolume(),
            speed = player.playbackParameters.speed.toDouble(),
            speedLocked = speedLocked,
            title = item.details.name,
            episodeLabel = item.label,
            provider = item.details.provider,
            url = item.details.url,
            data = item.data,
            poster = item.episode?.poster ?: item.details.poster,
            link = s.current,
            audioTracks = tracks(C.TRACK_TYPE_AUDIO, "audio"),
            subTracks = if (s.subtitlesOff) tracks(C.TRACK_TYPE_TEXT, "sub").map { it.copy(selected = false) } else tracks(C.TRACK_TYPE_TEXT, "sub"),
            hasNext = item.hasNext,
            hasPrev = item.hasPrev,
            failedLinks = s.failed.toList(),
            skip = s.skip,
        )
    }

    /** Another device cast something here while the player is open: play it in place. */
    override fun castPlay(req: PlayRequest) {
        endCastScrub()
        request(req)
    }

    private fun castScrub(positionMs: Long) {
        val scrubber = castScrubber ?: Scrubber(player).takeIf { it.begin() }?.also { castScrubber = it } ?: return
        scrubber.seek(positionMs)
        castScrubTimeout?.cancel()
        castScrubTimeout = viewModelScope.launch {
            delay(PlayerCommand.SCRUB_TIMEOUT_MS)
            endCastScrub()
        }
    }

    /** Ends a remote's drag at [positionMs] and carries on playing; false when there was none. */
    private fun endCastScrub(positionMs: Long = player.currentPosition): Boolean {
        val scrubber = castScrubber ?: return false
        castScrubber = null
        castScrubTimeout?.cancel()
        scrubber.end(positionMs)
        return true
    }

    /** Holds, locks, unlocks or releases the speed, see [SpeedHold]. */
    fun speed(type: String?, value: Double? = null) {
        val rate = speedHold.command(type, value, player.playbackParameters.speed.toDouble())
        if (rate != null) player.playbackParameters = PlaybackParameters(rate.toFloat())
        speedLocked = speedHold.locked
    }

    /** A speed was picked from the menu, which takes a lock's place. */
    fun speedPicked() {
        speedHold.clear()
        speedLocked = false
    }

    /** A command from a controlling device, with the meaning it has for the desktop's mpv. */
    override fun castCommand(cmd: String, body: PlayerCommand) {
        val s = _session.value
        // What pauses or changes what plays ends a drag first.
        if (cmd !in PlayerCommand.BESIDE_SCRUB) endCastScrub()
        when (cmd) {
            "toggle" -> if (paused) resume() else pause()
            "pause" -> pause()
            "resume" -> resume()
            "seek" -> {
                val to = if (body.relative) currentPosition() + (body.seconds ?: 0.0) else body.seconds ?: 0.0
                val ms = (to.coerceAtLeast(0.0) * 1000).toLong()
                if (body.type == PlayerCommand.SCRUB) castScrub(ms) else if (!endCastScrub(ms)) player.seekTo(ms)
            }
            "volume" -> setDeviceVolume(body.value ?: 100.0)
            "speed" -> speed(body.type, body.value)
            "stop" -> {
                saveProgress(force = true)
                pause()
                _closed.value = true
            }
            "next", "watched-next" -> next()
            "prev" -> prev()
            "episode" -> body.value?.toInt()?.let(::episode)
            "skip" -> skip()
            "track" -> castTrack(body.type, body.id)
            "source" -> {
                findLinkJob?.cancel()
                findLinkJob = whenListed({ it.links.firstOrNull { l -> l.id == body.linkId } }) { play(it, currentPosition().takeIf { p -> p > 5 }) }
            }
            "sub-add" -> {
                findSubtitleJob?.cancel()
                findSubtitleJob = whenListed({ it.subtitles.firstOrNull { sub -> sub.id == body.id } }) { selectSubtitle(it) }
            }
        }
    }

    /**
     * The volume other devices see and set, 0-100: this device's media volume, so a phone's volume keys work the TV as
     * its own remote would. Devices with a fixed volume (output to an amplifier) fall back to the player's gain.
     */
    private fun deviceVolume(): Double {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return if (audio.isVolumeFixed || max <= 0) (player.volume * 100).toDouble()
        else audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100.0 / max
    }

    private fun setDeviceVolume(value: Double) {
        val v = value.coerceIn(0.0, 100.0)
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        if (audio.isVolumeFixed || max <= 0) {
            player.volume = (v / 100).toFloat()
            return
        }
        player.volume = 1f
        // Round toward the change, so small steps on a device with few volume levels still move it.
        val exact = v / 100 * max
        val index = if (v >= deviceVolume()) kotlin.math.ceil(exact) else kotlin.math.floor(exact)
        runCatching { audio.setStreamVolume(AudioManager.STREAM_MUSIC, index.toInt().coerceIn(0, max), AudioManager.FLAG_SHOW_UI) }
    }

    private fun castTrack(type: String?, id: String?) {
        val n = id?.toIntOrNull()
        when (type) {
            "audio" -> trackRefs(C.TRACK_TYPE_AUDIO).firstOrNull { it.id == n }?.let { selectAudio(it.group, it.index) }
            "sub" -> {
                val ref = trackRefs(C.TRACK_TYPE_TEXT).firstOrNull { it.id == n } ?: return subtitlesOff()
                val formatId = ref.group.getTrackFormat(ref.index).id.orEmpty()
                val sideLoaded = _session.value.subtitles.firstOrNull { formatId.contains(SUB_PREFIX + it.id) }
                if (sideLoaded != null) selectSubtitle(sideLoaded) else selectEmbedded(ref.group, ref.index)
            }
        }
    }

    /** What moving this episode to another device carries over: the link, the chosen subtitles and the position. */
    fun handoff(): PlayRequest? {
        val s = _session.value
        val item = s.item ?: return null
        return PlayRequest(
            item.details.provider, item.details.url, item.data,
            linkId = s.current?.id,
            subtitleIds = (chosen(s).asReversed().map { it.id } + chosenSubs).distinct(),
            startAt = currentPosition().takeIf { it > 5 },
        )
    }

    companion object {
        private const val SUB_PREFIX = "cs-sub-"
        /** How long a link's start waits for its subtitles once the stream is known. */
        private const val SUBTITLE_WAIT_MS = 3_000L
        /** How long the source picker waits for a downloaded copy to be listed. */
        private const val SAVED_WAIT_MS = 1_000L
        private const val CONNECTION_RETRY_MS = 3_000L
        /** The first wait for a server that doesn't answer, and the longest. */
        private val SERVER_RETRY_MS = 2_000L..15_000L
        /** A link the server doesn't know although its list is this new is a bad link, not a forgotten one. */
        private const val FORGOTTEN_AFTER_MS = 5_000L
    }
}

/**
 * Where a link starts: [at] seconds in or at the beginning, and a [live] title at its live edge, where the player goes by
 * itself. An episode's playlist can look like a live one's, so only the title says which it is.
 */
internal fun startPosition(at: Double?, live: Boolean): Long =
    if (live) C.TIME_UNSET else ((at ?: 0.0) * 1000).toLong().coerceAtLeast(0)

/** A dropped connection on a link that was playing says little about the link: it is tried again, twice, first. */
internal fun retriesConnection(errorCode: Int, played: Boolean, retries: Int): Boolean = played && retries < 2 &&
    (errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED || errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)

/** [link] as it appears in another list of the same episode's links, where ids differ. */
internal fun sameLink(links: List<LinkDto>, link: LinkDto): LinkDto? =
    links.firstOrNull { it.playable && it.source == link.source && it.name == link.name && it.quality == link.quality }

/**
 * The subtitles the viewer chose, the latest choice first: by [labels] those picked from an earlier list, then by
 * [ids] the ones picked from this one.
 */
internal fun chosenSubtitles(labels: List<String>, ids: List<String>, subtitles: List<SubtitleDto>): List<SubtitleDto> =
    (labels.mapNotNull { label -> subtitles.firstOrNull { it.lang == label } } + ids.mapNotNull { id -> subtitles.firstOrNull { it.id == id } })
        .asReversed().distinct()
