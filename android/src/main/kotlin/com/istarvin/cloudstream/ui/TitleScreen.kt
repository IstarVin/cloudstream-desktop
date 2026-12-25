package com.istarvin.cloudstream.ui

import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.compose.AsyncImage
import coil3.compose.SubcomposeAsyncImage
import coil3.compose.SubcomposeAsyncImageContent
import desktop.api.BookmarkRequest
import desktop.api.Details
import desktop.api.Episode
import desktop.api.Progress
import desktop.api.ProgressRequest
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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.roundToInt

/** "S1E3 · Name", as the web UI labels episodes. */
fun episodeTitle(e: Episode, index: Int): String {
    val num = listOfNotNull(e.season?.let { "S$it" }, e.episode?.let { "E$it" }).joinToString("")
    return listOf(num, e.name.orEmpty()).filter { it.isNotBlank() }.joinToString(" · ").ifBlank { "Episode ${index + 1}" }
}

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

/** The most a title's page takes of a wide window; it stands in the middle. */
private val PageWidth = 760.dp

/** A text button's own padding, which keeps the focus ring off its words; the button is moved out by as much. */
private val TextInset = 12.dp

private val PlotEasing = CubicBezierEasing(0.22f, 1f, 0.36f, 1f)
private val ChevronEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)

@Composable
fun TitleScreen(
    provider: String,
    url: String,
    onTitle: (String, String) -> Unit,
    onBack: () -> Unit,
    onDownloads: () -> Unit = {},
    /** Searches every source for the name (empty when the title couldn't be loaded); without it there is no such button. */
    onSearch: ((String) -> Unit)? = null,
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
            // The remote has a Back button of its own.
            Load.Loading -> if (tv) Box(Modifier.fillMaxSize().statusBarsPadding()) { TitleLoading() }
            else Box(Modifier.fillMaxSize()) {
                TitlePlaceholder()
                BackButton(onBack, Modifier.cornerButton(statusBar))
            }
            is Load.Failed -> Box(Modifier.fillMaxSize().statusBarsPadding().padding(top = statusBar)) {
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
                    downloadUi = downloadUi?.takeIf { d.kind != "live" },
                    onTitle = onTitle,
                    onSearch = onSearch?.let { search -> { search(d.name) } },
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
    ) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") }
}

/** Where a touch screen's Back and cast buttons stay, below a status bar so tall: level with the middle of the header. */
private fun Modifier.cornerButton(statusBar: Dp): Modifier = offset(y = statusBar - 4.dp)

@Composable
private fun TitleFailed(message: String, provider: String, url: String, onRetry: () -> Unit, onSearch: (() -> Unit)?) {
    val offline = message == UNREACHABLE
    var details by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 64.dp).padding(bottom = LocalBarSpace.current.bottom),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(if (offline) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline, null, tint = Palette.danger, modifier = Modifier.size(28.dp))
        Text(
            if (offline) "Can't reach the server" else "Couldn't load this title",
            style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() },
        )
        Text(
            if (offline) message else "The source didn't answer, or the page is no longer there.",
            color = Palette.muted, textAlign = TextAlign.Center, modifier = Modifier.widthIn(max = 440.dp),
        )
        Button(shape = MaterialTheme.shapes.control, onClick = onRetry, modifier = Modifier.tvInitialFocus().tvFocusIndicator(onAccent = true)) { Text("Try again") }
        // Neither says anything while no source can be asked at all.
        if (offline) return@Column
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
    data object Tags : Part { override val key = "tags" }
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
    onOpenPage: (() -> Unit)?,
    onBookmark: (String?) -> Unit,
    onWatched: (Episode) -> Unit,
) {
    val dubs = d.episodes.mapNotNull { it.dub }.distinct()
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
                (query.isBlank() || episodeTitle(e, index).contains(query, ignoreCase = true) || e.episode?.toString() == query)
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
    fun changePage(value: Int) {
        jumpTo = null
        page = value.coerceIn(0, pageCount - 1)
        scrollToEpisodes = true
    }
    val hasEpisodes = !nothingToPlay && (episodes.isNotEmpty() || dubs.size > 1 || d.kind in listOf("series", "anime"))
    // By the whole season, so that a search never turns cards into the list.
    val inSeason = if (seasons.size <= 1) episodes else episodes.filter { it.season == season }
    val cards = !tv && showsCards(inSeason)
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

    // A touch screen's own: the backdrop, the header over it, and what "…" opens.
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
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > art.titleBottom - headerPx }
    }

    val summary = buildList {
        add(Part.Hero)
        add(Part.Actions)
        if (!tv) add(Part.Facts)
        // A touch screen has the genres on the backdrop.
        else if (d.tags.isNotEmpty()) add(Part.Tags)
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
            Part.Hero -> if (tv) Hero(d) else TitleHero(d, art) {
                if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset else 0
            }
            Part.Actions -> if (tv) Actions(
                d, episodes, next, onPlay, onBookmark, downloadUi, onSearch,
                // Nothing above takes the remote's focus, so coming up here shows the top of the page again.
                Modifier.onFocusChanged { if (tv && it.hasFocus) coroutines.launch { listState.animateScrollToItem(0) } },
            ) else TitleActions(
                d, episodes, next, actionsOpen, { actionsOpen = it }, actionsPress, onPlay, onBookmark, downloadUi, onSearch, onOpenPage,
            )
            Part.Facts -> TitleFacts(d)
            Part.Cards -> EpisodeCards(shown, cardRow, d, next?.data, downloadUi, onPlay, onWatched)
            Part.Tags -> LazyRow(contentPadding = PaddingValues(horizontal = Gutter), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(d.tags) { t ->
                    Text(
                        typeLabel(t), style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.clip(MaterialTheme.shapes.control).background(Palette.surface2).padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            Part.Plot -> Overview(plot, d.provider + d.url)
            Part.EpisodesHeader -> Column {
                EpisodesHeader(
                    d, dubs, dub, seasons, season, filter, episodes, downloadUi,
                    canJump = next != null && episodes.size > 12,
                    onDub = onDub,
                    onSeason = { season = it },
                    onFilter = ::find,
                    onJump = {
                        next?.let { n ->
                            filter = ""
                            if (seasons.size > 1) season = n.season
                            jumpTo = n.data
                        }
                    },
                )
                if (pageCount > 1) EpisodePagination(currentPage, pageCount, ::changePage)
            }
            Part.EpisodesPagination -> EpisodePagination(currentPage, pageCount, ::changePage)
            Part.EpisodesEmpty -> EmptyState(
                Icons.Rounded.Search,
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
            Part.Cast -> if (!tv) TitleCast(d.actors) else Column {
                SectionTitle("Cast", Modifier.padding(start = Gutter, top = 20.dp, bottom = 8.dp))
                // The pictures, not the wider names under them, start at the gutter.
                LazyRow(contentPadding = PaddingValues(horizontal = Gutter - 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(d.actors) { a ->
                        Column(Modifier.width(80.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.size(64.dp).clip(CircleShape).background(Palette.surface2)) {
                                AsyncImage(imageRequest(a.image), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                            }
                            Text(a.name, style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            a.role?.takeIf { it.isNotBlank() }?.let {
                                Text(it, style = MaterialTheme.typography.labelSmall, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
            Part.Related -> {
                val recommended: LazyListScope.() -> Unit = {
                    items(d.recommendations.distinctBy { it.provider to it.url }, key = { it.provider + it.url }) { r ->
                        Poster(r.name, r.poster, Modifier.tvRemembersFocus("rec-${r.provider} ${r.url}"), headers = r.posterHeaders, savedIn = savedList(r.provider, r.url), onClick = { onTitle(r.provider, r.url) })
                    }
                }
                if (tv) Column {
                    SectionTitle("More like this", Modifier.padding(start = Gutter, top = 20.dp, bottom = 4.dp))
                    Shelf(content = recommended)
                } else Column(Modifier.padding(top = 9.dp)) {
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
            LazyColumn(modifier, state = state, contentPadding = PaddingValues(bottom = bottom)) {
                items(parts, key = { it.key }) { part ->
                    CompositionLocalProvider(LocalBringIntoViewSpec provides bringIntoView) { Render(part) }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().then(if (tv) Modifier else Modifier.onPressElsewhere(actionsPress) { actionsOpen = false })) {
        val width = if (tv) Modifier.widthIn(max = PageWidth) else Modifier
        Pane(summary + episodeParts + cast + related, listState, width.fillMaxSize().align(Alignment.TopCenter))
        if (!tv) {
            TitleHeader(d, art, scrolledPast, bar = narrow, Modifier.align(Alignment.TopCenter))
            // They stay put over the page and its header.
            BackButton(onBack, Modifier.align(Alignment.TopStart).cornerButton(statusBar))
            CastButton(Modifier.align(Alignment.TopEnd).cornerButton(statusBar), overImage = true)
        }
    }
}

/** The plot as the web title page shows it: a few lines fading out, opened by the text itself or the toggle under it. */
@Composable
private fun Overview(plot: String, identity: String) {
    var expanded by rememberSaveable(identity) { mutableStateOf(false) }
    var text by remember(plot) { mutableStateOf<TextLayoutResult?>(null) }
    val narrow = LocalWindowInfo.current.containerSize.width < with(LocalDensity.current) { 600.dp.roundToPx() }
    val tv = LocalTv.current
    val previewLines = if (tv && narrow) 2 else 3
    val overflowing = (text?.lineCount ?: 0) > previewLines
    val open by animateFloatAsState(if (expanded) 1f else 0f, tween(360, easing = PlotEasing), label = "plot")
    val turn by animateFloatAsState(if (expanded) 180f else 0f, tween(220, easing = ChevronEasing), label = "chevron")
    val body = MaterialTheme.typography.bodyMedium
    val top = if (!tv) 12.dp else if (narrow) 20.dp else 28.dp
    Column(Modifier.padding(horizontal = Gutter).padding(top = top, bottom = 8.dp).widthIn(max = 640.dp)) {
        Text(
            plot,
            style = if (!tv) body.copy(lineHeight = 22.sp) else if (narrow) body.copy(fontSize = 15.sp, lineHeight = 1.65.em) else body.copy(lineHeight = 1.75.em),
            color = Palette.muted,
            onTextLayout = { text = it },
            modifier = Modifier
                // The toggle below is what the remote and the screen reader use.
                .then(if (overflowing) Modifier.pointerInput(identity) { detectTapGestures { expanded = !expanded } } else Modifier)
                // Its own layer, so the fade takes away the text and not the page behind it.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    val result = text
                    if (result != null && result.lineCount > previewLines && open < 1f) {
                        val line = result.getLineBottom(0) - result.getLineTop(0)
                        val top = size.height - line * (1f - open)
                        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), top, top + line), blendMode = BlendMode.DstIn)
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
        if (overflowing) TextButton(
            onClick = { expanded = !expanded },
            shape = MaterialTheme.shapes.control,
            colors = ButtonDefaults.textButtonColors(contentColor = Palette.text),
            contentPadding = PaddingValues(horizontal = TextInset),
            modifier = Modifier.padding(top = 2.dp).offset(x = -TextInset).heightIn(min = 48.dp)
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }.tvFocusIndicator(),
        ) {
            Text(if (expanded) "Show less" else "Show more", fontWeight = FontWeight.SemiBold)
            Icon(Icons.Rounded.ExpandMore, null, Modifier.padding(start = 6.dp).size(18.dp).graphicsLayer { rotationZ = turn })
        }
    }
}

/** A TV's; touch screens have [TitleHero]. */
@Composable
private fun Hero(d: Details) {
    val shortWindow = LocalWindowInfo.current.containerSize.height < with(LocalDensity.current) { 480.dp.roundToPx() }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val artworkHeight = if (shortWindow) (maxWidth * 0.3f).coerceIn(112.dp, 144.dp) else (maxWidth * 0.5f).coerceIn(168.dp, 240.dp)
        val standsAlone = maxWidth >= PageWidth
        Box(Modifier.fillMaxWidth().height(artworkHeight)) {
            AsyncImage(imageRequest(d.background ?: d.poster, d.posterHeaders), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Palette.scrim.copy(alpha = 0.15f), 0.45f to Palette.bg.copy(alpha = 0.4f), 1f to Palette.bg)))
            // In a window wider than the page the picture fades out at its sides too, rather than being cut off there.
            if (standsAlone) {
                val fade = listOf(Palette.bg, Palette.bg.copy(alpha = 0f))
                val side = Modifier.fillMaxHeight().width(96.dp)
                Box(side.align(Alignment.CenterStart).background(Brush.horizontalGradient(fade)))
                Box(side.align(Alignment.CenterEnd).background(Brush.horizontalGradient(fade.reversed())))
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = artworkHeight - 64.dp).padding(horizontal = Gutter)) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Box(Modifier.width(if (shortWindow) 80.dp else 96.dp).aspectRatio(2f / 3f).clip(MaterialTheme.shapes.medium).background(Palette.surface2)) {
                    AsyncImage(imageRequest(d.poster, d.posterHeaders), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val logo = imageRequest(d.logo)
                    val title: @Composable () -> Unit = {
                        Text(d.name, style = MaterialTheme.typography.headlineMedium.copy(lineBreak = LineBreak.Heading), modifier = Modifier.semantics { heading() })
                    }
                    if (logo != null) SubcomposeAsyncImage(
                        logo, d.name, Modifier.fillMaxWidth().semantics { heading() },
                        contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                        loading = { title() }, error = { title() },
                        success = { SubcomposeAsyncImageContent(Modifier.fillMaxWidth().height(44.dp)) },
                    ) else title()
                    Text(d.provider, color = Palette.muted, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            FlowRow(
                Modifier.padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                d.score?.let { score ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Icon(Icons.Rounded.Star, "Rating", tint = Palette.muted, modifier = Modifier.size(16.dp))
                        Text("%.1f".format(score), style = MaterialTheme.typography.labelMedium)
                    }
                }
                listOfNotNull(d.year?.toString(), d.contentRating?.takeIf { it.isNotBlank() }, d.duration?.takeIf { it > 0 }?.let { "$it min" }, d.showStatus?.takeIf { it.isNotBlank() }).forEach {
                    Text(it, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

/** A TV's; touch screens have [TitleActions]. */
@Composable
private fun Actions(
    d: Details,
    episodes: List<Episode>,
    next: Episode?,
    onPlay: (String) -> Unit,
    onBookmark: (String?) -> Unit,
    downloadUi: DownloadUi?,
    onSearch: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val progress = if (episodes.isEmpty()) d.movieProgress else next?.progress
    val torrent = d.kind == "torrent"
    val nothing = !torrent && d.movieData == null && d.episodes.isEmpty()
    Column(modifier.padding(horizontal = Gutter, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (nothing) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Nothing to play here yet", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                if (d.kind == "movie" || d.kind == "live") "This source has no video for it." else "This source lists no episodes for it.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // The page's main action: where a remote starts, and where it comes back to.
            val main = Modifier.weight(1f).heightIn(min = 52.dp).tvRemembersFocus("play").tvInitialFocus()
                .tvFocusIndicator(MaterialTheme.shapes.control, onAccent = true)
            var hasMain = false
            val play = mainPlay(d, episodes, next)
            when {
                torrent -> Text("Torrents aren't supported.", color = Palette.muted, modifier = Modifier.weight(1f))
                play != null -> {
                    hasMain = true
                    Button(shape = MaterialTheme.shapes.control, onClick = { onPlay(play.data) }, modifier = main) {
                        Icon(Icons.Rounded.PlayArrow, null)
                        Text(play.label, Modifier.padding(start = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                nothing -> if (onSearch != null) {
                    hasMain = true
                    Button(shape = MaterialTheme.shapes.control, onClick = onSearch, modifier = main) {
                        Icon(Icons.Rounded.Search, null)
                        Text("Search other sources", Modifier.padding(start = 8.dp), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
                else -> Text("No playable video available.", color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
            val movie = d.movieData
            if (downloadUi != null && movie != null && episodes.isEmpty() && d.kind != "live" && !torrent) {
                DownloadButton(d.provider, d.url, movie, d.name, downloadUi, tonal = true)
            }
            BookmarkMenu(d.bookmarked, onBookmark, if (hasMain) Modifier else Modifier.tvInitialFocus())
        }
        if (progress != null && resumes(progress)) ResumeLine(progress)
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

@Composable
private fun EpisodesHeader(
    d: Details,
    dubs: List<String>,
    dub: String?,
    seasons: List<Int?>,
    season: Int?,
    filter: String,
    episodes: List<Episode>,
    downloadUi: DownloadUi?,
    canJump: Boolean,
    onDub: (String) -> Unit,
    onSeason: (Int?) -> Unit,
    onFilter: (String) -> Unit,
    onJump: () -> Unit,
) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val tv = LocalTv.current
    val total = episodes.size
    val watched = episodes.count { it.progress?.watched == true }
    var opened by rememberSaveable(d.provider, d.url) { mutableStateOf(false) }
    val searching = total > 20 && (opened || filter.isNotEmpty())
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
    val chips = dubs.size > 1 || seasons.size > 1
    Column(Modifier.padding(horizontal = Gutter).padding(top = 24.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        // A touch screen's heading stands like a shelf's.
        if (tv) HorizontalDivider(Modifier.padding(bottom = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        val tools: @Composable () -> Unit = {
            if (total > 20) HeaderButton(Icons.Rounded.Search, "Find", "Find an episode", tint = if (searching) Palette.accent else Palette.muted) {
                if (searching) {
                    opened = false
                    onFilter("")
                    focus.clearFocus()
                    keyboard?.hide()
                } else {
                    opened = true
                    typing = !tv
                }
            }
            if (downloadUi != null) DownloadSeason(d, episodes.filter { seasons.size <= 1 || it.season == season }, seasons.size > 1, downloadUi)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionTitle("Episodes")
                Text(
                    "$total ${if (total == 1) "episode" else "episodes"}" +
                        if (watched > 0) " · $watched watched" else if (!tv && total > 0) " · hold one for options" else "",
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                )
            }
            // Above the episodes' own buttons. A remote gets these below, where it passes on its way down.
            if (!tv) Row(Modifier.offset(x = CardInset)) { tools() }
        }
        if (chips || canJump || (tv && (total > 20 || downloadUi != null))) Row(
            // Without chips the actions start the row: their icons line up with the text above.
            if (chips) Modifier else Modifier.offset(x = -TextInset),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (tv) 8.dp else 0.dp),
        ) {
            if (chips) {
                val selected = remember { FocusRequester() }
                Row(
                    Modifier.weight(1f).focusProperties { onEnter = { selected.requestFocus() } }.focusGroup()
                        .horizontalScroll(rememberScrollState()).padding(end = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (dubs.size > 1) dubs.forEach { x ->
                        val entry = if (x == dub && seasons.size <= 1) Modifier.focusRequester(selected) else Modifier
                        FilterChip(x == dub, { onDub(x) }, label = { Text(x) }, modifier = entry.heightIn(min = 48.dp).tvFocusIndicator())
                    }
                    if (dubs.size > 1 && seasons.size > 1) Spacer(Modifier.width(8.dp))
                    if (seasons.size > 1) seasons.forEach { s ->
                        val name = d.seasons.firstOrNull { it.season == s }?.let { it.name ?: "Season ${it.displaySeason ?: s}" } ?: s?.let { "Season $it" } ?: "Other"
                        val entry = if (season == s) Modifier.focusRequester(selected) else Modifier
                        FilterChip(season == s, { onSeason(s) }, label = { Text(name) }, modifier = entry.heightIn(min = 48.dp).tvFocusIndicator())
                    }
                }
            }
            if (tv) tools()
            if (canJump) HeaderButton(Icons.Rounded.ArrowDownward, "Jump to next", words = true) {
                if (!tv) focus.clearFocus()
                keyboard?.hide()
                onJump()
            }
        }
        if (searching) {
            RemoteTextField(
                filter, onFilter,
                label = { Text("Find an episode") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                trailingIcon = {
                    if (filter.isNotEmpty()) IconButton(onClick = { onFilter("") }, modifier = Modifier.tvFocusIndicator()) {
                        Icon(Icons.Rounded.Close, "Clear episode search")
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); keyboard?.hide() }),
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth().focusRequester(field),
            )
        }
    }
}

/** An action above the episodes, with its name in [words] where the icon alone wouldn't say what it does. */
@Composable
private fun HeaderButton(
    icon: ImageVector, label: String, description: String = label, tint: Color = Palette.muted, words: Boolean = LocalTv.current, onClick: () -> Unit,
) {
    if (words) TextButton(
        onClick = onClick,
        modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(),
        shape = MaterialTheme.shapes.control,
        contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (tint == Palette.accent) Palette.accent else Palette.text),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = tint)
        Text(label, Modifier.padding(start = 8.dp), maxLines = 1)
    } else IconButton(onClick = onClick) { Icon(icon, description, tint = tint) }
}

@Composable
private fun EpisodePagination(page: Int, pageCount: Int, onPage: (Int) -> Unit) {
    var choosingPage by remember(pageCount) { mutableStateOf(false) }
    val menuScroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(choosingPage, page) {
        if (choosingPage) menuScroll.scrollTo(with(density) { (48.dp * page).roundToPx() })
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val tv = LocalTv.current
        fun tone(on: Boolean) = if (on) Palette.accent else Palette.muted.copy(alpha = 0.5f)
        TextButton(onClick = { if (page > 0) onPage(page - 1) }, enabled = tv || page > 0, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) {
            Text("Previous", color = tone(page > 0))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            TextButton(
                onClick = { choosingPage = true },
                modifier = (Modifier.heightIn(min = 48.dp).semantics { stateDescription = "Page ${page + 1} of $pageCount" }).tvFocusIndicator(),
                contentPadding = PaddingValues(horizontal = TextInset),
            ) {
                Text("Page ${page + 1} of $pageCount", maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.Rounded.ExpandMore, "Choose page", Modifier.padding(start = 4.dp).size(18.dp))
            }
            DropdownMenu(
                expanded = choosingPage,
                onDismissRequest = { choosingPage = false },
                modifier = Modifier.heightIn(max = 320.dp).widthIn(min = 180.dp),
                scrollState = menuScroll,
            ) {
                repeat(pageCount) { target ->
                    DropdownMenuItem(
                        text = { Text("Page ${target + 1}") },
                        onClick = { choosingPage = false; onPage(target) },
                        modifier = (Modifier.semantics { stateDescription = if (target == page) "Current page" else "" }).tvFocusIndicator(),
                        trailingIcon = { if (target == page) Icon(Icons.Rounded.CheckCircle, "Current page", tint = Palette.accent) },
                    )
                }
            }
        }
        TextButton(onClick = { if (page < pageCount - 1) onPage(page + 1) }, enabled = tv || page < pageCount - 1, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) {
            Text("Next", color = tone(page < pageCount - 1))
        }
    }
}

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
    val download = downloadUi?.let { rememberDownloadControl(d.provider, d.url, e.data, it) }
    val cover = e.poster?.takeIf { it.isNotBlank() }
    // Where the download button takes the only place beside the row, the row itself says it was watched.
    val tick = watched && !tv && download != null
    val played = p?.takeIf { !it.watched && it.duration > 0 }?.let { (it.position / it.duration).toFloat().coerceIn(0f, 1f) }
    var options by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    if (takeFocus) LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
        onFocusTaken()
    }
    val watchedButton: @Composable () -> Unit = {
        IconButton(onClick = onWatched, modifier = Modifier.semantics { stateDescription = if (watched) "Watched" else "Not watched" }.tvFocusIndicator()) {
            if (watched) Icon(Icons.Rounded.CheckCircle, "Mark $title unwatched", tint = Palette.good)
            else Icon(Icons.Rounded.CheckCircleOutline, "Mark $title watched", tint = Palette.muted)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = Gutter - CardInset, vertical = 4.dp)) {
        val thumbnailWidth = if (maxWidth < 360.dp || fontScale > 1.2f) 88.dp else 112.dp
        // The row plays; what else it offers sits beside that, not inside it, so a remote can reach each.
        Row(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(if (isNext) Palette.surface2 else Color.Transparent),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier.weight(1f).focusRequester(focus).tvRemembersFocus("ep-${e.data}").clip(MaterialTheme.shapes.medium)
                    .tvFocusIndicator(MaterialTheme.shapes.medium)
                    .combinedClickable(
                        role = Role.Button, onClickLabel = "Play $title", onClick = onPlay,
                        onLongClickLabel = if (tv) null else "More options", onLongClick = if (tv) null else ({ options = true }),
                    )
                    .semantics {
                        stateDescription = watchState(p)
                        if (!tv) customActions = listOfNotNull(
                            CustomAccessibilityAction("Play") { onPlay(); true },
                            CustomAccessibilityAction(watchedAction(watched)) { onWatched(); true },
                            download?.takeIf { it.enabled }?.let { c -> CustomAccessibilityAction(c.action) { c.click(); true } },
                        )
                    }
                    .padding(start = CardInset, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                // Only the episode's own cover: the show's picture on every row tells none of them apart.
                if (cover != null) Box(Modifier.width(thumbnailWidth).aspectRatio(16f / 9f).clip(MaterialTheme.shapes.small).background(Palette.surface)) {
                    AsyncImage(imageRequest(cover, d.posterHeaders), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    Box(Modifier.align(Alignment.Center).size(28.dp).background(Palette.scrim, CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.PlayArrow, null, tint = Palette.onImage, modifier = Modifier.size(20.dp))
                    }
                    if (tick) {
                        Icon(Icons.Rounded.CheckCircle, null, Modifier.align(Alignment.TopEnd).padding(4.dp).background(Palette.scrim, CircleShape).size(18.dp), tint = Palette.good)
                    }
                    if (played != null) ProgressLine(played, Color.Black.copy(alpha = 0.5f), Modifier.align(Alignment.BottomStart))
                }
                Column(Modifier.weight(1f).padding(start = if (cover != null) 12.dp else 0.dp, end = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = if (watched) Palette.muted else Palette.text)
                        if (tick && cover == null) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(16.dp), tint = Palette.good)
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
                    if (cover == null && played != null) ProgressLine(played, Palette.surface, Modifier.padding(top = 4.dp))
                }
            }
            // A phone has room for one button; the rest is behind a long press.
            if (download != null) DownloadButton(download, title)
            if (tv || download == null) watchedButton()
        }
    }
    if (options) EpisodeOptions(title, watched, download, onPlay, onWatched) { options = false }
}

/** What a long press on an episode offers. */
@Composable
internal fun EpisodeOptions(title: String, watched: Boolean, download: DownloadControl?, onPlay: () -> Unit, onWatched: () -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismissRequest = onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp))
            SettingsGroup {
                row { ActionRow("Play", icon = Icons.Rounded.PlayArrow) { onDismiss(); onPlay() } }
                row { ActionRow(watchedAction(watched), icon = if (watched) Icons.Rounded.CheckCircleOutline else Icons.Rounded.CheckCircle) { onDismiss(); onWatched() } }
                if (download != null) row {
                    ActionRow(
                        download.action, icon = Icons.Rounded.Download, help = if (download.enabled) null else download.description, enabled = download.enabled,
                    ) { onDismiss(); download.click() }
                }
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
internal fun BulkResult.summary(): String? = when {
    error != null -> if (queued > 0) "Queued $queued of $wanted before it failed: ${error.userMessage()}" else error.userMessage()
    // Paused, stopped, or the app moved to another server.
    queued < wanted -> "Queued $queued of $wanted episodes before stopping"
    queued > 0 -> "Queued $queued episode${if (queued == 1) "" else "s"} to download on the server"
    else -> null
}

/**
 * "Download season" / "Download all": queues the episodes of the selected season that have no download yet, in order.
 * It stays enabled when there is nothing to queue; pressing it then says why.
 */
@Composable
private fun DownloadSeason(d: Details, inSeason: List<Episode>, multipleSeasons: Boolean, ui: DownloadUi) {
    val downloads = LocalContext.current.app.downloads
    val index by downloads.index.collectAsState()
    val tools by downloads.tools.collectAsState()
    val queuing by downloads.queuing.collectAsState()
    val progress = queuing?.takeIf { it.provider == d.provider && it.url == d.url }
    val context = LocalContext.current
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
            result.summary()?.let { Toast.makeText(app, it, Toast.LENGTH_LONG).show() }
        }
    }

    val label = if (multipleSeasons) "Download season" else "Download all"
    // The same button says how far it is, so a remote keeps its place on it.
    HeaderButton(
        Icons.Rounded.Download, progress?.let { "Queuing ${it.done} of ${it.wanted}" } ?: label,
        words = progress != null || LocalTv.current,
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
        AlertDialog(
            onDismissRequest = { confirming = false },
            title = { Text("Download ${todo.size} episodes?") },
            text = { Text("Every episode of ${if (multipleSeasons) "this season" else "this title"} that isn't downloaded or queued yet is saved on the server.") },
            confirmButton = {
                TextButton(onClick = { confirming = false; queue() }, modifier = Modifier.tvFocusIndicator()) { Text("Download ${todo.size} episodes") }
            },
            dismissButton = {
                InitialTvFocus(cancel)
                TextButton(onClick = { confirming = false }, modifier = Modifier.focusRequester(cancel).tvFocusIndicator()) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun BookmarkMenu(current: String?, onPick: (String?) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val list = BOOKMARK_LISTS.firstOrNull { it.first == current }?.second
    Box {
        FilledTonalButton(shape = MaterialTheme.shapes.control,
            onClick = { open = true },
            modifier = modifier.heightIn(min = 52.dp).semantics { stateDescription = list?.let { "Saved to $it" } ?: "Not in your library" }
                .tvFocusIndicator(MaterialTheme.shapes.control),
            contentPadding = PaddingValues(horizontal = 16.dp),
        ) {
            if (current != null) Icon(Icons.Rounded.Bookmark, null, tint = Palette.accent) else Icon(Icons.Rounded.BookmarkBorder, null)
            Text(if (current != null) "Saved" else "Save", Modifier.padding(start = 8.dp), maxLines = 1)
        }
        DropdownMenu(open, { open = false }) { BookmarkItems(current) { open = false; onPick(it) } }
    }
}

/** The library's lists and, for a saved title, the way out of it. */
@Composable
internal fun BookmarkItems(current: String?, onPick: (String?) -> Unit) {
    BOOKMARK_LISTS.forEach { (id, text) ->
        DropdownMenuItem(
            text = { Text(text) },
            onClick = { onPick(id) },
            trailingIcon = { if (id == current) Icon(Icons.Rounded.CheckCircle, "Current list", tint = Palette.accent) },
            modifier = Modifier.tvFocusIndicator(),
        )
    }
    if (current != null) DropdownMenuItem(text = { Text("Remove from library") }, onClick = { onPick(null) }, modifier = Modifier.tvFocusIndicator())
}
