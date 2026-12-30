package com.istarvin.cloudstream.ui

import androidx.compose.ui.graphics.Shape
import android.os.Build
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The room the floating navigation takes over a screen: at its bottom on a phone, at its top in a wide window. What
 * scrolls adds it to its content padding and passes under; what stands still (a heading, a message) keeps clear of it.
 */
data class BarSpace(val top: Dp = 0.dp, val bottom: Dp = 0.dp)

val LocalBarSpace = staticCompositionLocalOf { BarSpace() }

/** The room the system's status bar takes at the top of a touch screen. Screens start below it; a title's page draws under it. */
val LocalStatusBar = staticCompositionLocalOf { 0.dp }

/** Between the bar and the edge of the window, or the system's own bar there. */
internal val BarGap = 14.dp
internal val BarGapTop = 10.dp
internal val BarHeight = 64.dp
/** With icons alone. */
internal val CompactBarHeight = 48.dp

internal val BarEasing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

/** Hides the tab names once the viewer reads on, and brings them back on the way up. */
@Stable
internal class BarLabels(private val hideAfter: Float, private val showAfter: Float) : NestedScrollConnection {
    var hidden by mutableStateOf(false)
        private set
    /** How far the screen went in one direction: positive is down the page. */
    private var run = 0f

    /** Another screen: its names show. */
    fun reset() {
        hidden = false
        run = 0f
    }

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        val moved = -consumed.y
        if (moved != 0f) {
            run = if (moved > 0 == run > 0) run + moved else moved
            if (run >= hideAfter) hidden = true else if (run <= -showAfter) hidden = false
        }
        return Offset.Zero
    }
}

@Composable
internal fun rememberBarLabels(): BarLabels {
    val density = LocalDensity.current
    return remember(density) { with(density) { BarLabels(60.dp.toPx(), 12.dp.toPx()) } }
}

/**
 * What is behind the bar, kept as it is drawn so that the bar can show it blurred. Before Android 12 nothing can blur it.
 * What is [under] it shows where it is see-through.
 */
@Stable
internal class Backdrop(val layer: GraphicsLayer, val under: Backdrop? = null) {
    var origin by mutableStateOf(Offset.Zero)
    /** Where the layer is, for what is in another window than it. */
    var coordinates: LayoutCoordinates? = null
}

@Composable
internal fun rememberBackdrop(under: Backdrop? = null): Backdrop? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
    val layer = rememberGraphicsLayer()
    return remember(layer, under) { Backdrop(layer, under) }
}

internal fun Modifier.backdropSource(backdrop: Backdrop?): Modifier = if (backdrop == null) this else
    onPlaced { backdrop.origin = it.positionInRoot(); backdrop.coordinates = it }.drawWithContent {
        backdrop.layer.record { this@drawWithContent.drawContent() }
        drawLayer(backdrop.layer)
    }

/** The edge of a floating pill, which catches light from above. */
internal fun Modifier.litEdge(shape: Shape = CircleShape): Modifier =
    border(0.75.dp, Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.27f), Color.White.copy(alpha = 0.02f))), shape)

/** Clear glass, for what stands on the page: only the page's glow is behind it, which is blurred already. */
internal val ClearGlass = Color.White.copy(alpha = 0.08f)

internal fun Modifier.clearGlass(shape: Shape = CircleShape): Modifier = clip(shape).background(ClearGlass).litEdge(shape)

/** How much of its tint glass has where nothing is blurred behind it. */
internal const val GlassAlone = 0.92f

/** Frosted glass: the [backdrop] blurred under a dark [tint], with a lit edge. Without a backdrop the tint covers as much as [alone] says. */
@Composable
internal fun Modifier.glass(backdrop: Backdrop?, tint: Color = Palette.glass, shape: Shape = CircleShape, alone: Float = GlassAlone): Modifier {
    val base = shadow(12.dp, shape, clip = false).clip(shape)
    // Without the blur what is behind would make the icons hard to read.
    if (backdrop == null) return base.background(tint.copy(alpha = alone)).litEdge(shape)
    val blurred = rememberGraphicsLayer()
    var origin by remember { mutableStateOf(Offset.Zero) }
    return base.onPlaced { origin = it.positionInRoot() }.drawBehind {
        val radius = 24.dp.toPx()
        blurred.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        blurred.record {
            drawRect(Palette.bg)
            for (behind in listOfNotNull(backdrop.under, backdrop)) {
                val by = behind.origin - origin
                translate(by.x, by.y) { drawLayer(behind.layer) }
            }
        }
        drawLayer(blurred)
        // Dark enough that the names stay readable over a white poster.
        drawRect(tint.copy(alpha = 0.7f))
    }.litEdge(shape)
}

@OptIn(ExperimentalMaterial3Api::class)
private val TabRipple = RippleConfiguration(rippleAlpha = RippleAlpha(draggedAlpha = 0f, focusedAlpha = 0.1f, hoveredAlpha = 0.08f, pressedAlpha = 0f))

/**
 * The tabs of a phone or tablet, as a pill floating over the screen. It gets smaller while its names are hidden; a wide
 * window shows it at the top, where it only ever has icons ([labels] is null).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FloatingBar(tabs: List<Tab>, selected: Int, active: Int, labels: BarLabels?, backdrop: Backdrop?, onChoose: (Tab) -> Unit, modifier: Modifier = Modifier) {
    val named = labels != null && !labels.hidden
    val spec = tween<Dp>(300, easing = BarEasing)
    val height by animateDpAsState(if (named) BarHeight else CompactBarHeight, spec, label = "bar height")
    val width by animateDpAsState(if (named) 400.dp else 304.dp, spec, label = "bar width")
    val shown by animateFloatAsState(if (named) 1f else 0f, tween(300, easing = BarEasing), label = "bar names")
    Row(
        modifier.padding(horizontal = 16.dp).widthIn(max = width).fillMaxWidth().height(height).glass(backdrop)
            // Between the tabs a tap must not go through to what is behind.
            .pointerInput(Unit) {}
            .semantics { isTraversalGroup = true }.padding(4.dp).selectionPill(selected, tabs.size).selectableGroup(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // No ripple under a finger: it would light the pressed tab before the pill got there. Focus and hover still show.
        CompositionLocalProvider(LocalRippleConfiguration provides TabRipple) {
            tabs.forEachIndexed { index, tab ->
                val open = index == selected
                val color = if (open) Palette.accent else Palette.onGlass
                Column(
                    Modifier.weight(1f).fillMaxHeight().clip(CircleShape)
                        .selectable(open, role = Role.Tab, onClick = { onChoose(tab) })
                        .semantics { contentDescription = tabDescription(tab, active) ?: tab.label },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    TabIcon(tab, active, color, 24.dp)
                    if (shown > 0f) Box(Modifier.height(18.dp * shown).graphicsLayer { alpha = shown }.clearAndSetSemantics { }, contentAlignment = Alignment.BottomCenter) {
                        TabName(tab.label, color, open)
                    }
                }
            }
        }
    }
}

/**
 * The pill under the open one of [count] equal tabs, which slides from one to the next. The tabs lie side by side, or
 * one [down] from another, with [gap] between them.
 */
@Composable
internal fun Modifier.selectionPill(selected: Int, count: Int, down: Boolean = false, gap: Dp = 0.dp): Modifier {
    // Read while drawing, so that the tabs aren't composed again for every frame of the slide.
    val at = animateFloatAsState(selected.toFloat(), tween(300, easing = BarEasing), label = "tab pill")
    return drawBehind {
        val space = gap.toPx()
        val length = ((if (down) size.height else size.width) - space * (count - 1)) / count
        val pill = if (down) Size(size.width, length) else Size(length, size.height)
        val along = at.value * (length + space)
        val corner = when {
            down -> Offset(0f, along)
            layoutDirection == LayoutDirection.Rtl -> Offset(size.width - length - along, 0f)
            else -> Offset(along, 0f)
        }
        drawRoundRect(Palette.accentSoft, corner, pill, CornerRadius(pill.minDimension / 2))
    }
}

/** It doesn't grow with the font size: the five of them just fit a phone. A screen reader says the name in full. */
@Composable
private fun TabName(text: String, color: Color, open: Boolean) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.1f))) {
        Text(text, color = color, fontSize = 11.sp, lineHeight = 16.sp, fontWeight = if (open) FontWeight.Bold else FontWeight.Medium, maxLines = 1, softWrap = false)
    }
}
