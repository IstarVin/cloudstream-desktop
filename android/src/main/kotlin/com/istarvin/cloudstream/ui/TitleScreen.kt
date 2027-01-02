package com.istarvin.cloudstream.ui

import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.compose.AsyncImage
import desktop.api.BookmarkRequest
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Progress
import desktop.api.MarksRequest
import desktop.api.ProgressRequest
import desktop.api.ProviderDto
import desktop.player.NextUp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.BulkResult
import com.istarvin.cloudstream.data.needsDownload
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha

/** "S1E3 · Name", as the web UI labels episodes. */
fun episodeTitle(e: Episode, index: Int): String {
    val num = listOfNotNull(e.season?.let { "S$it" }, e.episode?.let { "E$it" }).joinToString("")
    return listOf(num, e.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Episode ${index + 1}" }
}

/** The episode's number where a list shows it by itself, and what it is called there. */
internal fun episodeNumber(e: Episode, index: Int): Int = e.episode ?: (index + 1)

internal fun episodeName(e: Episode, index: Int): String = e.name?.takeIf { it.isNotBlank() } ?: "Episode ${episodeNumber(e, index)}"

/** The page's main action in words, and what it plays. */
internal class MainPlay(val label: String, val data: String)

/** Null where there is nothing to play. */
internal fun mainPlay(d: Details, episodes: List<Episode>, next: Episode?): MainPlay? {
    val movie = d.movieData
    return when {
        d.kind == "torrent" -> null
        movie != null && episodes.isEmpty() -> {
            val p = d.movieProgress
            MainPlay(if (resumes(p)) "Resume" else if (d.kind == "live") "Watch live" else if (p?.watched == true) "Play again" else "Play", movie)
        }
        next != null -> {
            val p = next.progress
            val label = episodeTitle(next.copy(name = null), episodes.indexOf(next))
            MainPlay(if (resumes(p)) "Resume $label" else if (p?.watched == true) "Replay $label" else "Play $label", next.data)
        }
        else -> null
    }
}

/** Far enough in to carry on from, and not finished. */
internal fun resumes(p: Progress?): Boolean = p != null && !p.watched && p.position > 30

/** What a screen reader says of how far an episode was watched. */
internal fun watchState(p: Progress?): String = if (p?.watched == true) "Watched" else if (p != null && p.position > 30) "In progress" else "Not watched"

internal fun watchedAction(watched: Boolean): String = if (watched) "Mark as unwatched" else "Mark as watched"

/** What the episode that is next up says of itself; null for the others. */
internal fun nextLabel(isNext: Boolean, p: Progress?): String? =
    if (!isNext) null else if (p?.watched == true) "Watch again" else if (p != null && p.position > 30) "Continue watching" else "Up next"

/** How much of a started episode is left. */
internal fun episodeLeft(e: Episode): String? = e.progress?.takeIf { !it.watched && it.position > 30 }?.let { remainingLabel(it.position, it.duration) }

/** How long an episode is and when it was out. */
internal fun episodeFacts(e: Episode): List<String> = listOfNotNull(
    e.runtime?.takeIf { it > 0 }?.let { "$it min" },
    e.date?.takeIf { it > 0 }?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
)

private const val EpisodesPerPage = 20

/** A text button's own padding, which keeps the focus ring off its words; the button is moved out by as much. */
private val TextInset = 12.dp

private val PlotEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)

@Composable
fun TitleScreen(
    provider: String,
    url: String,
    onTitle: (String, String) -> Unit,
    onBack: () -> Unit,
    onDownloads: () -> Unit = {},
    /** Searches every source for the name (empty when the title couldn't be loaded); without it there is no such button. */
    onSearch: ((String) -> Unit)? = null,
    /** Opens where the title's entry in TMDB can be changed, by its name; for titles made of files. */
    onMatch: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val api = context.app.api
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var details by remember(provider, url) { mutableStateOf<Load<Details>>(Load.Loading) }
    var dubChoice by rememberSaveable(provider, url) { mutableStateOf<String?>(null) }

    fun load(quiet: Boolean = false) = scope.launch {
        if (!quiet) details = Load.Loading
        details = runCatching { Load.Ok(api.details(provider, url)) }.getOrElse { if (quiet && details is Load.Ok) details else Load.Failed(it.userMessage()) }
    }
    /** Runs a write against the server, then refreshes; a failure is said out loud instead of silently doing nothing. */
    fun change(what: String, write: suspend () -> Unit) = scope.launch {
        try {
            write()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            snackbar.showSnackbar("Couldn't $what: ${e.userMessage()}")
        }
        load(quiet = true)
    }
    /** Plays here, or on the device picked with the cast button, as the web UI does. */
    fun play(d: Details, data: String) = playEpisode(context, scope, d, data) { snackbar.showSnackbar(it) }
    // Download controls follow the server's state while this page is open, and only exist when downloads are turned on.
    val downloads = context.app.downloads
    val tools by downloads.tools.collectAsState()
    val downloadsOn = tools?.enabled == true
    LaunchedEffect(Unit) { downloads.refreshTools() }
    // Only while the page is on screen, so a player in front of the app doesn't keep the stream open.
    LifecycleStartEffect(downloadsOn) {
        val release = if (downloadsOn) downloads.use(scope) else null
        onStopOrDispose { release?.invoke() }
    }
    // A snackbar action can't be reached with a remote, so the TV keeps the plain message.
    val tv = LocalTv.current
    val downloadUi = if (downloadsOn) DownloadUi(
        say = { scope.launch { snackbar.showSnackbar(it) } },
        openDownloads = onDownloads,
        sayWithView = { text ->
            scope.launch {
                snackbar.currentSnackbarData?.dismiss()
                // A duration, since with an action the default is to stay up and hold back every later message.
                val result = snackbar.showSnackbar(text, actionLabel = if (tv) null else "View", duration = SnackbarDuration.Long)
                if (result == SnackbarResult.ActionPerformed) onDownloads()
            }
        },
    ) else null
    LaunchedEffect(provider, url) { load() }
    // Back from the player: progress and watched marks changed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { if (details is Load.Ok) load(quiet = true) }

    val bar = LocalBarSpace.current
    val statusBar = LocalStatusBar.current
    Box(Modifier.fillMaxSize()) {
        when (val l = details) {
            // The remote has a Back button of its own. The skeleton, like the page, passes under the rail.
            Load.Loading -> Box(Modifier.fillMaxSize()) {
                TitlePlaceholder()
                if (!tv) BackButton(onBack, Modifier.cornerButton(statusBar))
            }
            is Load.Failed -> Box(Modifier.fillMaxSize().padding(start = LocalRailSpace.current).statusBarsPadding().padding(top = statusBar)) {
                TitleFailed(l.message, provider, url, onRetry = { load() }, onSearch = onSearch?.let { search -> { search("") } })
                if (!tv) BackButton(onBack, Modifier.cornerButton(0.dp))
            }
            is Load.Ok -> {
                val d = l.value
                // Settled once, when the page opens: marking or playing an episode must not swap the list under the viewer.
                val opened = remember(provider, url) { NextUp.defaultDub(d.episodes) }
                val dub = (dubChoice ?: opened)?.takeIf { x -> d.episodes.any { it.dub == x } } ?: NextUp.defaultDub(d.episodes)
                val episodes = d.episodes.filter { dub == null || it.dub == dub }
                TitleContent(
                    d, episodes, dub,
                    onBack = onBack,
                    onDub = { dubChoice = it },
                    onPlay = { data -> play(d, data) },
                    downloadUi = downloadUi?.takeIf { d.kind != "live" && d.downloadable },
                    onTitle = onTitle,
                    onSearch = onSearch?.let { search -> { search(d.name) } },
                    // A film or show that stands by itself as a video has no entry to change.
                    onMatch = onMatch?.takeIf { d.provider == LOCAL_SOURCE && d.type != "Others" }?.let { match -> { match(d.name) } },
                    onOpenPage = d.url.takeIf { it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true) }?.let { page ->
                        {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page.toUri())) }
                                .onFailure { scope.launch { snackbar.showSnackbar("Nothing on this device can open that page") } }
                        }
                    },
                    onBookmark = { list ->
                        change("update your library") { api.setBookmark(BookmarkRequest(d.provider, d.url, d.name, d.poster, d.type, list)) }
                    },
                    onWatched = { e ->
                        change("mark the episode") { api.saveProgress(ProgressRequest(d.provider, d.url, e.data, watched = e.progress?.watched != true)) }
                    },
                    onMarkAll = { mark ->
                        change("mark the episodes") { api.saveMarks(MarksRequest(d.provider, d.url, mark.data, mark.watched)) }
                    },
                )
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bar.bottom))
    }
}

@Composable
private fun BackButton(onBack: () -> Unit, modifier: Modifier = Modifier) {
    FilledTonalIconButton(
        onClick = onBack,
        modifier = modifier.padding(8.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Palette.bg.copy(alpha = 0.8f), contentColor = Palette.onImage),
    ) { Icon(Lucide.ArrowLeft, "Back") }
}

/** Where a touch screen's Back and cast buttons stay, below a status bar so tall: level with the middle of the header. */
private fun Modifier.cornerButton(statusBar: Dp): Modifier = offset(y = statusBar - 4.dp)

@Composable
private fun TitleFailed(message: String, provider: String, url: String, onRetry: () -> Unit, onSearch: (() -> Unit)?) {
    val offline = message == UNREACHABLE
    val onDevice = LocalOnDevice.current
    var details by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 64.dp).padding(bottom = LocalBarSpace.current.bottom),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(if (offline) Lucide.CloudOff else Lucide.CircleAlert, null, tint = Palette.danger, modifier = Modifier.size(28.dp))
        Text(
            if (!offline) "Couldn't load this title" else if (onDevice) DEVICE_NOT_ANSWERING else "Can't reach the server",
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
        )
        Text(
            // [message] is about a server somewhere else.
            if (!offline) "The source didn't answer, or the page is no longer there." else if (onDevice) "Try again in a moment." else message,
            color = Palette.muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 440.dp),
        )
        Button(shape = MaterialTheme.shapes.control, onClick = onRetry, modifier = Modifier.tvInitialFocus().tvFocusIndicator(onAccent = true)) { Text("Try again") }
        // Neither says anything while no source can be asked at all.
        if (offline) return@Column UseThisDevice()
        if (onSearch != null) OutlinedButton(shape = MaterialTheme.shapes.control, onClick = onSearch, modifier = Modifier.tvFocusIndicator()) {
            Text("Search other sources")
        }
        TextButton(
            shape = MaterialTheme.shapes.control,
            onClick = { details = !details },
            colors = ButtonDefaults.textButtonColors(contentColor = Palette.muted),
            modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator().semantics { stateDescription = if (details) "Shown" else "Hidden" },
        ) { Text("Details") }
        if (details) Text(
            "$message\n$provider · $url",
            style = MaterialTheme.typography.bodySmall, color = Palette.muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 560.dp),
        )
    }
}

/** One entry of the title page's lazy list, allowing episodes to be scrolled to by identity. */
private sealed interface Part {
    val key: String

    data object Hero : Part { override val key = "hero" }
    data object Actions : Part { override val key = "actions" }
    data object Facts : Part { override val key = "facts" }
    data object Plot : Part { override val key = "plot" }
    data object EpisodesHeader : Part { override val key = "episodes-header" }
    data object EpisodesPagination : Part { override val key = "episodes-pagination" }
    data object EpisodesEmpty : Part { override val key = "episodes-empty" }
    data object Cards : Part { override val key = "episode-cards" }
    data class Ep(val index: Int, val episode: Episode) : Part { override val key get() = "ep-$index-${episode.data}" }
    data object Cast : Part { override val key = "cast" }
    data object Related : Part { override val key = "related" }
}

// For where focus may stop on a touch screen: LocalBringIntoViewSpec.
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TitleContent(
    d: Details,
    episodes: List<Episode>,
    dub: String?,
    onBack: () -> Unit,
    onDub: (String) -> Unit,
    onPlay: (String) -> Unit,
    downloadUi: DownloadUi?,
    onTitle: (String, String) -> Unit,
    onSearch: (() -> Unit)?,
    onMatch: (() -> Unit)?,
    onOpenPage: (() -> Unit)?,
    onBookmark: (String?) -> Unit,
    onWatched: (Episode) -> Unit,
    onMarkAll: (SeasonMark) -> Unit,
) {
    // For the source's logo; the page does without it if the list can't be had.
    val api = LocalContext.current.app.api
    var source by remember(d.provider) { mutableStateOf<ProviderDto?>(null) }
    LaunchedEffect(d.provider) { source = runCatching { api.providers() }.getOrNull()?.find { it.name == d.provider } }
    // Sub first, whichever the source lists first.
    val dubs = d.episodes.mapNotNull { it.dub }.distinct().sortedByDescending { it == "Subbed" }
    val seasons = episodes.map { it.season }.distinct()
    val next = NextUp.pick(episodes)
    var season by rememberSaveable(d.provider, d.url, dub) { mutableStateOf(next?.season ?: seasons.firstOrNull()) }
    var filter by rememberSaveable(d.provider, d.url, dub) { mutableStateOf("") }
    var page by rememberSaveable(d.provider, d.url, dub, season, filter) { mutableIntStateOf(0) }
    var jumpTo by remember { mutableStateOf<String?>(null) }
    var scrollToEpisodes by remember { mutableStateOf(false) }
    // The episode "Jump to next" hands the remote's focus to, once it is on screen.
    var focusEpisode by remember { mutableStateOf<String?>(null) }
    val tv = LocalTv.current
    val coroutines = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val nothingToPlay = d.kind != "torrent" && d.movieData == null && d.episodes.isEmpty()
    val plot = remember(d.plot) { d.plot?.let { HtmlCompat.fromHtml(it, HtmlCompat.FROM_HTML_MODE_COMPACT).toString().trim() }.orEmpty() }

    val shown = remember(episodes, seasons.size, season, filter) {
        val query = filter.trim()
        episodes.withIndex().filter { (index, e) ->
            (seasons.size <= 1 || e.season == season) &&
                (query.isBlank() || episodeTitle(e, index).contains(query, ignoreCase = true) || episodeName(e, index).contains(query, ignoreCase = true) || e.episode?.toString() == query)
        }
    }
    val pageCount = ((shown.size + EpisodesPerPage - 1) / EpisodesPerPage).coerceAtLeast(1)
    val currentPage = page.coerceIn(0, pageCount - 1)
    val pageEpisodes = shown.drop(currentPage * EpisodesPerPage).take(EpisodesPerPage)
    LaunchedEffect(jumpTo, shown) {
        val target = jumpTo ?: return@LaunchedEffect
        val index = shown.indexOfFirst { it.value.data == target }
        if (index >= 0) page = index / EpisodesPerPage
    }
    // Pass these on as lambdas, never as `::changePage`: two references to a local function are equal whatever they capture,
    // so a control that stays through a change of season would keep turning the pages of the last one.
    fun changePage(value: Int) {
        jumpTo = null
        page = value.coerceIn(0, pageCount - 1)
        scrollToEpisodes = true
    }
    val hasEpisodes = !nothingToPlay && (episodes.isNotEmpty() || dubs.size > 1 || d.kind in listOf("series", "anime"))
    // By the whole season, so that a search never turns cards into the list.
    val inSeason = if (seasons.size <= 1) episodes else episodes.filter { it.season == season }
    val cards = showsCards(inSeason)
    // Opens with the next episode at its start, and then stays where it is put: marking or playing must not move it.
    val nextCard = inSeason.indexOfFirst { it.data == next?.data }.coerceAtLeast(0)
    val cardRow = rememberSaveable(d.provider, d.url, dub, season, saver = LazyListState.Saver) {
        LazyListState(if (filter.isBlank()) nextCard else 0)
    }
    /** A search shows its matches from the first, and clearing it goes back to the next episode. */
    fun find(value: String) {
        if (value == filter) return
        if (value.isNotBlank() || filter.isNotBlank()) cardRow.requestScrollToItem(if (value.isBlank()) nextCard else 0)
        filter = value
    }

    // The backdrop, and a touch screen's own: the header over it, and what "…" opens.
    val art = remember(d.background, d.poster, d.logo) { TitleArt() }
    var actionsOpen by rememberSaveable(d.provider, d.url) { mutableStateOf(false) }
    val actionsPress = remember { PressInside() }
    val statusBar = LocalStatusBar.current
    val density = LocalDensity.current
    // Where the navigation is at the bottom, a header takes its place at the top.
    val narrow = !tv && LocalWindowInfo.current.containerSize.width < with(density) { 600.dp.roundToPx() }
    val headerHeight = statusBar + if (narrow) 56.dp else 0.dp
    val headerPx = with(density) { headerHeight.roundToPx() }
    val scrolledPast by remember(art, headerPx) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > (art.title?.bottom ?: Float.MAX_VALUE) - headerPx }
    }

    // There the logo or name jumps into the header as the page scrolls, unless the system's animations are off.
    val flies = narrow && !rememberReducedMotion() && art.canFly(d)
    val scrolled = { if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else Int.MAX_VALUE }

    val summary = buildList {
        add(Part.Hero)
        add(Part.Actions)
        add(Part.Facts)
        if (plot.isNotBlank()) add(Part.Plot)
    }
    val episodeParts = buildList {
        if (hasEpisodes) {
            add(Part.EpisodesHeader)
            if (!cards) pageEpisodes.forEach { (i, e) -> add(Part.Ep(i, e)) }
            else if (shown.isNotEmpty()) add(Part.Cards)
            if (shown.isEmpty()) add(Part.EpisodesEmpty)
            if (pageCount > 1) add(Part.EpisodesPagination)
        }
    }
    val cast = if (d.actors.isNotEmpty()) listOf(Part.Cast) else emptyList()
    val related = if (d.recommendations.isNotEmpty()) listOf(Part.Related) else emptyList()

    @Composable
    fun Render(part: Part) {
        when (part) {
            Part.Hero -> TitleHero(d, art, away = { flies && art.jump.value > 0f }) {
                if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 0
            }
            Part.Actions -> if (tv) TvTitleActions(
                d, episodes, next, onPlay, onBookmark, downloadUi, onSearch, onMatch,
                // Nothing above takes the remote's focus, so coming up here shows the top of the page again.
                Modifier.onFocusChanged { if (it.hasFocus) coroutines.launch { listState.animateScrollToItem(0) } },
            ) else TitleActions(
                d, episodes, next, actionsOpen, { actionsOpen = it }, actionsPress, onPlay, onBookmark, downloadUi, onSearch, onMatch, onOpenPage,
            )
            Part.Facts -> TitleFacts(d, source)
            Part.Cards -> EpisodeCards(shown, cardRow, d, next?.data, downloadUi, focusEpisode, { focusEpisode = null }, onPlay, onWatched)
            Part.Plot -> Overview(plot, d.provider + d.url)
            Part.EpisodesHeader -> EpisodesHeader(
                d, dubs, dub, seasons, season, filter, episodes, inSeason, matches = shown.size, page = currentPage, downloadUi,
                cards = cards,
                wide = !narrow,
                // Nothing to jump to while the next episode is still the first one.
                canJump = episodes.size > 12 && episodes.indexOf(next) > 0,
                onDub = onDub,
                onMarkAll = onMarkAll,
                onSeason = { season = it },
                onFilter = { find(it) },
                onPage = { changePage(it) },
                onJump = {
                    next?.let { n ->
                        filter = ""
                        if (seasons.size > 1) season = n.season
                        jumpTo = n.data
                    }
                },
            )
            Part.EpisodesPagination -> Row(
                Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Page ${currentPage + 1} of $pageCount", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                EpisodeRange(currentPage, shown.size, { changePage(it) })
            }
            Part.EpisodesEmpty -> EmptyState(
                Lucide.Search,
                if (filter.isNotBlank()) "No matching episodes" else "No episodes available",
                if (filter.isNotBlank()) "Try another episode number or name." else "This source hasn't listed any episodes for this selection yet.",
                actionLabel = if (filter.isNotBlank()) "Clear search" else null,
                onAction = if (filter.isNotBlank()) ({ find("") }) else null,
            )
            is Part.Ep -> EpisodeRow(
                part.episode, part.index, d, isNext = part.episode.data == next?.data, downloadUi = downloadUi,
                takeFocus = part.episode.data == focusEpisode, onFocusTaken = { focusEpisode = null },
                onPlay = { onPlay(part.episode.data) }, onWatched = { onWatched(part.episode) },
            )
            Part.Cast -> TitleCast(d.actors)
            Part.Related -> {
                val recommended: LazyListScope.() -> Unit = {
                    items(d.recommendations.distinctBy { it.provider to it.url }, key = { it.provider + it.url }) { r ->
                        Poster(r.name, r.poster, Modifier.tvRemembersFocus("rec-${r.provider} ${r.url}"), headers = r.posterHeaders, quality = r.quality, savedIn = savedList(r.provider, r.url), onClick = { onTitle(r.provider, r.url) })
                    }
                }
                Column(Modifier.padding(top = 9.dp)) {
                    ShelfHeading { SectionTitle("More like this") }
                    Shelf(content = recommended)
                }
            }
        }
    }

    @Composable
    fun Pane(parts: List<Part>, state: LazyListState, modifier: Modifier) {
        // The picture may be under a wide window's navigation; an episode that is jumped to may not.
        val clear = with(LocalDensity.current) { maxOf(headerHeight, statusBar + LocalBarSpace.current.top).roundToPx() }
        // Wait for the requested episode's season and page before scrolling.
        LaunchedEffect(jumpTo, scrollToEpisodes, parts) {
            val target = jumpTo
            val index = when {
                // A card is found by scrolling its row, which the header stands above.
                target != null && cards -> parts.indexOf(Part.EpisodesHeader)
                target != null -> parts.indexOfFirst { it is Part.Ep && it.episode.data == target }
                scrollToEpisodes -> parts.indexOf(Part.EpisodesHeader)
                else -> return@LaunchedEffect
            }
            if (index >= 0) {
                state.animateScrollToItem(index, scrollOffset = -clear)
                val card = if (cards) shown.indexOfFirst { it.value.data == target } else -1
                if (card >= 0) cardRow.animateScrollToItem(card)
                if (tv) focusEpisode = target
                jumpTo = null
                scrollToEpisodes = false
            }
        }
        // Nor may what a keyboard moves to on a touch screen. Only the page's own list: the rows in it scroll as they did.
        val bringIntoView = LocalBringIntoViewSpec.current
        val pageBringIntoView = remember(bringIntoView, clear, tv) { if (tv) bringIntoView else belowTop(bringIntoView, clear.toFloat()) }
        val bottom = 32.dp + LocalBarSpace.current.bottom
        CompositionLocalProvider(LocalBringIntoViewSpec provides pageBringIntoView) {
            LazyColumn(modifier, state = state, contentPadding = PaddingValues(start = LocalRailSpace.current, bottom = bottom)) {
                items(parts, key = { it.key }) { part ->
                    CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoView) { Render(part) }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().then(if (tv) Modifier else Modifier.onPressElsewhere(actionsPress) { actionsOpen = false })) {
        val glow = rememberGlowBackdrop()
        // Once the backdrop is there, so that it isn't fetched twice. Far down the page there is none to wait for.
        val ready by remember(art) { derivedStateOf { art.loaded || listState.firstVisibleItemIndex > 0 } }
        val pictures = remember(d, art.failed, ready) { if (ready) listOfNotNull(d.background, d.poster).filter { it.isNotBlank() }.drop(art.failed) else emptyList() }
        Glow(rememberGlow(pictures, d.posterHeaders), glow)
        Pane(summary + episodeParts + cast + related, listState, Modifier.fillMaxSize())
        if (!tv) {
            TitleHeader(d, art, scrolledPast, bar = narrow, flies, scrolled, glow, Modifier.align(Alignment.TopCenter))
            // They stay put over the page and its header.
            BackButton(onBack, Modifier.align(Alignment.TopStart).cornerButton(statusBar))
            CastButton(Modifier.align(Alignment.TopEnd).cornerButton(statusBar), overImage = true)
        }
    }
}

/** Room for the chevron under an open plot, whose last line it would otherwise cover. */
private val ChevronRoom = 28.dp

/** The plot as the web title page shows it: a few lines fading out under a chevron, opened and closed by pressing it. */
@Composable
private fun Overview(plot: String, identity: String) {
    var expanded by rememberSaveable(identity) { mutableStateOf(false) }
    var text by remember(plot) { mutableStateOf<TextLayoutResult?>(null) }
    val tv = LocalTv.current
    val previewLines = 3
    val overflowing = (text?.lineCount ?: 0) > previewLines
    val open by animateFloatAsState(if (expanded) 1f else 0f, tween(360, easing = PlotEasing), label = "plot")
    val body = MaterialTheme.typography.bodyMedium
    // On TV the focus ring stands around the whole plot, clear of its words.
    val inset = if (tv) TextInset else 0.dp
    Box(
        Modifier.padding(horizontal = Gutter).padding(top = 12.dp - inset / 2, bottom = 8.dp).offset(x = -inset).widthIn(max = 640.dp + inset * 2)
            .then(
                if (!overflowing) Modifier else Modifier
                    .tvFocusIndicator()
                    // No ripple: a block of text flashing white says nothing the opening doesn't.
                    .clickable(
                        interactionSource = null, indication = null,
                        onClickLabel = if (expanded) "Collapse description" else "Expand description", role = Role.Button,
                    ) { expanded = !expanded }
                    .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" },
            )
            .padding(horizontal = inset, vertical = inset / 2),
    ) {
        Text(
            plot,
            style = if (tv) body.copy(fontSize = 15.sp, lineHeight = 24.sp) else body.copy(lineHeight = 22.sp),
            color = Palette.muted,
            onTextLayout = { text = it },
            modifier = Modifier
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val room = if (overflowing) (ChevronRoom.toPx() * open).roundToInt() else 0
                    layout(placeable.width, placeable.height + room) { placeable.place(0, 0) }
                }
                // Its own layer, so the fade takes away the text and not the page behind it.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val result = text
                    if (result != null && result.lineCount > previewLines && open < 1f) {
                        val fade = (result.getLineBottom(0) - result.getLineTop(0)) * 1.5f
                        val top = size.height - fade * (1f - open)
                        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), top, top + fade), blendMode = BlendMode.DstIn)
                    }
                }
                .clipToBounds()
                .layout { measurable, constraints ->
                    val placeable = measurable.measure(constraints)
                    val result = text
                    val height = if (result != null && result.lineCount > previewLines) {
                        lerp(result.getLineBottom(previewLines - 1).roundToInt(), placeable.height, open)
                    } else placeable.height
                    layout(placeable.width, height) { placeable.place(0, 0) }
                },
        )
        if (overflowing) PlotChevron({ open }, Modifier.align(Alignment.BottomCenter))
    }
}

/** Lucide's chevron-down, which flattens into a line and bends up as [open] goes from 0 to 1, at an even stroke. */
@Composable
private fun PlotChevron(open: () -> Float, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val unit = size.width / 24f
        val bend = 3f * (1f - 2f * open())
        val path = Path().apply {
            moveTo(6f * unit, (12f - bend) * unit)
            lineTo(12f * unit, (12f + bend) * unit)
            lineTo(18f * unit, (12f - bend) * unit)
        }
        drawPath(path, Palette.muted, style = Stroke(2f * unit, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** How far into what Play would carry on, and how much is left of it. */
@Composable
internal fun ResumeLine(progress: Progress, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        if (progress.duration > 0) LinearProgressIndicator(
            progress = { (progress.position / progress.duration).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier.weight(1f).height(4.dp),
            trackColor = Palette.surface3,
            drawStopIndicator = {},
        )
        Text(remainingLabel(progress.position, progress.duration) ?: "At ${formatTime(progress.position)}", style = MaterialTheme.typography.bodySmall, color = Palette.muted)
    }
}

/** What a season calls itself. */
internal fun seasonName(d: Details, season: Int?): String =
    d.seasons.firstOrNull { it.season == season }?.let { it.name ?: "Season ${it.displaySeason ?: season}" } ?: season?.let { "Season $it" } ?: "Other"

/**
 * The heading with the count under it and the buttons beside it, then one line with the season, the search and the range
 * of episodes. A phone keeps the search behind a button, and its field takes that line, so that the list doesn't move.
 */
@Composable
private fun EpisodesHeader(
    d: Details,
    dubs: List<String>,
    dub: String?,
    seasons: List<Int?>,
    season: Int?,
    filter: String,
    episodes: List<Episode>,
    inSeason: List<Episode>,
    /** How many episodes of the season the search leaves; all of them without one. */
    matches: Int,
    page: Int,
    downloadUi: DownloadUi?,
    cards: Boolean,
    wide: Boolean,
    canJump: Boolean,
    onDub: (String) -> Unit,
    onMarkAll: (SeasonMark) -> Unit,
    onSeason: (Int?) -> Unit,
    onFilter: (String) -> Unit,
    onPage: (Int) -> Unit,
    onJump: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val tv = LocalTv.current
    val canFind = episodes.size > 20
    var opened by rememberSaveable(d.provider, d.url) { mutableStateOf(false) }
    val searching = canFind && !wide && (opened || filter.isNotEmpty())
    val field = remember { FocusRequester() }
    // Set by the search button, so that a phone goes straight to typing.
    var typing by remember { mutableStateOf(false) }
    LaunchedEffect(searching, typing) {
        if (searching && typing) {
            withFrameNanos { }
            field.requestFocus()
            typing = false
        }
    }
    fun jump() {
        if (!tv) focus.clearFocus()
        keyboard?.hide()
        opened = false
        onJump()
    }

    val versions: @Composable () -> Unit = {
        val selected = remember { FocusRequester() }
        SegmentedControl(
            dubs.map {
                Segment<String?>(
                    it, when (it) { "Dubbed" -> "Dub"; "Subbed" -> "Sub"; else -> it },
                    if (it == "Dubbed") Lucide.Volume2 else Lucide.Captions,
                )
            },
            dub, { it?.let(onDub) }, selected,
        )
    }
    val search: @Composable (Modifier) -> Unit = { modifier ->
        val hint = if (seasons.size > 1) "Search ${seasonName(d, season)}" else "Find by name or number"
        RemoteTextField(
            filter, onFilter,
            placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Lucide.Search, null, tint = Palette.onGlass) },
            // A phone's button beside the heading closes and clears, and a remote can't reach a button in the field.
            trailingIcon = if (tv || !wide || filter.isEmpty()) null else ({
                IconButton(onClick = { onFilter("") }) { Icon(Lucide.X, "Clear episode search") }
            }),
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = ClearGlass,
                unfocusedContainerColor = ClearGlass,
                focusedPlaceholderColor = Palette.onGlass,
                unfocusedPlaceholderColor = Palette.onGlass,
                unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = Palette.accent,
            ),
            modifier = modifier.litEdge(MaterialTheme.shapes.control).focusRequester(field).semantics { contentDescription = "Find an episode" },
            // Beside the season and the range, and as high. On touch it keeps the height of a field.
            compact = tv,
        )
    }

    Column(Modifier.padding(horizontal = Gutter).padding(top = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(if (tv) Modifier.padding(end = 16.dp) else Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionTitle("Episodes")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    val watched = inSeason.count { it.progress?.watched == true }
                    val hint = when {
                        // The only way to them there: a remote reaches no button on a card, and a list's don't offer the sources.
                        tv -> "hold OK for options".takeIf { cards || downloadUi != null }
                        else -> "hold one for options".takeIf { episodes.none { it.progress?.watched == true } }
                    }
                    val finding = filter.isNotBlank()
                    Text(
                        if (finding) "$matches matching ${if (matches == 1) "episode" else "episodes"}"
                        else listOfNotNull(
                            if (watched > 0) "$watched of ${inSeason.size} watched" else "${inSeason.size} ${if (inSeason.size == 1) "episode" else "episodes"}",
                            hint.takeIf { inSeason.isNotEmpty() },
                        ).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                        modifier = if (finding) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
                    )
                    // Its touch target is taller than its line. A remote gets it as a button, beside the others.
                    if (canJump && !tv) Row(
                        Modifier.clip(MaterialTheme.shapes.extraSmall).clickable(role = Role.Button) { jump() },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("Jump to next", style = MaterialTheme.typography.bodySmall, color = Palette.accent, fontWeight = FontWeight.SemiBold)
                        Icon(Lucide.ArrowRight, null, Modifier.size(14.dp), tint = Palette.accent)
                    }
                }
            }
            // On TV they follow the heading rather than stand at the far edge, where a remote going down would miss them.
            Row(
                if (tv) Modifier.weight(1f).horizontalScroll(rememberScrollState()) else if (wide) Modifier else Modifier.offset(x = CardInset),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (wide) 8.dp else 0.dp),
            ) {
                if (tv && dubs.size > 1) versions()
                if (tv && canJump) HeaderButton(Lucide.ArrowRight, "Jump to next", words = true, onClick = { jump() })
                if (canFind && !wide) HeaderButton(if (searching) Lucide.X else Lucide.Search, if (searching) "Close episode search" else "Find an episode") {
                    if (searching) {
                        opened = false
                        onFilter("")
                        focus.clearFocus()
                        keyboard?.hide()
                    } else {
                        opened = true
                        typing = true
                    }
                }
                if (downloadUi != null) DownloadSeason(d, inSeason, seasons.size > 1, words = wide, downloadUi)
                MarkSeason(inSeason, seasons.size > 1, words = wide, onMarkAll)
                if (wide && !tv && dubs.size > 1) versions()
            }
        }
        if (!wide && dubs.size > 1) versions()
        val pages = matches > EpisodesPerPage
        val fieldHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }.plus(32.dp).coerceAtLeast(56.dp)
        if (searching) search(Modifier.fillMaxWidth())
        else if (seasons.size > 1 || canFind || pages) Row(
            // As tall as the field, which stands in its place on a phone: a line of text between Material's paddings of 16.
            Modifier.fillMaxWidth().heightIn(min = if (canFind && !tv) fieldHeight else 48.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (wide) 12.dp else 8.dp),
        ) {
            if (seasons.size > 1) Box(if (wide) Modifier.widthIn(max = 260.dp) else Modifier.weight(1f)) {
                SeasonPicker(seasons.map { it to seasonName(d, it) }, season, onSeason)
            }
            if (wide) Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                if (canFind) search(Modifier.weight(1f, fill = false).widthIn(max = 360.dp).fillMaxWidth())
                if (canFind && tv && filter.isNotEmpty()) HeaderButton(Lucide.X, "Clear", words = true) {
                    // The button goes with the search, and the focus would go with it.
                    field.requestFocus()
                    onFilter("")
                }
            }
            if (pages) EpisodeRange(page, matches, onPage)
        }
    }
}

/** The season on screen, and the others behind it. */
@Composable
internal fun SeasonPicker(seasons: List<Pair<Int?, String>>, season: Int?, onSeason: (Int?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        Row(
            Modifier.heightIn(min = 48.dp).tvFocusIndicator().clearGlass(MaterialTheme.shapes.control)
                .clickable(onClickLabel = "Choose season", role = Role.DropdownList) { choosing = true }
                .padding(start = 16.dp, end = 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                seasons.firstOrNull { it.first == season }?.second.orEmpty(),
                Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Icon(Lucide.ChevronDown, null, Modifier.size(18.dp), tint = Palette.onGlass)
        }
        ChoiceMenu(choosing, { choosing = false }, seasons.map { it.second }, seasons.indexOfFirst { it.first == season }, "Current season") { onSeason(seasons[it].first) }
    }
}

/** A menu of [choices] that opens at the one that is [chosen]. */
@Composable
private fun ChoiceMenu(expanded: Boolean, onDismiss: () -> Unit, choices: List<String>, chosen: Int, chosenName: String, onChoose: (Int) -> Unit) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(expanded, chosen) {
        if (expanded) scroll.scrollTo(with(density) { (48.dp * chosen.coerceAtLeast(0)).roundToPx() })
    }
    AppMenu(expanded, onDismiss, Modifier.heightIn(max = 320.dp), scrollState = scroll) {
        choices.forEachIndexed { i, name ->
            AppMenuItem(name, onClick = { onDismiss(); onChoose(i) }, selected = i == chosen, selectedName = chosenName)
        }
    }
}

/** An action above the episodes, with its name in [words] where the icon alone wouldn't say what it does. */
@Composable
private fun HeaderButton(
    icon: ImageVector, label: String, description: String = label, tint: Color = Palette.muted, words: Boolean = LocalTv.current,
    off: Boolean = false, onClick: () -> Unit,
) {
    // Off, it still holds the remote's focus, which would otherwise jump away as the last episode is queued.
    val enabled = LocalTv.current || !off
    val color = if (off) tint.copy(alpha = 0.5f) else tint
    if (words) TextButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()
            .then(if (description != label) Modifier.semantics { contentDescription = description } else Modifier),
        shape = MaterialTheme.shapes.control,
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = color, disabledContentColor = color),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = color)
        Text(label, Modifier.padding(start = 8.dp), maxLines = 1)
    } else IconButton(onClick = onClick, enabled = enabled) { Icon(icon, description, Modifier.size(EpisodeIconSize), tint = color) }
}

/** Which of [total] episodes are on screen. One control: the arrows step through the ranges that the middle picks from. */
@Composable
private fun EpisodeRange(page: Int, total: Int, onPage: (Int) -> Unit) {
    val tv = LocalTv.current
    val ranges = (0 until total step EpisodesPerPage).map { "${it + 1}–${minOf(it + EpisodesPerPage, total)}" }
    var choosing by remember(ranges.size) { mutableStateOf(false) }

    @Composable
    fun Step(icon: ImageVector, name: String, to: Int) {
        val on = to in ranges.indices
        // Off, it still holds the remote's focus, which would otherwise jump away at the last page.
        IconButton(onClick = { if (on) onPage(to) }, enabled = tv || on, modifier = Modifier.tvFocusIndicator(CircleShape)) {
            Icon(icon, name, Modifier.size(20.dp), tint = if (on) Palette.text else Palette.muted.copy(alpha = 0.5f))
        }
    }
    Row(Modifier.clearGlass(MaterialTheme.shapes.control), verticalAlignment = Alignment.CenterVertically) {
        Step(Lucide.ChevronLeft, "Previous episodes", page - 1)
        Box {
            Row(
                Modifier.heightIn(min = 48.dp).tvFocusIndicator().clip(MaterialTheme.shapes.control)
                    .clickable(onClickLabel = "Choose episodes", role = Role.DropdownList) { choosing = true }
                    .semantics { stateDescription = "Page ${page + 1} of ${ranges.size}" }
                    .padding(horizontal = if (tv) 12.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(ranges.getOrElse(page) { "" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                Icon(Lucide.ChevronDown, null, Modifier.size(16.dp), tint = Palette.onGlass)
            }
            ChoiceMenu(choosing, { choosing = false }, ranges, page, "Current episodes", onPage)
        }
        Step(Lucide.ChevronRight, "Next episodes", page + 1)
    }
}

private val EpisodeRowShape = RoundedCornerShape(14.dp)

/** How far inside its fill an episode's content sits. The fill reaches past the gutter, so the content still lines up with the headings. */
private val EpisodeRowInset = 12.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeRow(
    e: Episode,
    index: Int,
    d: Details,
    isNext: Boolean,
    downloadUi: DownloadUi?,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onPlay: () -> Unit,
    onWatched: () -> Unit,
) {
    val tv = LocalTv.current
    val p = e.progress
    val watched = p?.watched == true
    val title = episodeTitle(e, index)
    val meta = (episodeFacts(e) + listOfNotNull(episodeLeft(e))).joinToString(" · ")
    val next = nextLabel(isNext, p)
    val fontScale = LocalDensity.current.fontScale
    val download = downloadUi?.let { rememberDownloadControl(d.provider, d.url, e.data, "${d.name} · $title", it) }
    val cover = e.poster?.takeIf { it.isNotBlank() }
    val number = episodeNumber(e, index).toString()
    // Where the download button takes the only place beside the row, the row itself says it was watched.
    val tick = watched && !tv && download != null
    val played = p?.takeIf { !it.watched && it.duration > 0 }?.let { (it.position / it.duration).toFloat().coerceIn(0f, 1f) }
    var options by remember { mutableStateOf(false) }
    // On a TV both buttons are beside the row, so only the sources are left to offer.
    val more = !tv || download != null
    val focus = remember { FocusRequester() }
    if (takeFocus) LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
        onFocusTaken()
    }
    val watchedButton: @Composable () -> Unit = {
        IconButton(onClick = onWatched, modifier = Modifier.semantics { stateDescription = if (watched) "Watched" else "Not watched" }.tvFocusIndicator()) {
            if (watched) Icon(Lucide.Watched, "Mark $title unwatched", Modifier.size(EpisodeIconSize), tint = Palette.good)
            else Icon(Lucide.Check, "Mark $title watched", Modifier.size(EpisodeIconSize), tint = Palette.muted)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Gutter - EpisodeRowInset, vertical = 4.dp)) {
        val thumbnailWidth = if (maxWidth < 374.dp || fontScale > 1.2f) 88.dp else 112.dp
        // The row plays; what else it offers sits beside that, not inside it, so a remote can reach each. The next one is lit
        // rather than filled with a surface colour, which would cover the glow and show as a dark band.
        Row(
            Modifier.fillMaxWidth().clip(EpisodeRowShape).background(if (isNext) ChosenFill else Color.Transparent)
                // The fill goes further out than the buttons, which stay under the one beside the heading.
                .padding(end = EpisodeRowInset - CardInset),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).focusRequester(focus).tvRemembersFocus("ep-${e.data}").clip(EpisodeRowShape)
                    .tvFocusIndicator(EpisodeRowShape)
                    .combinedClickable(
                        role = Role.Button, onClickLabel = "Play $title", onClick = onPlay,
                        onLongClickLabel = if (more) "More options" else null, onLongClick = if (more) ({ options = true }) else null,
                    )
                    .semantics {
                        stateDescription = watchState(p)
                        if (!tv) customActions = listOfNotNull(
                            CustomAccessibilityAction("Play") { onPlay(); true },
                            CustomAccessibilityAction(watchedAction(watched)) { onWatched(); true },
                            download?.takeIf { it.enabled }?.let { c -> CustomAccessibilityAction(c.action) { c.click(); true } },
                            download?.choose?.let { choose -> CustomAccessibilityAction(CHOOSE_SOURCE) { choose(); true } },
                        )
                    }
                    .padding(start = EpisodeRowInset, top = 12.dp, bottom = 12.dp),
                verticalAlignment = if (cover != null) Alignment.Top else Alignment.CenterVertically,
            ) {
                // Without a cover the number stands where it would be.
                if (cover == null) Text(
                    number, Modifier.widthIn(min = 40.dp).alpha(if (watched) 0.65f else 1f).clearAndSetSemantics { },
                    style = MaterialTheme.typography.titleLarge, color = if (isNext) Palette.accent else Palette.muted,
                    textAlign = TextAlign.Center, maxLines = 1,
                )
                // Only the episode's own cover: the show's picture on every row tells none of them apart.
                if (cover != null) Box(Modifier.width(thumbnailWidth).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small).background(Palette.surface)) {
                    AsyncImage(imageRequest(cover, d.posterHeaders), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.align(Alignment.Center).size(28.dp).background(Palette.scrim, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Lucide.PlayFilled, null, tint = Palette.onImage, modifier = Modifier.size(20.dp))
                    }
                    if (tick) {
                        Icon(Lucide.Watched, null, Modifier.align(Alignment.TopEnd).padding(4.dp).background(Palette.scrim, CircleShape).size(18.dp), tint = Palette.good)
                    }
                    Text(
                        number, Modifier.align(Alignment.BottomStart).padding(6.dp).background(Palette.scrim, RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 1.dp).clearAndSetSemantics { },
                        style = MaterialTheme.typography.labelSmall, color = Palette.onImage,
                    )
                    if (played != null) ProgressLine(played, Color.Black.copy(alpha = 0.5f), Modifier.align(Alignment.BottomStart))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(episodeName(e, index), Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (watched) Palette.muted else Palette.text)
                        if (tick && cover == null) Icon(Lucide.Watched, null, Modifier.size(16.dp), tint = Palette.good)
                    }
                    // One line with the rest, so the row keeps its height when "Up next" moves on.
                    if (next != null || meta.isNotEmpty()) Text(
                        buildAnnotatedString {
                            if (next != null) withStyle(SpanStyle(color = Palette.accent, fontWeight = FontWeight.SemiBold)) { append(next) }
                            if (next != null && meta.isNotEmpty()) append(" · ")
                            append(meta)
                        },
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2,
                    )
                    e.description?.takeIf { it.isNotBlank() }?.let {
                        Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    if (cover == null && played != null) ProgressLine(played, Palette.accentSoft, Modifier.padding(top = 4.dp))
                }
            }
            // A phone has room for one button; the rest is behind a long press.
            if (download != null) DownloadButton(download, title)
            if (tv || download == null) watchedButton()
        }
    }
    if (options) EpisodeOptions(e, index, d, isNext, download, onPlay, onWatched) { options = false }
}

/** What a long press on an episode shows: all there is to know of it, above what can be done with it. */
@Composable
internal fun EpisodeOptions(
    e: Episode, index: Int, d: Details, isNext: Boolean, download: DownloadControl?, onPlay: () -> Unit, onWatched: () -> Unit, onDismiss: () -> Unit,
) {
    val watched = e.progress?.watched == true
    AdaptiveSheet(onDismissRequest = onDismiss) {
        // Too low to keep the actions in view beside a readable part of the details: all of it scrolls.
        val short = windowHeight() < 340.dp
        // A low window, such as a phone on its side, or a TV's dialog has no height to spare for the picture.
        val picture = !LocalTv.current && windowHeight() >= 600.dp
        val edge = Modifier.padding(horizontal = 16.dp)
        Column(
            (if (short) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(top = if (LocalTv.current) 16.dp else 0.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            EpisodeDetails(e, index, d, isNext, picture, (if (short) Modifier else Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())).then(edge))
            SettingsGroup(edge) {
                row { ActionRow("Play", icon = Lucide.PlayFilled) { onDismiss(); onPlay() } }
                row { ActionRow(watchedAction(watched), icon = if (watched) Lucide.Watched else Lucide.Check) { onDismiss(); onWatched() } }
                if (download != null) row {
                    ActionRow(
                        download.action, icon = if (download.downloaded) Lucide.Trash2 else Lucide.Download, help = if (download.enabled) null else download.description, enabled = download.enabled,
                    ) { onDismiss(); download.click() }
                }
                download?.choose?.let { choose -> row { ActionRow(CHOOSE_SOURCE, icon = Lucide.Layers) { onDismiss(); choose() } } }
            }
        }
    }
}

/** The episode's picture, name, facts and plot, none of them cut short except on a TV, where a remote can't scroll to the rest. */
@Composable
private fun EpisodeDetails(e: Episode, index: Int, d: Details, isNext: Boolean, picture: Boolean, modifier: Modifier) {
    val tv = LocalTv.current
    val p = e.progress
    val meta = (listOfNotNull("Watched".takeIf { p?.watched == true }, episodeLeft(e)) + episodeFacts(e)).joinToString(" · ")
    val next = nextLabel(isNext, p)
    val played = p?.takeIf { !it.watched && it.duration > 0 && it.position > 0 }?.let { (it.position / it.duration).toFloat().coerceIn(0f, 1f) }
    // One that doesn't load leaves no hole.
    val cover = e.poster?.takeIf { picture && it.isNotBlank() }
    var failed by remember(cover) { mutableStateOf(false) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (cover != null && !failed) Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 356.dp).fillMaxWidth().aspectRatio(16f / 9f).clip(MaterialTheme.shapes.medium).background(SheetFill)) {
            AsyncImage(imageRequest(cover, d.posterHeaders), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onError = { failed = true })
        }
        Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(episodeTitle(e, index), style = MaterialTheme.typography.titleMedium)
            if (next != null || meta.isNotEmpty()) Text(
                buildAnnotatedString {
                    if (next != null) withStyle(SpanStyle(color = Palette.accent, fontWeight = FontWeight.SemiBold)) { append(next) }
                    if (next != null && meta.isNotEmpty()) append(" · ")
                    append(meta)
                },
                style = MaterialTheme.typography.bodySmall, color = Palette.muted,
            )
            if (played != null) ProgressLine(played, Palette.accentSoft, Modifier.clip(CircleShape))
            e.description?.takeIf { it.isNotBlank() }?.let {
                Text(it.trim(), style = MaterialTheme.typography.bodyMedium, color = Palette.muted, maxLines = if (tv) 6 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** How far into an episode the person got. */
@Composable
private fun ProgressLine(played: Float, track: Color, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(3.dp).background(track)) {
        Box(Modifier.fillMaxWidth(played).height(3.dp).background(Palette.accent))
    }
}

/** What to say once [Downloads.startMany] has ended; null when it had nothing to do. */
internal fun BulkResult.summary(onDevice: Boolean): String? = when {
    error != null -> if (queued > 0) "Queued $queued of $wanted before it failed: ${error.userMessage()}" else error.userMessage()
    // Paused, stopped, or the app moved to another server.
    queued < wanted -> "Queued $queued of $wanted episodes before stopping"
    queued > 0 -> "Queued $queued episode${if (queued == 1) "" else "s"} to download" + if (onDevice) "" else " on the server"
    else -> null
}

/** The episodes of a season to mark, and which way. */
internal data class SeasonMark(val data: List<String>, val watched: Boolean)

/**
 * What "Mark season watched" does: the episodes that have aired and aren't watched yet, or, with none left, takes the
 * marks back. Null when there is nothing to mark, as in a season that hasn't aired.
 */
internal fun seasonMark(season: List<Episode>, now: Long = System.currentTimeMillis()): SeasonMark? {
    val left = season.filter { it.progress?.watched != true && (it.date ?: 0) <= now }
    val marked = left.ifEmpty { season.filter { it.progress?.watched == true } }
    return if (marked.isEmpty()) null else SeasonMark(marked.map { it.data }, left.isNotEmpty())
}

/** "Mark season watched" / "Mark all watched", and back once it all is. */
@Composable
private fun MarkSeason(inSeason: List<Episode>, multipleSeasons: Boolean, words: Boolean, onMark: (SeasonMark) -> Unit) {
    val mark = seasonMark(inSeason) ?: return
    val state = if (mark.watched) "watched" else "unwatched"
    var asked by remember { mutableStateOf<SeasonMark?>(null) }
    val label = "Mark ${if (multipleSeasons) "season" else "all"} $state"
    HeaderButton(if (mark.watched) Lucide.CheckCheck else Lucide.Watched, label, words = words) { asked = mark }
    asked?.let { a ->
        val to = if (a.watched) "watched" else "unwatched"
        val count = "${a.data.size} ${if (a.data.size == 1) "episode" else "episodes"}"
        val what = if (multipleSeasons) "this season" else "this title"
        // Cancel has the remote's focus: pressing OK again, or holding it, must never change a whole season.
        val cancel = remember { FocusRequester() }
        AppDialog(
            { asked = null }, "Mark $count as $to?",
            answer = DialogButton("Mark as $to", { asked = null; onMark(a) }),
            dismiss = DialogButton("Cancel", { asked = null }, modifier = Modifier.focusRequester(cancel)),
            look = if (a.watched) AnswerLook.Primary else AnswerLook.Danger,
            tvFocus = cancel,
        ) { Text(if (a.watched) "Every episode of $what that has aired will count as watched." else "The watched marks of $what are removed.") }
    }
}

/**
 * "Download season" / "Download all": queues the episodes of the selected season that have no download yet, in order.
 * With nothing to queue it is dimmed and off, as on the web; on TV it can still be pressed, which says why.
 */
@Composable
private fun DownloadSeason(d: Details, inSeason: List<Episode>, multipleSeasons: Boolean, words: Boolean, ui: DownloadUi) {
    val downloads = LocalContext.current.app.downloads
    val index by downloads.index.collectAsState()
    val tools by downloads.tools.collectAsState()
    val queuing by downloads.queuing.collectAsState()
    val progress = queuing?.takeIf { it.provider == d.provider && it.url == d.url }
    val context = LocalContext.current
    val onDevice = LocalOnDevice.current
    var confirming by remember { mutableStateOf(false) }
    val todo = remember(index, inSeason) { inSeason.filter { index.needsDownload(d.provider, it.data) } }
    // Failed or paused episodes aren't queued again from here, so say they're the reason nothing is left (as the web does).
    val held = remember(index, inSeason) {
        val statuses = inSeason.mapNotNull { index[d.provider to it.data]?.status }
        listOfNotNull(
            statuses.count { it == "failed" }.takeIf { it > 0 }?.let { "$it failed" },
            statuses.count { it == "paused" }.takeIf { it > 0 }?.let { "$it paused" },
        ).joinToString(" and ")
    }
    val available = tools?.available == true

    fun queue() {
        // The summary is said app-wide: the queuing carries on after this page has gone.
        val app = context.applicationContext
        downloads.startMany(d.provider, d.url, todo.map { it.data }) { result ->
            result.summary(onDevice)?.let { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
        }
    }

    val label = if (multipleSeasons) "Download season" else "Download all"
    val queued = progress?.let { "Queuing ${it.done} of ${it.wanted}" }
    // A phone has no room for the whole label, but the arrow alone would look like the ones that take a single episode.
    val short = if (multipleSeasons) "Season" else "All"
    // The same button says how far it is, so a remote keeps its place on it.
    HeaderButton(
        Lucide.Download, queued ?: if (words) label else short, description = queued ?: label, words = true,
        off = progress == null && available && todo.isEmpty(),
    ) {
        when {
            progress != null -> {}
            queuing != null -> ui.say("Still queuing another title's episodes")
            !available -> ui.say(downloads.unavailableReason())
            todo.isEmpty() && held.isNotEmpty() -> ui.say("Nothing new to queue: $held. Retry or resume them in Downloads")
            todo.isEmpty() -> ui.say("Everything here is already downloaded or queued")
            todo.size > 12 -> confirming = true
            else -> queue()
        }
    }
    if (confirming) {
        // Cancel has the remote's focus: pressing OK again, or holding it, must never queue hundreds of episodes.
        val cancel = remember { FocusRequester() }
        AppDialog(
            { confirming = false }, "Download ${todo.size} episodes?",
            answer = DialogButton("Download ${todo.size} episodes", { confirming = false; queue() }),
            dismiss = DialogButton("Cancel", { confirming = false }, modifier = Modifier.focusRequester(cancel)),
            tvFocus = cancel,
        ) { Text("Every episode of ${if (multipleSeasons) "this season" else "this title"} that isn't downloaded or queued yet is saved on ${if (onDevice) "this device" else "the server"}.") }
    }
}

/** The library's lists and, for a saved title, the way out of it. */
@Composable
internal fun BookmarkItems(current: String?, onPick: (String?) -> Unit) {
    BOOKMARK_LISTS.forEach { (id, text) ->
        AppMenuItem(text, onClick = { onPick(id) }, selected = id == current, selectedName = "Current list")
    }
    if (current != null) AppMenuItem("Remove from library", onClick = { onPick(null) })
}
