package com.istarvin.cloudstream.ui

import androidx.compose.material3.FilledTonalButton
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import desktop.api.Details
import desktop.api.Episode
import kotlin.math.roundToInt

private val CircleSize = 52.dp
private val CircleGap = 12.dp

/** Tells a press on the actions from one anywhere else on the page, which closes what "…" opened. */
internal class PressInside {
    var at = -1L
}

internal fun Modifier.marksPress(inside: PressInside): Modifier = pointerInput(inside) {
    // Seen on the way down the tree, before the page sees it on the way up.
    awaitEachGesture { inside.at = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).uptimeMillis }
}

internal fun Modifier.onPressElsewhere(inside: PressInside, action: () -> Unit): Modifier = pointerInput(inside) {
    awaitEachGesture { if (awaitFirstDown(requireUnconsumed = false).uptimeMillis != inside.at) action() }
}

/**
 * A touch screen's actions: Play, and "…" with the rest behind it. They open towards Play on a phone, so "…" stays
 * where it is, and away from it in a wide window, so nothing moves.
 */
@Composable
internal fun TitleActions(
    d: Details,
    episodes: List<Episode>,
    next: Episode?,
    open: Boolean,
    onOpen: (Boolean) -> Unit,
    inside: PressInside,
    onPlay: (String) -> Unit,
    onBookmark: (String?) -> Unit,
    downloadUi: DownloadUi?,
    onSearch: (() -> Unit)?,
    /** Opens where its entry in TMDB can be changed; null when it isn't made of files. */
    onMatch: (() -> Unit)?,
    /** Opens the title's page at its source; null when it has no web address. */
    onOpenPage: (() -> Unit)?,
) {
    val wide = LocalCatalogLayout.current.expanded
    val progress = if (episodes.isEmpty()) d.movieProgress else next?.progress
    val torrent = d.kind == "torrent"
    val nothing = !torrent && d.movieData == null && d.episodes.isEmpty()
    val movie = d.movieData?.takeIf { episodes.isEmpty() && d.kind != "live" && !torrent }
    val extras = listOfNotNull<@Composable () -> Unit>(
        { LibraryCircle(d.bookmarked) { onOpen(false); onBookmark(it) } },
        if (downloadUi != null && movie != null) ({ DownloadCircle(rememberDownloadControl(d.provider, d.url, movie, d.name, downloadUi), d.name) }) else null,
        onMatch?.let { { CircleButton(it) { Icon(Lucide.TextSearch, "Change match") } } },
        onOpenPage?.let { { CircleButton(it) { Icon(Lucide.ExternalLink, "Open source page") } } },
    )
    val shown by animateFloatAsState(if (open) 1f else 0f, tween(240), label = "actions")
    Column(Modifier.padding(horizontal = Gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (nothing) NothingToPlay(d)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The narrowest phones give up some of the gaps, so that Play keeps a circle's width beside three.
            val gap = if (maxWidth - (CircleSize + CircleGap) * (extras.size + 1) < CircleSize) 6.dp else CircleGap
            Row(Modifier.marksPress(inside), verticalAlignment = Alignment.CenterVertically) {
                val main = if (wide) Modifier else Modifier.weight(1f)
                val narrowed = !wide && shown > 0f
                val play = mainPlay(d, episodes, next)
                when {
                    torrent -> Text("Torrents aren't supported.", color = Palette.muted, modifier = main)
                    play != null -> MainAction(play.label, Lucide.PlayFilled, narrowed, wide, main) { onPlay(play.data) }
                    nothing && onSearch != null -> MainAction("Search other sources", Lucide.Search, narrowed, wide, main, onClick = onSearch)
                    nothing -> Spacer(main)
                    else -> Text("No playable video available.", color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = main)
                }
                Spacer(Modifier.width(gap))
                // One thing needs no "…" in front of it.
                if (extras.size == 1) extras[0]() else {
                    val more: @Composable () -> Unit = { MoreButton(open, { shown }, d.bookmarked) { onOpen(!open) } }
                    // Closed, they aren't there to be focused or read.
                    val drawer: @Composable () -> Unit = {
                        if (open || shown > 0f) Box(
                            Modifier.clipToBounds().layout { measurable, _ ->
                                val all = measurable.measure(Constraints())
                                val width = (all.width * shown).roundToInt()
                                // Comes out from behind "…".
                                layout(width, all.height) { all.placeRelative(if (wide) 0 else width - all.width, 0) }
                            },
                        ) {
                            Row(
                                Modifier.padding(start = if (wide) gap else 0.dp, end = if (wide) 0.dp else gap),
                                horizontalArrangement = Arrangement.spacedBy(gap),
                            ) { (if (wide) extras else extras.reversed()).forEach { it() } }
                        }
                    }
                    if (wide) {
                        more()
                        drawer()
                    } else {
                        drawer()
                        more()
                    }
                }
            }
        }
        if (progress != null && resumes(progress)) ResumeLine(progress, Modifier.widthIn(max = 640.dp))
    }
}

/** A TV's actions: all of them in the row, with their names, since a remote would have to open "…" to learn what is there. */
@Composable
internal fun TvTitleActions(
    d: Details,
    episodes: List<Episode>,
    next: Episode?,
    onPlay: (String) -> Unit,
    onBookmark: (String?) -> Unit,
    downloadUi: DownloadUi?,
    onSearch: (() -> Unit)?,
    onMatch: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val progress = if (episodes.isEmpty()) d.movieProgress else next?.progress
    val torrent = d.kind == "torrent"
    val nothing = !torrent && d.movieData == null && d.episodes.isEmpty()
    val movie = d.movieData?.takeIf { episodes.isEmpty() && d.kind != "live" && !torrent }
    val play = mainPlay(d, episodes, next)
    Column(modifier.padding(horizontal = Gutter), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (nothing) NothingToPlay(d)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(CircleGap)) {
            // The page's main action: where a remote starts, and where it comes back to.
            val main = Modifier.weight(1f, fill = false)
            val focus = Modifier.tvRemembersFocus("play").tvInitialFocus().tvFocusIndicator(CircleShape, onAccent = true)
            val hasMain = play != null || (nothing && onSearch != null)
            when {
                torrent -> Text("Torrents aren't supported.", color = Palette.muted, modifier = main)
                play != null -> MainAction(play.label, Lucide.PlayFilled, narrowed = false, wide = true, main, focus) { onPlay(play.data) }
                nothing && onSearch != null -> MainAction("Search other sources", Lucide.Search, narrowed = false, wide = true, main, focus, onSearch)
                nothing -> {}
                else -> Text("No playable video available.", color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = main)
            }
            LibraryPill(d.bookmarked, if (hasMain) Modifier else Modifier.tvInitialFocus(), onBookmark)
            if (downloadUi != null && movie != null) {
                val control = rememberDownloadControl(d.provider, d.url, movie, d.name, downloadUi)
                // It keeps the remote's place when nothing can be downloaded, and the press says why.
                var choosing by remember { mutableStateOf(false) }
                Box {
                    NamedPill(if (control.downloaded) "Downloaded" else control.action, { if (control.downloaded || control.choose != null) choosing = true else control.click() }, Modifier.downloadSemantics(control, d.name)) { DownloadIcon(control) }
                    DownloadMenu(control, choosing) { choosing = false }
                }
            }
            if (onMatch != null) NamedPill("Change match", onMatch) { Icon(Lucide.TextSearch, null, Modifier.size(20.dp)) }
        }
        if (progress != null && resumes(progress)) ResumeLine(progress, Modifier.widthIn(max = 640.dp))
    }
}

@Composable
private fun NamedPill(name: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: @Composable () -> Unit) {
    FilledTonalButton(
        onClick = onClick, shape = CircleShape,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Palette.surface2, contentColor = Palette.text),
        contentPadding = PaddingValues(start = 18.dp, end = 22.dp),
        modifier = modifier.heightIn(min = CircleSize).tvFocusIndicator(CircleShape),
    ) {
        icon()
        Text(name, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1)
    }
}

@Composable
private fun LibraryPill(current: String?, modifier: Modifier, onPick: (String?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        NamedPill(if (current != null) "Saved" else "Save", { choosing = true }, modifier.semantics { stateDescription = savedState(current) }) {
            Icon(if (current != null) Lucide.BookmarkFilled else Lucide.Bookmark, null)
        }
        AppMenu(choosing, { choosing = false }) { BookmarkItems(current) { choosing = false; onPick(it) } }
    }
}

/** What a screen reader says of a title's place in the library. */
private fun savedState(current: String?): String =
    BOOKMARK_LISTS.firstOrNull { it.first == current }?.second?.let { "Saved to $it" } ?: "Not in your library"

@Composable
private fun NothingToPlay(d: Details) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Nothing to play here yet", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(
            if (d.kind == "movie" || d.kind == "live") "This source has no video for it." else "This source lists no episodes for it.",
            style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
        )
    }
}

/** The white pill, whose button also gets [button]. While the circles narrow it, it keeps only its icon once [label] no longer fits on a line. */
@Composable
private fun MainAction(
    label: String, icon: ImageVector, narrowed: Boolean, wide: Boolean, modifier: Modifier, button: Modifier = Modifier, onClick: () -> Unit,
) {
    val style = MaterialTheme.typography.titleMedium
    val measurer = rememberTextMeasurer()
    val words = with(LocalDensity.current) { remember(label, style, this) { measurer.measure(label, style, softWrap = false).size.width.toDp() } }
    BoxWithConstraints(modifier) {
        // The padding, the icon and the space after it.
        val fits = !narrowed || words + 64.dp <= maxWidth
        Button(
            onClick = onClick, shape = CircleShape,
            colors = ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Palette.accentInk),
            // The icon alone may have no more than a circle's width.
            contentPadding = PaddingValues(horizontal = if (fits) 16.dp else 0.dp, vertical = 8.dp),
            modifier = (if (wide) Modifier.widthIn(min = 200.dp) else Modifier.fillMaxWidth()).heightIn(min = CircleSize).then(button),
        ) {
            Icon(icon, if (fits) null else label)
            if (fits) Text(
                label, Modifier.padding(start = 8.dp), style = style, textAlign = TextAlign.Center,
                maxLines = if (narrowed) 1 else 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CircleButton(
    onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, lit: Boolean = false, content: @Composable () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick, modifier = modifier.size(CircleSize), enabled = enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(
            containerColor = if (lit) Palette.accent else Palette.surface2, contentColor = if (lit) Palette.accentInk else Palette.text,
        ),
        content = content,
    )
}

/** "…", white while open, which carries the library mark while what it would show is closed. [turned] is how far open, up to 1. */
@Composable
private fun MoreButton(open: Boolean, turned: () -> Float, saved: String?, onClick: () -> Unit) {
    val marked = !open && saved != null
    val name = if (!marked) "More actions" else if (saved == "completed") "More actions, completed" else "More actions, in your library"
    Box {
        CircleButton(onClick, Modifier.semantics { contentDescription = name; stateDescription = if (open) "Shown" else "Hidden" }, lit = open) {
            Icon(Lucide.Ellipsis, null, Modifier.graphicsLayer { rotationZ = turned() * 90f })
        }
        if (marked) SavedBadge(completed = saved == "completed", Modifier.align(Alignment.TopEnd).clearAndSetSemantics { })
    }
}

@Composable
private fun LibraryCircle(current: String?, onPick: (String?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        CircleButton(
            { choosing = true },
            Modifier.semantics {
                contentDescription = if (current != null) "Saved" else "Save"
                stateDescription = savedState(current)
            },
        ) { Icon(if (current != null) Lucide.BookmarkFilled else Lucide.Bookmark, null) }
        AppMenu(choosing, { choosing = false }) { BookmarkItems(current) { choosing = false; onPick(it) } }
    }
}

@Composable
private fun DownloadCircle(control: DownloadControl, label: String) {
    var choosing by remember { mutableStateOf(false) }
    Box {
        CircleButton({ if (control.downloaded || control.choose != null) choosing = true else control.click() }, Modifier.downloadSemantics(control, label), enabled = control.enabled) {
            Box(contentAlignment = Alignment.Center) { DownloadIcon(control) }
        }
        DownloadMenu(control, choosing) { choosing = false }
    }
}
