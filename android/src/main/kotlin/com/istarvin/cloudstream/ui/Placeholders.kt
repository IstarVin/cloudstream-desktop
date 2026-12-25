package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.coroutines.coroutineContext

/** One pass of the light over the placeholders. */
internal const val SweepMillis = 2400L
/** How wide the light is, as a share of the screen. */
private const val SweepWidth = 0.7f

/** Where the light's left edge is in the window, in pixels: from just off the screen to just past it. */
internal fun sweepStart(millis: Long, screen: Float): Float {
    val band = screen * SweepWidth
    return -band + (screen + band) * (millis % SweepMillis) / SweepMillis
}

/**
 * The fill of something still loading, with a light passing over it. Every placeholder takes its place from the window
 * and its time from the frame clock, so that one light seems to cross the whole page. With animations off there is none.
 */
@Composable
internal fun Modifier.loadingFill(shape: Shape): Modifier {
    // Both are only read while drawing, so a frame redraws without recomposing.
    val time = remember { mutableLongStateOf(-1L) }
    var left by remember { mutableFloatStateOf(0f) }
    val screen = LocalWindowInfo.current.containerSize.width.toFloat()
    LaunchedEffect(Unit) {
        val motion = coroutineContext[MotionDurationScale]
        snapshotFlow { motion?.scaleFactor != 0f }.collectLatest { moving ->
            time.longValue = -1L
            while (moving) withInfiniteAnimationFrameMillis { time.longValue = it }
        }
    }
    return clip(shape).onGloballyPositioned { left = it.positionInWindow().x }.drawBehind {
        drawRect(Color.White.copy(alpha = 0.06f))
        val millis = time.longValue
        if (millis >= 0) {
            val start = sweepStart(millis, screen) - left
            val clear = Color.White.copy(alpha = 0f)
            drawRect(Brush.horizontalGradient(listOf(clear, Color.White.copy(alpha = 0.1f), clear), startX = start, endX = start + screen * SweepWidth))
        }
    }
}

/** A line of text still to come: as tall as that line, with a bar in it as wide as [modifier] says. */
@Composable
internal fun LinePlaceholder(line: TextUnit, modifier: Modifier) {
    val height = with(LocalDensity.current) { line.toDp() }
    Box(Modifier.height(height), contentAlignment = Alignment.CenterStart) {
        Box(modifier.height(height * 0.6f).loadingFill(MaterialTheme.shapes.extraSmall))
    }
}

/** A [Poster] that hasn't arrived, on a touch screen: the same size, corners and lines. */
@Composable
internal fun PosterPlaceholder(modifier: Modifier = Modifier, aspect: Float = LocalCatalogLayout.current.posterAspect) {
    Column(modifier.fillMaxWidth().padding(CardInset)) {
        Box(Modifier.fillMaxWidth().aspectRatio(aspect).loadingFill(MaterialTheme.shapes.medium))
        Column(Modifier.padding(top = 6.dp)) {
            LinePlaceholder(MaterialTheme.typography.titleSmall.lineHeight, Modifier.fillMaxWidth(0.8f))
            LinePlaceholder(MaterialTheme.typography.bodySmall.lineHeight, Modifier.fillMaxWidth(0.4f))
        }
    }
}

/** A screen reader hears once that the grid is loading, on the first of its placeholders. */
internal fun Modifier.loadingCell(index: Int): Modifier =
    clearAndSetSemantics { if (index == 0) contentDescription = "Loading titles" }

/** A shelf that is still loading, under its [name], or a bar while that isn't known. A TV's is as it has always been. */
@Composable
internal fun ShelfPlaceholder(name: String?, horizontal: Boolean = false) {
    if (LocalTv.current) {
        Column(Modifier.padding(Gutter)) {
            SectionTitle(name.orEmpty())
            PosterPlaceholders()
        }
        return
    }
    val layout = LocalCatalogLayout.current
    Column {
        ShelfHeading {
            if (name != null) SectionTitle(name, Modifier.weight(1f))
            else LinePlaceholder(MaterialTheme.typography.titleLarge.lineHeight, Modifier.width(140.dp))
        }
        LazyRow(
            Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Loading titles" },
            contentPadding = PaddingValues(horizontal = Gutter - CardInset),
            horizontalArrangement = Arrangement.spacedBy(layout.cardSpacing),
            userScrollEnabled = false,
        ) {
            items(8) {
                if (horizontal) PosterPlaceholder(Modifier.width(layout.landscapeWidth), 16f / 9f)
                else PosterPlaceholder(Modifier.width(layout.posterWidth))
            }
        }
    }
}

/** Where a TV shelf's artwork will be. */
@Composable
private fun PosterPlaceholders() {
    val layout = LocalCatalogLayout.current
    LazyRow(
        Modifier.fillMaxWidth().padding(top = 16.dp).clearAndSetSemantics { contentDescription = "Loading titles" },
        horizontalArrangement = Arrangement.spacedBy(CardInset * 2 + layout.cardSpacing),
        userScrollEnabled = false,
    ) {
        val inset = layout.cardInset
        items(8) {
            Column(Modifier.width(layout.posterWidth - inset * 2)) {
                Box(Modifier.fillMaxWidth().aspectRatio(2f / 3f).clip(MaterialTheme.shapes.medium).background(Palette.surface2))
                Spacer(Modifier.height(8.dp))
                Box(Modifier.fillMaxWidth(0.8f).height(12.dp).clip(RoundedCornerShape(4.dp)).background(Palette.surface2))
            }
        }
    }
}

/** Shelves that are still loading, names and all. */
@Composable
fun CatalogLoading(padding: Dp = Gutter) {
    if (!LocalTv.current) {
        Column(Modifier.clearAndSetSemantics { contentDescription = "Loading titles" }) { repeat(2) { ShelfPlaceholder(null) } }
        return
    }
    Column(Modifier.padding(padding).clearAndSetSemantics { contentDescription = "Loading titles" }, verticalArrangement = Arrangement.spacedBy(16.dp)) {
        repeat(2) {
            Column {
                Box(Modifier.width(140.dp).height(20.dp).clip(RoundedCornerShape(4.dp)).background(Palette.surface2))
                PosterPlaceholders()
            }
        }
    }
}
