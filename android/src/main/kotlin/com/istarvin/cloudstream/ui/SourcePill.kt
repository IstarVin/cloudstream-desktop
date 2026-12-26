package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceIn
import androidx.compose.ui.unit.dp
import desktop.api.ProviderDto

/** From this pane width the pill has a field in place of the search button. */
internal val PillFieldWidth = 600.dp
/** From this pane width it stands on the hero, or beside the heading where there is none. */
internal val PillOnHeroWidth = 900.dp
internal val PillHeight = 48.dp
private val SourceMaxWidth = 240.dp
/** Larger type needs more. */
private val TvSourceMaxWidth = 320.dp

private fun fieldWidth(pane: Dp): Dp = (pane * 0.24f).coerceIn(220.dp, 320.dp)

/** The most room the pill takes with its field, and some to keep clear of it. */
internal fun pillRoom(pane: Dp): Dp = SourceMaxWidth + fieldWidth(pane) + 40.dp

/** A little lighter than the navigation's, for the foot of the hero is all but black. */
private val PillGlass = lerp(Palette.glass, Color.White, 0.08f)

/** The same where nothing is blurred behind it, for the buttons that stand beside a TV's pill. */
internal val PillFill = PillGlass.copy(alpha = GlassAlone)

/** How it looks over the hero, with what the [backdrop] keeps blurred behind it. */
@Composable
internal fun Modifier.pillGlass(backdrop: Backdrop?): Modifier = glass(backdrop, PillGlass)

/** How it looks on the page: clear glass. Only the page's glow is behind it, which is blurred already. */
internal fun Modifier.pillPlain(): Modifier = clip(CircleShape).background(Color.White.copy(alpha = 0.08f)).litEdge()

/**
 * The source Home shows and the search of it: one pill made like the navigation's. [surface] is its background and edge.
 * A phone fills its width and has a button for the search, which opens the search page; so has a TV, where typing in a
 * field takes the whole screen anyway.
 */
@Composable
internal fun SourcePill(
    current: ProviderDto?,
    onSource: () -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    /** Searches [current], or without a text opens the search page for it. */
    onSearch: (String) -> Unit,
    surface: Modifier,
    modifier: Modifier = Modifier,
) {
    val pane = LocalCatalogLayout.current.width
    val tv = LocalTv.current
    val phone = pane < PillFieldWidth && !tv
    // Large text makes it higher.
    Row(
        modifier.then(if (phone) Modifier.fillMaxWidth() else Modifier).heightIn(min = PillHeight).height(IntrinsicSize.Min).then(surface),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Segment(
            "Source: ${current?.name ?: "none chosen"}. Change source", onSource,
            if (phone) Modifier.weight(1f) else Modifier.widthIn(max = if (tv) TvSourceMaxWidth else SourceMaxWidth).tvRemembersFocus("source"),
        ) {
            Row(
                Modifier.padding(start = if (tv) 8.dp else 6.dp, end = if (tv) 14.dp else 10.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SourceIcon(current, size = 28.dp, round = true)
                Text(
                    current?.name ?: "Choose a source", style = MaterialTheme.typography.titleMedium, color = Palette.text,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = phone),
                )
                Icon(Lucide.ChevronDown, null, tint = Palette.onGlass, modifier = Modifier.size(20.dp))
            }
        }
        if (current != null) {
            Box(Modifier.size(1.dp, 20.dp).background(Color.White.copy(alpha = 0.14f)))
            if (phone || tv) Segment("Search ${current.name}", { onSearch("") }, Modifier.width(56.dp).tvRemembersFocus("search-source")) {
                Icon(Lucide.Search, null, tint = Palette.text, modifier = Modifier.size(22.dp))
            }
            else PillField(current.name, query, onQuery, onSearch, Modifier.width(fieldWidth(pane)))
        }
    }
}

/** A part of the pill that can be pressed. All of its height takes the press, and what lights up is a pill inside it. */
@Composable
private fun Segment(description: String, onClick: () -> Unit, modifier: Modifier, content: @Composable () -> Unit) {
    val presses = remember { MutableInteractionSource() }
    val focused by presses.collectIsFocusedAsState()
    val ring = when {
        !focused -> Modifier
        LocalTv.current -> Modifier.border(3.dp, Palette.accent, CircleShape).border(5.dp, Palette.bg, CircleShape)
        else -> Modifier.border(2.dp, Palette.accent, CircleShape)
    }
    Box(
        modifier.fillMaxHeight().clickable(presses, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
            .padding(if (LocalTv.current) 2.dp else 4.dp).clip(CircleShape).indication(presses, ripple()).then(ring),
        contentAlignment = Alignment.Center,
        propagateMinConstraints = false,
    ) { content() }
}

@Composable
private fun PillField(source: String, query: String, onQuery: (String) -> Unit, onSearch: (String) -> Unit, modifier: Modifier) {
    val state = remember { MutableInteractionSource() }
    val focused by state.collectIsFocusedAsState()
    val search = { if (query.isNotBlank()) onSearch(query.trim()) }
    BasicTextField(
        value = query,
        onValueChange = onQuery,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = Palette.text),
        cursorBrush = SolidColor(Palette.accent),
        interactionSource = state,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { search() }),
        modifier = modifier.fillMaxHeight().semantics { contentDescription = "Search $source" },
        decorationBox = { text ->
            Row(
                Modifier.padding(4.dp).clip(CircleShape)
                    .then(if (focused) Modifier.background(Color.White.copy(alpha = 0.07f)).border(1.dp, Palette.accent, CircleShape) else Modifier)
                    .padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Lucide.Search, null, tint = Palette.onGlass, modifier = Modifier.size(20.dp))
                Box(Modifier.weight(1f).padding(horizontal = 10.dp), contentAlignment = Alignment.CenterStart) {
                    if (query.isEmpty()) Text("Search $source", style = MaterialTheme.typography.bodyLarge, color = Palette.onGlass, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    text()
                }
                if (query.isNotEmpty()) FieldButton(Lucide.X, "Clear search", Color.Transparent, Palette.onGlass) { onQuery("") }
                if (query.isNotBlank()) FieldButton(Lucide.ArrowRight, "Submit search", Palette.accent, Palette.accentInk, search)
            }
        },
    )
}

@Composable
private fun FieldButton(icon: ImageVector, description: String, fill: Color, color: Color, onClick: () -> Unit) {
    Box(
        Modifier.size(40.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).padding(4.dp).background(fill, CircleShape),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, description, tint = color, modifier = Modifier.size(18.dp)) }
}
