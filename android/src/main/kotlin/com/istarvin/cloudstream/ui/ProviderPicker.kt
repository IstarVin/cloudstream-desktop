package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.sp
import coil3.compose.SubcomposeAsyncImage
import desktop.api.ProviderDto

/** A source's own icon. A [round] one fills its circle. */
@Composable
internal fun SourceIcon(provider: ProviderDto?, size: Dp = 40.dp, round: Boolean = false) {
    Box(
        Modifier.size(size).clip(if (round) CircleShape else RoundedCornerShape(10.dp)).background(if (round) Palette.surface3 else SheetFill),
        contentAlignment = Alignment.Center,
    ) {
        val fallback: @Composable () -> Unit = {
            Icon(Lucide.Layers, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(if (round) size * 0.64f else 22.dp))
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
    onLocal: () -> Unit,
) {
    val tv = LocalTv.current
    // How far the list's rows stay from the sheet's sides.
    val edge = 8.dp
    var query by rememberSaveable { mutableStateOf("") }
    // Keep persisted selections visible even if the installed sources have changed.
    val filters = remember(providers, categories) {
        ContentTypes.groups.filter { g -> g.id in categories || providers.any { ContentTypes.matches(it.types, g.id) } }
    }
    val shown = remember(providers, categories, query) { filterSources(providers, categories, query) }
    val waiting = remember(providers, categories, query) { sourcesWaitForFilter(providers, categories, query) }
    // A remote starts on the source in use, or the first one the filters leave. While the list waits, on the first type.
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
        initialFocus = startFocus.takeIf { startName != null || waiting },
    ) {
        Column(Modifier.fillMaxWidth().heightIn(max = 720.dp).semantics { paneTitle = "Choose a source" }) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RemoteTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Find a source or plugin…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Lucide.Search, null) },
                    // A remote can't reach a button inside the field.
                    trailingIcon = if (tv || query.isEmpty()) null else ({
                        IconButton(onClick = { query = "" }) { Icon(Lucide.X, "Clear search", modifier = Modifier.size(20.dp)) }
                    }),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        keyboard?.hide()
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier.weight(1f).focusRequester(field).semantics { contentDescription = "Find a source by name, plugin or language" },
                    shape = CircleShape,
                    colors = findFieldColors(),
                )
                if (!tv) IconButton(onClick = onDismiss, modifier = Modifier.size(56.dp).background(SheetFill, CircleShape)) {
                    Icon(Lucide.X, "Close source picker", modifier = Modifier.size(20.dp))
                }
            }
            // A sheet stands on the bottom edge, so a longer list would push the chips up from under a finger. It keeps the
            // height that all the sources would give it: the chips and the count, then the rows,
            // whose two lines grow with the font. Android scales large sizes less, so the scale is that of a size like theirs.
            val row = 22.dp + with(LocalDensity.current) { 14.sp.toDp() } * (44f / 14f)
            val reserved = if (tv) 0.dp else 108.dp + row * providers.size
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f, fill = false).heightIn(min = reserved).fillMaxWidth().selectableGroup(),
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
                                    val focus = when (group.id) {
                                        filters.firstOrNull { it.id in categories }?.id -> Modifier.focusRequester(chosen)
                                        filters.first().id -> if (waiting) Modifier.focusRequester(startFocus) else Modifier
                                        else -> Modifier
                                    }
                                    val active = group.id in categories
                                    TypeChip(
                                        group.label, contentTypeIcon(group.id), active,
                                        { onCategories(if (active) categories - group.id else categories + group.id) }, focus,
                                    )
                                }
                            }
                        }
                        // The reset stands at the end of the line. On a TV it sits after the count, where a remote finds it on the
                        // way down from the chips. The line is as high without it, so that nothing moves when it comes.
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                if (waiting) "Choose a type or search to see sources"
                                else "${shown.size} ${if (shown.size == 1) "source" else "sources"}${if (hasFilters) " matching" else " available"}",
                                style = MaterialTheme.typography.bodySmall,
                                color = Palette.muted,
                                modifier = Modifier.weight(1f, fill = !tv).semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (hasFilters) TextButton(
                                shape = MaterialTheme.shapes.control,
                                onClick = {
                                    // The button goes with the filters; a remote moves to the field.
                                    if (tv) field.requestFocus()
                                    query = ""
                                    onCategories(emptySet())
                                },
                                // Its words end where the row does.
                                modifier = (if (tv) Modifier else Modifier.offset(x = 12.dp)).tvFocusIndicator(),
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
                if (shown.isEmpty() && !waiting) item(key = "empty") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp - edge, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(if (providers.isEmpty()) "No home sources available" else "No matching sources", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (providers.isEmpty()) "Turn on a plugin with a home page to start browsing."
                            else if (query.isNotBlank()) "Try another name, plugin or language, or reset your filters."
                            else "Try another content type, or search by name.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = Palette.muted,
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            // One quiet line: these leave the picker, which is here to choose a source. Their icons line up with the chips.
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ManageLink(Lucide.Puzzle, "Manage plugins", onManage)
                ManageLink(Lucide.HardDrive, if (providers.any { it.name == LOCAL_SOURCE }) "Manage local files" else "Add local files", onLocal)
            }
            // The sheet draws to the bottom edge on a phone.
            if (!tv) Spacer(Modifier.navigationBarsPadding())
        }
    }
}

@Composable
private fun ManageLink(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier.clip(MaterialTheme.shapes.medium).tvFocusIndicator(MaterialTheme.shapes.medium).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Icon(icon, null, tint = Palette.muted, modifier = Modifier.size(16.dp))
        Text(label, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
    }
}

/** Where [provider] is from: a language, or for the files themselves where those are. */
@Composable
private fun sourceOrigin(provider: ProviderDto): String =
    if (provider.name != LOCAL_SOURCE) sourceLanguage(provider.lang) else if (LocalOnDevice.current) "On this ${deviceNoun()}" else "On the server"

@Composable
private fun SourceRow(provider: ProviderDto, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .background(if (selected) ChosenFill else Color.Transparent)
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
                "${sourceOrigin(provider)} · ${ContentTypes.labels(provider.types)}",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        // Reserve the selection indicator's space so long names wrap consistently.
        Box(Modifier.size(20.dp)) { if (selected) Icon(Lucide.Check, null, tint = Palette.accent, modifier = Modifier.size(20.dp)) }
    }
}

private fun contentTypeIcon(id: String): ImageVector = when (id) {
    "anime" -> Lucide.Sparkles
    "movies" -> Lucide.Film
    "series" -> Lucide.Tv
    "drama" -> Lucide.Drama
    "cartoons" -> Lucide.Smile
    "documentaries" -> Lucide.Clapperboard
    "live" -> Lucide.Radio
    "torrent" -> Lucide.Download
    "adult" -> Lucide.Shield
    else -> Lucide.Ellipsis
}

/** A content type to filter by, with its icon: in the source picker and over search results. */
@Composable
internal fun TypeChip(label: String, icon: ImageVector, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    // Material keeps a 48dp touch target around the compact chip.
    // The label and width stay stable when selection changes.
    FilterChip(
        selected = selected,
        onClick = onClick,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        leadingIcon = { Icon(icon, null, modifier = Modifier.size(16.dp)) },
        shape = MaterialTheme.shapes.large,
        colors = FilterChipDefaults.filterChipColors(
            containerColor = SheetFill,
            labelColor = MaterialTheme.colorScheme.onSurface,
            iconColor = MaterialTheme.colorScheme.onSurfaceVariant,
            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSurface,
            selectedLeadingIconColor = MaterialTheme.colorScheme.primary,
        ),
        border = FilterChipDefaults.filterChipBorder(
            enabled = true,
            selected = selected,
            borderColor = MaterialTheme.colorScheme.outlineVariant,
            selectedBorderColor = MaterialTheme.colorScheme.primary,
            selectedBorderWidth = 1.dp,
        ),
        modifier = modifier.tvFocusIndicator(),
    )
}
