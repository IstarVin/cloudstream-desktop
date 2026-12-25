package com.istarvin.cloudstream.ui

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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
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
        if (downloadUi != null && movie != null) ({ DownloadCircle(rememberDownloadControl(d.provider, d.url, movie, downloadUi), d.name) }) else null,
        onOpenPage?.let { { CircleButton(it) { Icon(Icons.AutoMirrored.Rounded.OpenInNew, "Open source page") } } },
    )
    val shown by animateFloatAsState(if (open) 1f else 0f, tween(240), label = "actions")
    Column(Modifier.padding(horizontal = Gutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (nothing) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Nothing to play here yet", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                if (d.kind == "movie" || d.kind == "live") "This source has no video for it." else "This source lists no episodes for it.",
                style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            // The narrowest phones give up some of the gaps, so that Play keeps a circle's width beside three.
            val gap = if (maxWidth - (CircleSize + CircleGap) * (extras.size + 1) < CircleSize) 6.dp else CircleGap
            Row(Modifier.marksPress(inside), verticalAlignment = Alignment.CenterVertically) {
                val main = if (wide) Modifier else Modifier.weight(1f)
                val narrowed = !wide && shown > 0f
                val play = mainPlay(d, episodes, next)
                when {
                    torrent -> Text("Torrents aren't supported.", color = Palette.muted, modifier = main)
                    play != null -> MainAction(play.label, Icons.Rounded.PlayArrow, narrowed, wide, main) { onPlay(play.data) }
                    nothing && onSearch != null -> MainAction("Search other sources", Icons.Rounded.Search, narrowed, wide, main, onSearch)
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

/** The white pill. While the circles narrow it, it keeps only its icon once [label] no longer fits on a line. */
@Composable
private fun MainAction(label: String, icon: ImageVector, narrowed: Boolean, wide: Boolean, modifier: Modifier, onClick: () -> Unit) {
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
            modifier = (if (wide) Modifier.widthIn(min = 200.dp) else Modifier.fillMaxWidth()).heightIn(min = 52.dp),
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
private fun CircleButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, content: @Composable () -> Unit) {
    FilledTonalIconButton(
        onClick = onClick, modifier = modifier.size(CircleSize), enabled = enabled, shape = CircleShape,
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = Palette.surface2, contentColor = Palette.text),
        content = content,
    )
}

/** "…", which carries the library mark while what it would show is closed. [turned] is how far open, up to 1. */
@Composable
private fun MoreButton(open: Boolean, turned: () -> Float, saved: String?, onClick: () -> Unit) {
    val marked = !open && saved != null
    val name = if (!marked) "More actions" else if (saved == "completed") "More actions, completed" else "More actions, in your library"
    Box {
        CircleButton(onClick, Modifier.semantics { contentDescription = name; stateDescription = if (open) "Shown" else "Hidden" }) {
            Icon(Icons.Rounded.MoreHoriz, null, Modifier.graphicsLayer { rotationZ = turned() * 90f })
        }
        if (marked) SavedBadge(completed = saved == "completed", Modifier.align(Alignment.TopEnd).clearAndSetSemantics { })
    }
}

@Composable
private fun LibraryCircle(current: String?, onPick: (String?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val list = BOOKMARK_LISTS.firstOrNull { it.first == current }?.second
    Box {
        CircleButton(
            { choosing = true },
            Modifier.semantics {
                contentDescription = if (current != null) "Saved" else "Save"
                stateDescription = list?.let { "Saved to $it" } ?: "Not in your library"
            },
        ) { Icon(if (current != null) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder, null) }
        DropdownMenu(choosing, { choosing = false }) { BookmarkItems(current) { choosing = false; onPick(it) } }
    }
}

@Composable
private fun DownloadCircle(control: DownloadControl, label: String) {
    CircleButton(control.click, Modifier.downloadSemantics(control, label), enabled = control.enabled) {
        Box(contentAlignment = Alignment.Center) { DownloadIcon(control) }
    }
}
