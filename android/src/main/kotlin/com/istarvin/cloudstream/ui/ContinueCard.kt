package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import desktop.api.ContinueEntry
import kotlin.math.round

/**
 * Something to carry on with. A touch screen has everything on the wide picture, with a button that plays from where it
 * was left; the rest of the card opens the title. A TV keeps the words under the picture and no button ([onPlay] null).
 */
@Composable
internal fun ContinueWatchingCard(entry: ContinueEntry, modifier: Modifier, onPlay: (() -> Unit)?, playBusy: Boolean, onClick: () -> Unit) {
    val progress = watchedFraction(entry.position, entry.duration)
    val layout = LocalCatalogLayout.current
    val (number, name) = episodeLine(entry.episodeLabel)
    if (onPlay == null) {
        Poster(
            title = entry.title, poster = entry.poster, pictures = entry.wideImages, modifier = modifier,
            width = layout.landscapeWidth, aspect = 16f / 9f,
            // The time left doesn't break in the middle.
            subtitle = listOfNotNull(entry.provider, number, name, shortTimeLeft(entry.position, entry.duration)?.replace(' ', '\u00a0')).joinToString(" · "),
            reserveTextSpace = true,
            progress = progress, onClick = onClick,
        )
        return
    }
    val left = shortTimeLeft(entry.position, entry.duration)
    // The provider isn't on the picture; a screen reader still says it.
    val description = listOfNotNull(entry.title, entry.episodeLabel, timeLeft(entry.position, entry.duration), entry.provider).joinToString(", ")
    val shape = MaterialTheme.shapes.medium
    val type = MaterialTheme.typography
    val titleStyle = if (layout.expanded) type.titleMedium.copy(letterSpacing = (-0.16).sp) else entryTitleStyle()
    val episode = episodeText(number, name, Palette.onImage)
    val episodeStyle = type.bodySmall
    val width = layout.landscapeWidth
    val height = (width - CardInset * 2) * 9f / 16f
    val block = with(LocalDensity.current) {
        val lines = listOfNotNull(titleStyle, episode?.let { episodeStyle })
        lines.fold(0.dp) { sum, style -> sum + style.lineHeight.toDp() } + LineGap * (lines.size - 1) + TextBottom
    }
    Box(modifier.width(width)) {
        Box(
            Modifier.fillMaxWidth().clip(shape).tvFocusIndicator(shape)
                .clickable(role = Role.Button, onClickLabel = "Open ${entry.title}", onClick = onClick)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    progress?.let { stateDescription = "${(it * 100).toInt()}% watched" }
                }
                .padding(CardInset),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(shape).background(Palette.surface2)) {
                FirstPicture(entry.wideImages) { }
                Box(Modifier.matchParentSize().drawBehind { drawScrim(Palette.bg, ScrimSteps) })
                Column(
                    Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 12.dp, bottom = TextBottom).clearAndSetSemantics { },
                    verticalArrangement = Arrangement.spacedBy(LineGap),
                ) {
                    Text(entry.title, style = titleStyle, color = Palette.onImage, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    episode?.let { Text(it, style = episodeStyle, color = Palette.onImage.copy(alpha = 0.72f), maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (left != null) Text(
                    left, style = type.labelSmall.merge(TabularNumbers), color = Palette.onImage, maxLines = 1,
                    modifier = Modifier.align(Alignment.TopEnd).padding(7.dp)
                        .background(Palette.bg.copy(alpha = 0.8f), MaterialTheme.shapes.extraSmall)
                        .padding(horizontal = 7.dp, vertical = 3.dp).clearAndSetSemantics { },
                )
                if (progress != null && progress > 0f) {
                    Box(
                        Modifier.align(Alignment.BottomCenter).padding(start = 12.dp, end = 12.dp, bottom = 5.dp)
                            .fillMaxWidth().height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)),
                    ) {
                        Box(Modifier.fillMaxWidth(progress).height(3.dp).background(Palette.accent, CircleShape))
                    }
                }
            }
        }
        // Lies over the picture but beside the card, so it is a control of its own rather than part of what opens.
        Box(Modifier.fillMaxWidth().padding(CardInset).height(height), contentAlignment = Alignment.TopCenter) {
            IconButton(
                onClick = { if (!playBusy) onPlay() },
                modifier = Modifier.offset(y = playButtonTop(height, block)).size(48.dp)
                    .semantics { contentDescription = listOfNotNull("Resume ${entry.title}", entry.episodeLabel).joinToString(", ") },
            ) {
                Box(
                    Modifier.size(44.dp).background(Palette.scrim, CircleShape).border(2.dp, Palette.onImage, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    if (playBusy) CircularProgressIndicator(Modifier.size(22.dp), color = Palette.onImage, strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.PlayArrow, null, tint = Palette.onImage)
                }
            }
        }
    }
}

/** The title of a Continue-watching card on a phone and of a history row. TV keeps its own size. */
@Composable
internal fun entryTitleStyle(): TextStyle = MaterialTheme.typography.titleSmall.let {
    if (LocalCatalogLayout.current.television) it else it.copy(fontSize = 15.sp, letterSpacing = (-0.15).sp)
}

/** "S1 E2 · Name" with its code in [strong], or null when there is neither. */
internal fun episodeText(number: String?, name: String?, strong: Color): AnnotatedString? {
    if (number == null && name == null) return null
    return buildAnnotatedString {
        number?.let { withStyle(SpanStyle(color = strong, fontWeight = FontWeight.Medium)) { append(it) } }
        if (number != null && name != null) append(" · ")
        name?.let { append(it) }
    }
}

/** How strongly the page's colour covers the picture, by height: in small steps, or its start shows as a line across a bright one. */
private val ScrimSteps = listOf(0.28f to 0f, 0.38f to 0.12f, 0.49f to 0.38f, 0.61f to 0.68f, 0.78f to 0.88f, 1f to 0.95f)

/**
 * Covers what is drawn with [color], as strongly as [steps] say: pairs of how far down and how much of it. One gradient
 * for each step, because a single one with uneven steps crashes the emulator's software renderer. A pixel over the edges,
 * where rounding would leave a bright hairline of the picture.
 */
internal fun DrawScope.drawScrim(color: Color, steps: List<Pair<Float, Float>>) {
    for ((from, to) in steps.zipWithNext()) {
        val top = round(from.first * size.height)
        val bottom = if (to == steps.last()) size.height + 1f else round(to.first * size.height)
        drawRect(
            Brush.verticalGradient(listOf(color.copy(alpha = from.second), color.copy(alpha = to.second)), startY = top, endY = bottom),
            topLeft = Offset(-1f, top), size = Size(size.width + 2f, bottom - top),
        )
    }
}

private val LineGap = 2.dp
/** Under the words, clear of the progress track. */
private val TextBottom = 13.dp

/**
 * The top of the 48 button on a [picture] so tall: in the middle, or as much higher as keeps the 44 it draws above the
 * [block] of words at the bottom.
 */
internal fun playButtonTop(picture: Dp, block: Dp): Dp =
    minOf((picture - 48.dp) / 2, picture - block - 46.dp).coerceAtLeast(0.dp)
