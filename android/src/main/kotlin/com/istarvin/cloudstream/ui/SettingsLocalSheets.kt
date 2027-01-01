package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import desktop.api.LocalLibraryDto
import desktop.api.LocalMatchDto
import desktop.api.LocalMatchRequest
import desktop.api.LocalPlaceDto
import desktop.api.LocalTitleDto
import kotlinx.coroutines.CancellationException

/** A sheet with a list between its heading and its buttons, which stay where they are whatever is in the list. */
@Composable
private fun ListSheet(title: String, about: String, onDismiss: () -> Unit, initialFocus: FocusRequester? = null, content: @Composable ColumnScope.() -> Unit) {
    AdaptiveSheet(onDismiss, sheetGesturesEnabled = false, initialFocus = initialFocus) {
        Column(Modifier.fillMaxWidth().heightIn(max = 640.dp).padding(top = 20.dp, bottom = 12.dp).navigationBarsPadding()) {
            Text(title, Modifier.padding(horizontal = 20.dp).semantics { heading() }, style = MaterialTheme.typography.titleLarge)
            Text(
                about, Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            content()
        }
    }
}

private fun Modifier.listArea() = heightIn(max = 400.dp).fillMaxHeight().fillMaxWidth()

@Composable
private fun Problem(text: String?) {
    if (text != null) Text(
        text, Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Assertive },
        color = Palette.danger, style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun Buttons(content: @Composable () -> Unit) =
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 20.dp, top = 8.dp), Arrangement.spacedBy(8.dp, Alignment.End), Alignment.CenterVertically) { content() }

/** Looks through the server's folders for one to add to the library. */
@Composable
internal fun FolderSheet(vm: SettingsViewModel, library: LocalLibraryDto, onDismiss: () -> Unit) {
    val local = vm.local
    val tv = LocalTv.current
    var place by remember { mutableStateOf<LocalPlaceDto?>(null) }
    /** What to open, null for where to start; each [turn] asks. */
    var wanted by remember { mutableStateOf<String?>(null) }
    var turn by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var adding by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    /** There is a list of places to go back to. */
    var severalPlaces by remember { mutableStateOf(false) }
    var kind by rememberSaveable { mutableStateOf(LocalKind.Auto) }
    val rows = rememberLazyListState()
    val start = remember { FocusRequester() }
    /** The row a remote is put on: the folder that was left, or the first. */
    var startAt by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(turn) {
        loading = true
        error = null
        val left = place?.location
        try {
            val found = local.browse(wanted)
            if (wanted == null) severalPlaces = found.location == null
            val up = found.location != null && (found.parent != null || severalPlaces)
            val back = found.folders.indexOfFirst { it.location == left }
            startAt = if (back >= 0) left else if (up) UP else found.folders.firstOrNull()?.location
            place = found
            loading = false
            rows.scrollToItem(if (back > 0) back else 0)
            if (tv && startAt != null) {
                repeat(2) { withFrameNanos { } }
                start.requestFocus()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.userMessage()
            loading = false
        }
    }
    fun open(at: String?) { wanted = at; turn++ }

    val here = place?.location
    val added = library.folders.any { it.location == here }
    ListSheet("Add a folder", here ?: "Folders on the server", onDismiss) {
        LazyColumn(Modifier.weight(1f, fill = false).listArea().alpha(if (loading && place != null) 0.6f else 1f), rows, contentPadding = ListPadding) {
            val now = place ?: return@LazyColumn
            fun focus(location: String) = if (location == startAt) Modifier.focusRequester(start) else Modifier
            if (here != null && (now.parent != null || severalPlaces)) item("up") {
                FolderRow(Lucide.CornerLeftUp, now.parent?.let { "Up to ${folderName(it)}" } ?: "All places", focus(UP), Palette.muted) { open(now.parent) }
            }
            items(now.folders, key = { it.location }) { f -> FolderRow(Lucide.Folder, f.name, focus(f.location)) { open(f.location) } }
            if (now.folders.isEmpty()) item("none") {
                Text(
                    if (here == null) "The server has no folder it may use. Set local.roots in its config.toml." else "No folders in here.",
                    Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
                )
            }
        }
        Problem(error)
        Text("What is in it", Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
        val chosen = remember { FocusRequester() }
        Row(
            Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = if (tv) 8.dp else 0.dp)
                .focusProperties { onEnter = { chosen.requestFocus() } }.focusGroup(),
            Arrangement.spacedBy(8.dp),
        ) {
            LocalKind.entries.forEach { PillChip(it.label, it == kind, { kind = it }, if (it == kind) Modifier.focusRequester(chosen) else Modifier, fill = SheetFill) }
        }
        Buttons {
            TextButton(onDismiss, Modifier.tvFocusIndicator()) { Text("Cancel") }
            val ready = here != null && !added && !adding && !loading
            Button(
                {
                    if (here == null || !ready) return@Button
                    adding = true
                    error = null
                    local.change({ error = it; adding = false }, onDismiss) { addLocalFolder(here, kind.id) }
                },
                Modifier.weight(1f, fill = false).tvFocusIndicator(CircleShape, onAccent = true), enabled = ready || adding,
            ) { Text(if (adding) "Adding…" else if (added) "Already added" else if (here != null) "Add ${folderName(here)}" else "Add", maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

private const val UP = ".."
private val ListPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)

/** The last part of a server's path, whichever way its slashes lean. */
internal fun folderName(path: String): String = path.split('/', '\\').lastOrNull { it.isNotEmpty() } ?: path

@Composable
private fun FolderRow(icon: ImageVector, name: String, modifier: Modifier, color: Color = Palette.text, onClick: () -> Unit) {
    Row(
        modifier.fillMaxWidth().clip(SheetRowShape).tvFocusIndicator(SheetRowShape).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(20.dp), tint = Palette.muted)
        Text(name, style = MaterialTheme.typography.bodyLarge, color = color, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Picks which of TMDB's entries [title] is. */
@Composable
internal fun MatchSheet(title: LocalTitleDto, local: LocalController, onDismiss: () -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<Load<List<LocalMatchDto>>>(Load.Loading) }
    /** What is being saved. */
    var working by remember { mutableStateOf<LocalMatchRequest?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val keyboard = LocalSoftwareKeyboardController.current
    val field = remember { FocusRequester() }
    LaunchedEffect(title.id, query) {
        found = Load.Loading
        error = null
        found = try {
            Load.Ok(local.candidates(title.id, query))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Load.Failed(e.userMessage())
        }
    }
    fun pick(what: LocalMatchRequest) {
        if (working != null) return
        working = what
        error = null
        local.match(title.id, what, { error = it; working = null }, onDismiss)
    }
    ListSheet("Which ${if (title.show) "show" else "movie"} is “${title.name}”?", title.file, onDismiss, field) {
        RemoteTextField(
            text, { text = it.replace("\n", "").take(200); if (text.isBlank()) query = "" },
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).focusRequester(field).semantics { contentDescription = "Search TMDB" },
            placeholder = { Text("Name, TMDB link or IMDb id", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            leadingIcon = { Icon(Lucide.Search, null) }, singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); query = text.trim() }),
            shape = CircleShape, colors = findFieldColors(),
        )
        val results = found
        LazyColumn(Modifier.weight(1f, fill = false).listArea().padding(top = 8.dp), contentPadding = ListPadding) {
            when {
                results is Load.Ok && results.value.isNotEmpty() -> items(results.value, key = { it.tmdbId }) { m ->
                    MatchRow(m, current = m.tmdbId == title.found?.tmdbId, busy = working?.tmdbId == m.tmdbId) { pick(LocalMatchRequest(m.tmdbId)) }
                }
                results !is Load.Failed -> item("words") {
                    Text(
                        if (results is Load.Ok) "TMDB has nothing under that name. Try another spelling, or paste a link from themoviedb.org." else "Searching…",
                        Modifier.padding(12.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
                    )
                }
            }
        }
        Problem(error ?: (results as? Load.Failed)?.message)
        Buttons {
            if (title.match == LocalMatch.PICKED || title.match == LocalMatch.NONE) TextButton({ pick(LocalMatchRequest(again = true)) }, Modifier.tvFocusIndicator()) { Text("Match by name") }
            if (title.match != LocalMatch.NONE) TextButton({ pick(LocalMatchRequest()) }, Modifier.tvFocusIndicator()) { Text("Not on TMDB") }
            TextButton(onDismiss, Modifier.tvFocusIndicator()) { Text("Cancel") }
        }
    }
}

@Composable
private fun MatchRow(m: LocalMatchDto, current: Boolean, busy: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(SheetRowShape).background(if (current) ChosenFill else Color.Transparent).tvFocusIndicator(SheetRowShape)
            .selectable(current, role = Role.RadioButton, onClick = onClick).padding(8.dp),
        Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
    ) {
        PosterTile(m.poster, Lucide.Film, 52.dp)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Text(named(m.name, m.year), style = MaterialTheme.typography.titleSmall)
            m.plot?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        // The room is kept, so that the words wrap the same whichever is chosen.
        Box(Modifier.size(20.dp)) {
            if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else if (current) Icon(Lucide.Check, null, Modifier.size(20.dp), tint = Palette.accent)
        }
    }
}
