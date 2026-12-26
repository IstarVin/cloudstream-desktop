package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SmartDisplay
import androidx.compose.material.icons.rounded.Theaters
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.SubcomposeAsyncImage
import desktop.api.ProviderDto

/** A source's own icon. A [round] one fills its circle. */
@Composable
internal fun SourceIcon(provider: ProviderDto?, size: Dp = 40.dp, round: Boolean = false) {
    Box(
        Modifier.size(size).clip(if (round) CircleShape else RoundedCornerShape(10.dp)).background(if (round) Palette.surface3 else Palette.surface2),
        contentAlignment = Alignment.Center,
    ) {
        val fallback: @Composable () -> Unit = {
            Icon(Icons.Rounded.Layers, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(if (round) 18.dp else 22.dp))
        }
        val request = imageRequest(provider?.iconUrl)
        if (request == null) fallback() else SubcomposeAsyncImage(
            model = request,
            contentDescription = null,
            modifier = Modifier.size(if (round) size else size - 8.dp),
            loading = { fallback() },
            error = { fallback() },
        )
    }
}

/** A TV's way to the sources; touch screens have [SourcePill]. */
@Composable
fun SourceSelector(current: ProviderDto?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = Palette.surface2,
        contentColor = Palette.text,
        modifier = modifier.heightIn(min = 48.dp).tvFocusIndicator().semantics { contentDescription = "Source: ${current?.name ?: "none chosen"}. Change source" },
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SourceIcon(current, size = 32.dp)
            Column(Modifier.weight(1f)) {
                Text(current?.name ?: "Choose a source", style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    current?.let { sourceLanguage(it.lang) + " · Change source" } ?: "Browse installed plugins",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            Icon(Icons.Rounded.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Category chips are independent toggles, just like the web source picker: a field, the list and a way to the plugins. */
@Composable
fun ProviderPicker(
    providers: List<ProviderDto>,
    selected: String?,
    categories: Set<String>,
    onCategories: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
    onPick: (String) -> Unit,
    onManage: () -> Unit,
) {
    val tv = LocalTv.current
    // How far the list's rows stay from the sheet's sides.
    val edge = if (tv) 12.dp else 8.dp
    var query by rememberSaveable { mutableStateOf("") }
    // Keep persisted selections visible even if the installed sources have changed.
    val filters = remember(providers, categories) {
        ContentTypes.groups.filter { g -> g.id in categories || providers.any { ContentTypes.matches(it.types, g.id) } }
    }
    val shown = remember(providers, categories, query) { filterSources(providers, categories, query) }
    // A remote starts on the source in use, or the first one the filters leave.
    val start = shown.indexOfFirst { it.name == selected }.coerceAtLeast(0)
    val startName = shown.getOrNull(start)?.name
    val startFocus = remember { FocusRequester() }
    val field = remember { FocusRequester() }
    // The filters are the list's first item, so this leaves one source in view above the current one.
    val listState = rememberLazyListState(if (tv && start > 1) start else 0)
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val hasFilters = categories.isNotEmpty() || query.isNotBlank()
    var opened by remember { mutableStateOf(true) }
    LaunchedEffect(query, categories) {
        if (!opened) listState.scrollToItem(0)
        opened = false
    }

    AdaptiveSheet(
        onDismissRequest = onDismiss,
        sheetGesturesEnabled = false,
        initialFocus = startFocus.takeIf { startName != null },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).semantics { paneTitle = "Choose a source" }) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = if (tv) 20.dp else 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                RemoteTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Find a source or plugin…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Palette.muted) },
                    // A remote can't reach a button inside the field.
                    trailingIcon = if (tv || query.isEmpty()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(Icons.Rounded.Cancel, "Clear search", modifier = Modifier.size(20.dp)) }
                    }),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier.weight(1f).focusRequester(field).semantics { contentDescription = "Find a source by name, plugin or language" },
                )
                if (!tv) IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, "Close source picker") }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false).fillMaxWidth().selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                contentPadding = PaddingValues(start = edge, end = edge, top = 4.dp, bottom = 8.dp),
            ) {
                item(key = "filters") {
                    Column(Modifier.padding(horizontal = 20.dp - edge)) {
                        if (filters.isNotEmpty()) {
                            val chosen = remember { FocusRequester() }
                            Row(
                                Modifier.horizontalScroll(rememberScrollState())
                                    .focusProperties { if (filters.any { it.id in categories }) onEnter = { chosen.requestFocus() } }.focusGroup(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                filters.forEach { group ->
                                    val first = group.id == filters.firstOrNull { it.id in categories }?.id
                                    SourceCategoryChip(group, categories, onCategories, if (first) Modifier.focusRequester(chosen) else Modifier)
                                }
                            }
                        }
                        // The reset sits after the count, where a remote finds it on the way down from the chips.
                        Row(Modifier.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                "${shown.size} ${if (shown.size == 1) "source" else "sources"}${if (hasFilters) " matching" else " available"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Palette.muted,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (hasFilters) TextButton(
                                shape = MaterialTheme.shapes.control,
                                onClick = {
                                    // The button goes with the filters; a remote moves to the field.
                                    if (tv) field.requestFocus()
                                    query = ""
                                    onCategories(emptySet())
                                },
                                modifier = Modifier.tvFocusIndicator(),
                            ) { Text("Reset filters") }
                        }
                    }
                }
                items(shown, key = { it.name }, contentType = { "source" }) { provider ->
                    SourceRow(
                        provider, selected = provider.name == selected,
                        modifier = if (provider.name == startName) Modifier.focusRequester(startFocus) else Modifier,
                    ) {
                        keyboard?.hide()
                        onPick(provider.name)
                    }
                }
                if (shown.isEmpty()) item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp - edge, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (providers.isEmpty()) "No home sources available" else "No matching sources", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (providers.isEmpty()) "Turn on a plugin with a home page to start browsing."
                            else if (query.isNotBlank()) "Try another name, plugin or language, or reset your filters."
                            else "Try another content type, or reset your filters to see every source.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.muted,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                // Further from the foot on a touch screen, clear of the sheet's round corners.
                Modifier.fillMaxWidth().padding(start = edge, end = edge, top = 4.dp, bottom = if (tv) 4.dp else 8.dp).clip(MaterialTheme.shapes.medium)
                    .tvFocusIndicator(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onManage)
                    .heightIn(min = 48.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Icon(Icons.Rounded.Extension, null, tint = Palette.muted, modifier = Modifier.size(20.dp))
                Text("Manage plugins", style = MaterialTheme.typography.labelLarge)
            }
            // The sheet draws to the bottom edge on a phone.
            if (!tv) Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun SourceRow(provider: ProviderDto, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(if (!selected) Color.Transparent else if (LocalTv.current) Palette.accentSoft else ChosenFill)
            .tvFocusIndicator(MaterialTheme.shapes.medium)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SourceIcon(provider)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(provider.name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${sourceLanguage(provider.lang)} · ${ContentTypes.labels(provider.types)}",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Reserve the selection indicator's space so long names wrap consistently.
        Box(Modifier.size(20.dp)) { if (selected) Icon(Icons.Rounded.Check, null, tint = Palette.accent, modifier = Modifier.size(20.dp)) }
    }
}

private fun contentTypeIcon(id: String): ImageVector = when (id) {
    "anime" -> Icons.Rounded.PlayArrow
    "movies" -> Icons.Rounded.Movie
    "series" -> Icons.Rounded.Tv
    "drama" -> Icons.Rounded.Theaters
    "cartoons" -> Icons.Rounded.SmartDisplay
    "documentaries" -> Icons.Rounded.VideoLibrary
    "live" -> Icons.AutoMirrored.Rounded.TrendingUp
    "torrent" -> Icons.Rounded.Download
    "adult" -> Icons.Rounded.Person
    else -> Icons.Rounded.LiveTv
}

@Composable
private fun SourceCategoryChip(group: ContentTypes.Group, categories: Set<String>, onCategories: (Set<String>) -> Unit, modifier: Modifier) {
    val active = group.id in categories
    // Material keeps a 48dp touch target around the compact chip.
    // The label and width stay stable when selection changes.
    FilterChip(
        selected = active,
        onClick = { onCategories(if (active) categories - group.id else categories + group.id) },
        label = { Text(group.label, style = MaterialTheme.typography.labelMedium) },
        leadingIcon = { Icon(contentTypeIcon(group.id), null, modifier = Modifier.size(16.dp)) },
        shape = MaterialTheme.shapes.large,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            labelColor = MaterialTheme.colorScheme.onSurface,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = active,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
            selectedBorderColor = MaterialTheme.colorScheme.primary,
            selectedBorderWidth = 1.dp,
        ),
        modifier = modifier.tvFocusIndicator(),
    )
}
