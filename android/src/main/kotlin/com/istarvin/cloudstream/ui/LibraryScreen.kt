package com.istarvin.cloudstream.ui

import android.app.Application
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.istarvin.cloudstream.app
import desktop.api.Bookmark
import desktop.api.HistoryEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

val BOOKMARK_LISTS = listOf("watching" to "Watching", "planned" to "Plan to watch", "completed" to "Completed", "dropped" to "Dropped")

/** Keeps the lists while a title is open over them, so coming back finds the same place. */
class LibraryViewModel(application: Application) : AndroidViewModel(application) {
    private val api = application.app.api
    internal val history = MutableStateFlow<Load<List<HistoryEntry>>>(Load.Loading)
    internal val bookmarks = MutableStateFlow<Load<List<Bookmark>>>(Load.Loading)
    /** What to tell the person when a change didn't reach the server. */
    internal val message = MutableStateFlow<String?>(null)
    internal var loading by mutableStateOf(false)
        private set
    private var clearing = false
    // The app's scope: a removal that is still waiting is sent when the screen goes, and must not be dropped with it.
    internal val removals = HistoryRemovals(application.app.scope) { entry ->
        try {
            api.forget(entry.provider, entry.url)
            history.update { h -> if (h is Load.Ok) Load.Ok(h.value.filterNot { it.key == entry.key }) else h }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            message.value = "Couldn't remove ${entry.title}: ${e.userMessage()}"
        }
    }

    fun reload() = viewModelScope.launch {
        loading = true
        joinAll(
            launch { history.value = runCatching { Load.Ok(api.history()) }.getOrElse { Load.Failed(it.userMessage()) } },
            launch { bookmarks.value = runCatching { Load.Ok(api.bookmarks()) }.getOrElse { Load.Failed(it.userMessage()) } },
        )
        loading = false
    }

    fun clearHistory() {
        if (clearing) return
        clearing = true
        // Everything goes, the entry that was waiting with it.
        removals.undo()
        viewModelScope.launch {
            try {
                api.clearHistory()
                history.value = Load.Ok(emptyList())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message.value = "Couldn't clear history: ${e.userMessage()}"
            } finally {
                clearing = false
            }
        }
    }
}

@Composable
fun LibraryScreen(onTitle: (String, String) -> Unit, onBrowse: () -> Unit) {
    val vm: LibraryViewModel = viewModel()
    val tv = LocalTv.current
    val layout = LocalCatalogLayout.current
    val activity = LocalActivity.current
    val history by vm.history.collectAsState()
    val bookmarks by vm.bookmarks.collectAsState()
    val message by vm.message.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var list by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<HistoryEntry?>(null) }
    var focusNext by remember { mutableStateOf<String?>(null) }
    // Where a remote goes when what it pressed goes away with everything around it.
    var focusTabs by remember { mutableStateOf(false) }
    val tabs = remember { FocusRequester() }
    val snackbar = remember { SnackbarHostState() }
    val grid = rememberLazyGridState()
    val watched = (history as? Load.Ok)?.value?.filterNot { vm.removals.hides(it) }.orEmpty()

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.reload() }
    // Leaving ends the chance to undo. A rotation only redraws the screen, which then offers it again.
    fun leave() {
        if (activity?.isChangingConfigurations != true) vm.removals.commit()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { leave() }
    DisposableEffect(Unit) { onDispose { leave() } }
    val pending = vm.removals.pending
    LaunchedEffect(pending) {
        if (pending == null || tv) return@LaunchedEffect
        val result = snackbar.showSnackbar("Removed “${pending.title}” from history", "Undo", withDismissAction = true, duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) vm.removals.undo() else vm.removals.commit()
    }
    LaunchedEffect(message) {
        val text = message ?: return@LaunchedEffect
        snackbar.showSnackbar(text)
        // Only now: this changes the effect's key, which would take the snackbar away with it.
        vm.message.compareAndSet(text, null)
    }
    LaunchedEffect(focusTabs) {
        if (!focusTabs) return@LaunchedEffect
        withFrameNanos { }
        tabs.requestFocus()
        focusTabs = false
    }
    LaunchedEffect(bookmarks) {
        val saved = (bookmarks as? Load.Ok)?.value
        if (saved != null && list != null && saved.none { it.list == list }) list = null
    }

    val clearAll: @Composable () -> Unit = {
        TextButton(
            shape = MaterialTheme.shapes.control, onClick = { confirmClear = true },
            colors = ButtonDefaults.textButtonColors(contentColor = Palette.muted), modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(),
        ) {
            Icon(Lucide.Trash2, null, Modifier.size(18.dp))
            Text("Clear all", Modifier.padding(start = 8.dp))
        }
    }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var starting by remember { mutableStateOf<String?>(null) }

    /** Plays the entry's episode or film where it was left, without going through the title's page. */
    fun play(entry: HistoryEntry, data: String) {
        if (starting != null) return
        starting = entry.key
        scope.launch {
            try {
                val details = context.app.api.details(entry.provider, entry.url, data)
                playEpisode(context, scope, details, data) { snackbar.showSnackbar(it) }
                starting = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                starting = null
                snackbar.showSnackbar("Couldn't play ${entry.title}: ${e.userMessage()}")
            }
        }
    }

    val bar = LocalBarSpace.current
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(
            if (tab == 0) GridCells.Adaptive(340.dp) else GridCells.Adaptive(layout.gridMinWidth),
            state = grid,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = Gutter - CardInset, end = Gutter - CardInset, top = bar.top, bottom = 24.dp + bar.bottom),
            horizontalArrangement = Arrangement.spacedBy(if (tab == 0) 16.dp else layout.cardSpacing),
            // The same on both tabs, or the tabs themselves would move.
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            full("heading") {
                ScreenHeading("Library", subtitle = "Your watchlist and the stories you’ve started.", gutter = 0.dp, bottom = 16.dp) { CastButton() }
            }
            full("tabs") {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LibraryTabs(tab, tabs) { tab = it }
                    // A remote finds it beside the tabs; at the far end of its own row it is passed over.
                    if (tv && tab == 0 && watched.isNotEmpty()) clearAll()
                }
            }
            if (tab == 0) when (val h = history) {
                Load.Loading -> items(6) { HistoryPlaceholder(Modifier.loadingCell(it)) }
                is Load.Failed -> full("failed") { LoadError("Couldn't load your history", h.message, { vm.reload() }, busy = vm.loading) }
                is Load.Ok -> if (watched.isEmpty()) full("empty") {
                    EmptyState(
                        Lucide.History, "Your story starts here", "Titles you watch will appear here, so you can pick up where you left off.",
                        actionLabel = "Find something to watch", onAction = onBrowse,
                    )
                } else {
                    full("count") {
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            SectionTitle("Recently watched")
                            Text("${watched.size}", Modifier.weight(1f).padding(start = 8.dp), style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), color = Palette.muted)
                            if (!tv) clearAll()
                        }
                    }
                    itemsIndexed(watched, key = { _, e -> "history\n${e.key}" }) { index, e ->
                        HistoryRow(
                            e,
                            takeFocus = focusNext == e.key,
                            onFocusTaken = { focusNext = null },
                            onOpen = { onTitle(e.provider, e.url) },
                            onPlay = e.episodeData?.let { data -> { play(e, data) } },
                            playBusy = starting == e.key,
                            onRemove = {
                                if (tv) removing = e
                                else vm.removals.add(e)
                            },
                        )
                    }
                }
            } else when (val b = bookmarks) {
                Load.Loading -> items(12) { PosterPlaceholder(Modifier.loadingCell(it)) }
                is Load.Failed -> full("failed") { LoadError("Couldn't load your bookmarks", b.message, { vm.reload() }, busy = vm.loading) }
                is Load.Ok -> {
                    val shown = b.value.filter { list == null || it.list == list }
                    if (b.value.isNotEmpty()) full("lists") { Box(Modifier.padding(top = 8.dp)) { BookmarkFilters(b.value, list) { list = it } } }
                    if (shown.isEmpty()) full("empty") {
                        EmptyState(
                            Lucide.Bookmark, "Keep your next watch close", "Choose Save on a title to keep it here.",
                            actionLabel = "Browse titles", onAction = onBrowse,
                        )
                    }
                    items(shown, key = { "bookmark\n${it.provider}\n${it.url}" }) { e ->
                        Poster(
                            e.title, e.poster, Modifier.tvRemembersFocus("bookmark:${e.provider}:${e.url}"), width = null,
                            subtitle = listOfNotNull(BOOKMARK_LISTS.firstOrNull { it.first == e.list }?.second.takeIf { list == null }, e.provider).joinToString(" · "),
                            subtitleLines = 2,
                            onClick = { onTitle(e.provider, e.url) },
                        )
                    }
                }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = bar.bottom))
    }

    removing?.let { e ->
        ConfirmDialog("Remove from history?", "“${e.title}” and its saved watch progress will be removed.", "Remove", onDismiss = { removing = null }) {
            // The row and its button go; the remote moves on to the neighbour.
            val at = watched.indexOfFirst { it.key == e.key }
            focusNext = (watched.getOrNull(at + 1) ?: watched.getOrNull(at - 1))?.key
            focusTabs = focusNext == null
            removing = null
            vm.removals.add(e)
            vm.removals.commit()
        }
    }
    if (confirmClear) {
        val others = if (LocalOnDevice.current) "" else ", for all devices that use this server"
        ConfirmDialog(
            "Clear watch history?",
            "This removes every title from your history and deletes their saved watch progress$others. Your bookmarks stay.",
            "Clear history",
            onDismiss = { confirmClear = false },
        ) {
            confirmClear = false
            focusTabs = tv
            vm.clearHistory()
        }
    }
}

/** A row of its own, starting at the gutter as the cards' artwork does. It is only as wide as what is in it. */
private fun LazyGridScope.full(key: String, content: @Composable () -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }) { Box(Modifier.padding(horizontal = CardInset)) { content() } }

/** History or Bookmarks. */
@Composable
private fun LibraryTabs(tab: Int, selected: FocusRequester, onTab: (Int) -> Unit) {
    SegmentedControl(
        listOf(Segment(0, "History", Lucide.History), Segment(1, "Bookmarks", Lucide.Bookmark)),
        tab, onTab, selected, role = Role.Tab,
    )
}

/** The lists that have something in them. */
@Composable
private fun BookmarkFilters(saved: List<Bookmark>, list: String?, onList: (String?) -> Unit) {
    val selected = remember { FocusRequester() }
    Row(
        // No wider than its chips: a remote prefers what is centred on the poster it comes up from, and a full-width row never is.
        Modifier.horizontalScroll(rememberScrollState()).focusProperties { onEnter = { selected.requestFocus() } }.focusGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        (listOf<Pair<String?, String>>(null to "All") + BOOKMARK_LISTS).forEach { (id, label) ->
            val count = saved.count { id == null || it.list == id }
            if (count > 0) PillChip(
                "$label $count",
                selected = list == id,
                onClick = { onList(id) },
                modifier = if (list == id) Modifier.focusRequester(selected) else Modifier,
            )
        }
    }
}

/**
 * A thumbnail with its progress, which opens the title, then what was watched and when, which plays it ([onPlay] is null
 * when there is nothing to play, and then opens the title too); the remove button is beside them, where a remote reaches it.
 */
@Composable
private fun HistoryRow(
    entry: HistoryEntry,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onOpen: () -> Unit,
    onPlay: (() -> Unit)?,
    playBusy: Boolean,
    onRemove: () -> Unit,
) {
    val arrival = remember { FocusRequester() }
    if (takeFocus) LaunchedEffect(Unit) {
        withFrameNanos { }
        arrival.requestFocus()
        onFocusTaken()
    }
    val (number, name) = episodeLine(entry.episodeLabel)
    val episode = episodeText(number, name, Palette.text)
    val small = MaterialTheme.typography.bodySmall
    val noteStyle = (if (LocalCatalogLayout.current.television) small else small.copy(fontSize = 12.sp)).merge(TabularNumbers)
    val progress = watchedFraction(entry.position, entry.duration)
    val pictureWidth = historyPictureWidth()
    val shape = MaterialTheme.shapes.medium
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.focusRequester(arrival).tvRemembersFocus("history:${entry.key}")
                .clip(shape).tvFocusIndicator(shape)
                .clickable(role = Role.Button, onClickLabel = "Open ${entry.title}", onClick = onOpen)
                .semantics {
                    contentDescription = "Open ${entry.title}"
                    progress?.let { stateDescription = "${(it * 100).toInt()}% watched" }
                }
                // The card's inset at the sides, so the picture starts at the gutter.
                .padding(horizontal = CardInset, vertical = 8.dp),
        ) {
            Artwork(entry.title, entry.wideImages, Modifier.width(pictureWidth).aspectRatio(16f / 9f).clearAndSetSemantics { }, progress = progress) {
                if (playBusy) CircularProgressIndicator(Modifier.align(Alignment.Center).size(22.dp), color = Palette.onImage, strokeWidth = 2.dp)
            }
        }
        Column(
            Modifier.weight(1f).tvRemembersFocus("history-play:${entry.key}")
                .clip(shape).tvFocusIndicator(shape)
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (onPlay != null) "Play ${entry.title}" else "Open ${entry.title}",
                    onClick = onPlay ?: onOpen,
                )
                .semantics(mergeDescendants = true) { }
                // As tall as the picture's side, so that all of it takes a finger.
                .heightIn(min = pictureWidth * 9f / 16f + 16.dp)
                .padding(horizontal = CardInset, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Text(entry.title, style = entryTitleStyle(), maxLines = 2, overflow = TextOverflow.Ellipsis)
            episode?.let { Text(it, style = small, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
            Text(
                historyNote(entry), style = noteStyle, color = Palette.muted, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = spokenHistoryNote(entry) },
            )
        }
        IconButton(onClick = onRemove, modifier = Modifier.tvFocusIndicator(CircleShape)) {
            Icon(Lucide.X, "Remove ${entry.title} from history", Modifier.size(20.dp), tint = Palette.muted)
        }
    }
}

@Composable
private fun historyPictureWidth(): Dp {
    val layout = LocalCatalogLayout.current
    return when {
        layout.television || layout.expanded -> 144.dp
        // Large text needs the width more than the picture does.
        LocalDensity.current.fontScale > 1.2f -> 96.dp
        else -> 120.dp
    }
}

/** A [HistoryRow] that hasn't arrived. */
@Composable
private fun HistoryPlaceholder(modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = CardInset, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.width(historyPictureWidth()).aspectRatio(16f / 9f).loadingFill(MaterialTheme.shapes.medium))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            LinePlaceholder(MaterialTheme.typography.titleSmall.lineHeight, Modifier.fillMaxWidth(0.7f))
            LinePlaceholder(MaterialTheme.typography.bodySmall.lineHeight, Modifier.fillMaxWidth(0.5f))
            LinePlaceholder(MaterialTheme.typography.bodySmall.lineHeight, Modifier.fillMaxWidth(0.4f))
        }
    }
}
