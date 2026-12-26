package com.istarvin.cloudstream.ui

import androidx.compose.ui.util.lerp
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp

/** Between the rail and the edge of the screen, some of which older TVs cut off. */
private val RailEdge = 20.dp
private val RailWidth = 56.dp
private val OpenRailWidth = 184.dp
/** Where a page begins: from there its own gutter keeps the content clear of the rail. */
internal val RailSpace = RailEdge + RailWidth
private val RailShape = RoundedCornerShape(28.dp)

/**
 * A TV's navigation: the pill of the touch screens stood on its end, floating at the start of the screen where one press
 * to the left finds it from anywhere. It has icons alone until the remote is [open]ed on it; then it widens over the page
 * to show their names, and nothing on the page moves. It isn't blurred: many TVs would drop frames over it.
 */
@Composable
internal fun TvRail(
    tabs: List<Tab>, selected: Int, active: Int, focus: FocusRequester, open: Boolean, onOpen: (Boolean) -> Unit, onChoose: (Tab) -> Unit,
    modifier: Modifier = Modifier,
    /** Where the page takes over: it lies under the rail and not beside it, so the remote's own search doesn't find it. */
    page: () -> FocusRequester,
) {
    val width by animateDpAsState(if (open) OpenRailWidth else RailWidth, tween(240, easing = BarEasing), label = "rail width")
    val shown by animateFloatAsState(if (open) 1f else 0f, tween(240, easing = BarEasing), label = "rail names")
    Column(
        modifier.padding(start = RailEdge).width(width)
            // Open it lies over the page's words, which must not show through its own.
            .glass(null, shape = RailShape, alone = lerp(GlassAlone, 1f, shown))
            .onFocusChanged { onOpen(it.hasFocus) }
            .focusProperties {
                // Coming from the page lands on the open tab, whatever is level with it. Going up or down never leaves the page.
                onEnter = {
                    if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) cancelFocusChange()
                    else focus.requestFocus()
                }
            }
            .focusGroup().selectableGroup().padding(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabs.forEachIndexed { index, tab ->
            val on = index == selected
            val color = if (on) Palette.accent else Palette.onGlass
            Row(
                Modifier.fillMaxWidth().clip(CircleShape).background(if (on) Palette.accentSoft else Color.Transparent)
                    .then(if (on) Modifier.focusRequester(focus) else Modifier)
                    .focusProperties { end = page() }
                    .tvFocusIndicator(CircleShape)
                    .selectable(on, role = Role.Tab, onClick = { onChoose(tab) })
                    .semantics { contentDescription = tabDescription(tab, active) ?: tab.label }
                    .heightIn(min = 48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { TabIcon(tab, active, color, 24.dp) }
                if (shown > 0f) RailName(tab.label, color, on, Modifier.graphicsLayer { alpha = shown })
            }
        }
    }
}

/** It grows with the font size only as far as the rail has room. */
@Composable
private fun RailName(text: String, color: Color, on: Boolean, modifier: Modifier) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(1.15f))) {
        Text(
            text, modifier.padding(start = 4.dp), color = color, maxLines = 1, softWrap = false,
            style = MaterialTheme.typography.titleSmall, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium,
        )
    }
}
