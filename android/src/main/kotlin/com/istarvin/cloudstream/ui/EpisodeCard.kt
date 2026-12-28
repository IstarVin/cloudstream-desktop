package com.istarvin.cloudstream.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import desktop.api.Details
import desktop.api.Episode

private val CardScrim = listOf(0f to 0f, 0.3f to 0.35f, 0.6f to 0.75f, 1f to 0.9f)

/** An episode card's size for the page's width. It grows in height with the font, so that its words always fit. */
@Composable
internal fun episodeCardSize(): DpSize {
    val layout = LocalCatalogLayout.current
    val (width, height) = when {
        layout.width >= 1200.dp -> 420.dp to 256.dp
        layout.expanded -> 360.dp to 220.dp
        else -> 296.dp to 184.dp
    }
    // The lines of the code, the title, two of the plot and the facts; then what is around them, the button above included.
    val words = with(LocalDensity.current) {
        if (LocalTv.current) 17.sp.toDp() + 23.sp.toDp() + 20.sp.toDp() * 3 else 14.sp.toDp() + 20.sp.toDp() + 17.sp.toDp() * 2 + 16.sp.toDp()
    }
    return DpSize(width, maxOf(height, words + 82.dp))
}

/** A short season as a row of cards, which leaves the screen at its edges like the shelves. */
@Composable
internal fun EpisodeCards(
    shown: List<IndexedValue<Episode>>,
    state: LazyListState,
    d: Details,
    next: String?,
    downloadUi: DownloadUi?,
    /** The episode whose card takes the remote's focus. */
    focus: String?,
    onFocusTaken: () -> Unit,
    onPlay: (String) -> Unit,
    onWatched: (Episode) -> Unit,
) {
    val size = episodeCardSize()
    LazyRow(
        Modifier.underRail(), state, PaddingValues(start = LocalRailSpace.current + Gutter, end = Gutter), horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(shown, key = { "${it.index}-${it.value.data}" }) { (index, e) ->
            EpisodeCard(
                e, index, d, size, isNext = e.data == next, downloadUi = downloadUi, takeFocus = e.data == focus, onFocusTaken = onFocusTaken,
                onPlay = { onPlay(e.data) }, onWatched = { onWatched(e) },
            )
        }
    }
}

/**
 * The card plays; the one button on it is beside that, not inside it, and the rest is behind a long press. On a TV all of
 * it is: a remote going along the cards would stop twice at each.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EpisodeCard(
    e: Episode,
    index: Int,
    d: Details,
    size: DpSize,
    isNext: Boolean,
    downloadUi: DownloadUi?,
    takeFocus: Boolean,
    onFocusTaken: () -> Unit,
    onPlay: () -> Unit,
    onWatched: () -> Unit,
) {
    val p = e.progress
    val watched = p?.watched == true
    val title = episodeTitle(e, index)
    val code = listOfNotNull(e.season?.let { "S$it" }, e.episode?.let { "E$it" }).joinToString(" ")
    val name = e.name?.takeIf { it.isNotBlank() } ?: "Episode ${e.episode ?: (index + 1)}"
    val plot = e.description?.takeIf { it.isNotBlank() }
    val next = nextLabel(isNext, p)
    // The one line cuts off what is last, so the date goes there.
    val meta = (listOfNotNull("Watched".takeIf { watched }, episodeLeft(e)) + episodeFacts(e)).joinToString(" · ")
    val facts = listOfNotNull(next, meta.ifEmpty { null }).joinToString(" · ")
    val description = listOfNotNull(title, facts.ifEmpty { null }, plot).joinToString(", ")
    val download = downloadUi?.let { rememberDownloadControl(d.provider, d.url, e.data, "${d.name} · $title", it) }
    val played = p?.takeIf { !it.watched && it.duration > 0 && it.position > 0 }?.let { (it.position / it.duration).toFloat().coerceIn(0f, 1f) }
    var options by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.medium
    val type = MaterialTheme.typography
    val tv = LocalTv.current
    val small = if (tv) type.labelSmall.copy(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.Normal)
        else type.labelSmall.copy(fontWeight = FontWeight.Normal)
    val focus = remember { FocusRequester() }
    if (takeFocus) LaunchedEffect(Unit) {
        withFrameNanos { }
        focus.requestFocus()
        onFocusTaken()
    }
    Box(Modifier.size(size)) {
        Box(
            Modifier.fillMaxSize().focusRequester(focus).tvRemembersFocus("ep-${e.data}").clip(shape).tvFocusIndicator(shape).background(Palette.surface2).border(1.dp, Color.White.copy(alpha = 0.12f), shape)
                .combinedClickable(
                    role = Role.Button, onClickLabel = "Play $title", onClick = onPlay,
                    onLongClickLabel = "More options", onLongClick = { options = true },
                )
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    stateDescription = watchState(p)
                    customActions = listOfNotNull(
                        CustomAccessibilityAction("Play") { onPlay(); true },
                        CustomAccessibilityAction(watchedAction(watched)) { onWatched(); true },
                        download?.takeIf { it.enabled }?.let { c -> CustomAccessibilityAction(c.action) { c.click(); true } },
                        download?.choose?.let { choose -> CustomAccessibilityAction(CHOOSE_SOURCE) { choose(); true } },
                    )
                },
        ) {
            Box(Modifier.matchParentSize().alpha(if (watched) 0.55f else 1f)) {
                FirstPicture(listOfNotNull(e.poster?.takeIf { it.isNotBlank() }, d.background?.takeIf { it.isNotBlank() }), d.posterHeaders) { }
            }
            Box(Modifier.matchParentSize().drawBehind { drawScrim(Color.Black, CardScrim) })
            Column(
                Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(12.dp).clearAndSetSemantics { },
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (code.isNotEmpty() || watched) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (code.isNotEmpty()) Text(
                        code, style = type.labelSmall.copy(fontSize = if (tv) 13.sp else 11.sp, lineHeight = if (tv) 17.sp else 14.sp, fontWeight = FontWeight.SemiBold), color = Palette.onImage,
                        modifier = Modifier.background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                    if (watched) Icon(Lucide.CheckBold, null, Modifier.size(16.dp), tint = Palette.onImage)
                }
                Text(
                    name, style = type.titleSmall.copy(fontSize = if (tv) 17.sp else 15.sp, lineHeight = if (tv) 23.sp else 20.sp, fontWeight = FontWeight.Bold),
                    color = Palette.onImage, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (plot != null) Text(
                    plot, style = if (tv) small else small.copy(lineHeight = 17.sp),
                    color = Palette.onImage.copy(alpha = 0.78f), maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
                if (facts.isNotEmpty()) Text(
                    buildAnnotatedString {
                        if (next != null) withStyle(SpanStyle(color = Palette.onImage, fontWeight = FontWeight.SemiBold)) { append(next) }
                        if (next != null && meta.isNotEmpty()) append(" · ")
                        append(meta)
                    },
                    style = small, color = Palette.onImage.copy(alpha = if (tv) 0.78f else 0.7f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            if (played != null) Box(
                Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 4.dp).fillMaxWidth().height(4.dp)
                    .clip(CircleShape).background(Color.White.copy(alpha = 0.25f)),
            ) {
                Box(Modifier.fillMaxWidth(played).height(4.dp).background(Palette.onImage, CircleShape))
            }
        }
        // The circle is 8 from the edges, and what takes the press reaches further.
        val corner = Modifier.align(Alignment.TopEnd).padding(2.dp).size(48.dp)
        val colors = IconButtonDefaults.iconButtonColors(contentColor = Palette.onImage)
        val circle: @Composable (@Composable () -> Unit) -> Unit = { icon ->
            Box(Modifier.size(36.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape), contentAlignment = Alignment.Center) { icon() }
        }
        if (tv) {
            // Only told: what can be done about it is among the options.
            if (download?.status != null) Box(corner.clearAndSetSemantics { }, contentAlignment = Alignment.Center) { circle { DownloadIcon(download, EpisodeIconSize) } }
        } else if (download != null) DownloadPress(download, download.enabled, corner.downloadSemantics(download, title), Palette.onImage) { circle { DownloadIcon(download, EpisodeIconSize) } }
        else IconButton(
            onClick = onWatched, colors = colors, modifier = corner.semantics { stateDescription = if (watched) "Watched" else "Not watched" },
        ) {
            circle {
                if (watched) Icon(Lucide.CircleCheck, "Mark $title unwatched", Modifier.size(EpisodeIconSize))
                else Icon(Lucide.Check, "Mark $title watched", Modifier.size(EpisodeIconSize))
            }
        }
    }
    if (options) EpisodeOptions(e, index, d, isNext, download, onPlay, onWatched) { options = false }
}
