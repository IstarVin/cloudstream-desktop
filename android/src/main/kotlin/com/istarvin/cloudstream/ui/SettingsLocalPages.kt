package com.istarvin.cloudstream.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import coil3.compose.AsyncImage
import com.istarvin.cloudstream.data.ServerSettings
import desktop.api.LocalFolderChange
import desktop.api.LocalFolderDto
import desktop.api.LocalLibraryDto
import desktop.api.LocalTitleDto
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive

/** The page for the source "Local", a page for each of its folders, and one for which of TMDB's entries its titles are. */
@Composable
internal fun LocalPages(place: SettingsPlace, vm: SettingsViewModel, actions: SettingsActions) {
    val local = vm.local
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(local, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                local.refresh()
                delay(15_000)
            }
        }
    }
    val part = place.part
    val folder = part?.let(LocalPart::folderIn)
    when {
        part == null -> LocalPage(place, vm, actions)
        folder != null -> LocalFolderPage(folder, vm, actions)
        else -> LocalTitlesPage(part, vm)
    }
}

/** The library once it is in: its shape until then, or why it isn't. */
private fun LazyListScope.whenRead(vm: SettingsViewModel, content: LazyListScope.(LocalLibraryDto) -> Unit) {
    when (val library = vm.local.library) {
        Load.Loading -> block("loading") { SettingsPlaceholder() }
        is Load.Failed -> block("problem") { RetryNotice("Couldn't load the folders", library.message, vm.retrying, vm::retry) }
        is Load.Ok -> library.value?.let { content(it) } ?: block("old") { Notice("This server can't show its own files yet.", "Update it to add folders with movies and shows.") }
    }
}

@Composable
private fun LocalPage(place: SettingsPlace, vm: SettingsViewModel, actions: SettingsActions) {
    val local = vm.local
    val onDevice = LocalOnDevice.current
    val device = deviceNoun()
    var browsing by rememberSaveable { mutableStateOf(false) }
    val pick = rememberFolderPicker(vm)
    val library = (local.library as? Load.Ok)?.value
    SettingsPageFrame(SettingsPage.Local.title) {
        whenRead(vm) { l ->
            longGroup(
                l.folders, { "folder:${it.id}" }, label = "Folders", detail = "${l.folders.size}".takeIf { l.folders.isNotEmpty() },
                note = "Movies and shows in these folders make up the source “Local”, which you choose on Home like any other. Files are only read, never changed.",
                after = listOf({
                    ActionRow(
                        if (l.folders.isEmpty()) "Add your first folder" else "Add another folder", lead = { IconTile(null, Lucide.Plus) },
                        help = if (onDevice) "It is a folder on this $device, or on a card or drive in it." else "It is a folder on the computer that runs the server.",
                    ) { if (l.browsable) browsing = true else pick() }
                }),
            ) { f ->
                LinkRow(
                    f.name, Modifier.tvRemembersFocus("folder:${f.id}"), help = folderState(f), helpTone = if (f.error == null) Tone.Plain else Tone.Danger,
                    lead = { IconTile(null, Lucide.Folder) },
                ) { actions.open(place.copy(part = LocalPart.folder(f.id))) }
            }
            val s = (vm.settings as? Load.Ok)?.value
            if (l.folders.isNotEmpty()) block("read") {
                SettingsGroup {
                    row {
                        val last = l.folders.maxOf { it.scannedAt }
                        ActionRow(
                            "Look for changes", busy = l.scanning,
                            help = if (l.scanning) "Reading the folders…"
                            else (if (last == 0L) "Not read yet" else "Last read ${ago(last)}") + ". The ${if (onDevice) "app" else "server"} also looks when it starts and every six hours.",
                        ) { local.change { scanLocal() } }
                    }
                    if (s != null && l.folders.size > 1) row {
                        SwitchRow("Recently added", s.localRecent, help = "Starts the source's Home with what is new in any folder.") { on ->
                            vm.save("local_recent", JsonPrimitive(on), local::announce) { it.copy(localRecent = on) }
                        }
                    }
                }
            }
            if (s != null) block("tmdb") { TmdbGroup(l, s, vm) { actions.open(place.copy(part = it)) } }
        }
    }
    if (browsing && library != null) FolderSheet(vm, library) { browsing = false }
}

/** Opens Android's own picker, for the folders of this device. */
@Composable
private fun rememberFolderPicker(vm: SettingsViewModel): () -> Unit {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        try {
            // For good, and not just until the device restarts.
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            vm.local.change { addLocalFolder(tree.toString(), LocalKind.Auto.id) }
        } catch (_: SecurityException) {
            vm.tell("That folder can't be read. Pick another one.")
        }
    }
    // Many TVs have no picker.
    return { try { pick.launch(null) } catch (_: ActivityNotFoundException) { vm.tell("This device has no way to pick a folder.") } }
}

private fun folderState(f: LocalFolderDto): String = f.error
    ?: (listOfNotNull(if (f.scannedAt == 0L) "Not read yet" else count(f.titles, "title"), "Not on Home".takeIf { !f.onHome }).joinToString(" · ") + if (f.location.isEmpty()) "" else "\n${f.location}")

@Composable
private fun TmdbGroup(l: LocalLibraryDto, s: ServerSettings, vm: SettingsViewModel, onOpen: (part: String) -> Unit) {
    val local = vm.local
    val own = if (LocalOnDevice.current) "app" else "server"
    val reread: () -> Unit = { local.change { local() } }
    SettingsGroup(
        label = "Details from TMDB",
        note = "Posters, descriptions and episode names come from TMDB (themoviedb.org). This product uses the TMDB API but is not endorsed or certified by TMDB.",
    ) {
        row {
            SwitchRow("Look titles up", s.localTmdb, help = "Sends the names of your movies and shows to TMDB. Without it they keep the names of their files.") { on ->
                vm.save("local_tmdb", JsonPrimitive(on), reread) { it.copy(localTmdb = on) }
            }
        }
        if (!s.localTmdb) return@SettingsGroup
        if (l.folders.isNotEmpty() && l.tmdb.key != "none") {
            row {
                val t = l.tmdb
                LinkRow(
                    "Titles to check", Modifier.tvRemembersFocus("titles:check"), helpTone = if (t.error == null) Tone.Plain else Tone.Warning,
                    help = t.error ?: when {
                        t.left > 0 -> "Looking up ${count(t.left, "title")}…"
                        t.unsure > 0 -> "${t.unsure}. TMDB has nothing like them, or several that fit."
                        else -> "Every title has its entry."
                    },
                ) { onOpen(LocalPart.CHECK) }
            }
            row { LinkRow("All titles", Modifier.tvRemembersFocus("titles:all"), help = "To change one that was taken for something else.") { onOpen(LocalPart.ALL) } }
        }
        row {
            ChoiceRow("Language", languageOptions(s.localTmdbLanguage), s.localTmdbLanguage, ::languageName) { code ->
                vm.save("local_tmdb_language", JsonPrimitive(code), reread) { it.copy(localTmdbLanguage = code) }
            }
        }
        row {
            TextRow(
                "API key", s.localTmdbKey, secret = true, maxLength = 400, accept = { true },
                shown = when {
                    s.localTmdbKey.isNotBlank() -> "Your own"
                    l.tmdb.key == "none" -> "Needed. This $own came without a key, so nothing is looked up yet."
                    else -> "The $own's own"
                },
                help = (if (l.tmdb.key == "none") "Get one for free at" else "You can use your own, free from") + " themoviedb.org/settings/api.",
            ) { key -> vm.save("local_tmdb_key", JsonPrimitive(key.trim()), reread) { it.copy(localTmdbKey = key.trim()) } }
        }
    }
}

@Composable
private fun LocalFolderPage(id: Long, vm: SettingsViewModel, actions: SettingsActions) {
    val local = vm.local
    val tv = LocalTv.current
    val folders = (local.library as? Load.Ok)?.value?.folders.orEmpty()
    val at = folders.indexOfFirst { it.id == id }
    val folder = folders.getOrNull(at)
    var removing by rememberSaveable { mutableStateOf(false) }
    fun change(change: LocalFolderChange) = local.change { changeLocalFolder(id, change) }
    SettingsPageFrame(folder?.name ?: "Folder", intro = folder?.location?.ifEmpty { null }) {
        whenRead(vm) {
            if (folder == null) return@whenRead block("gone") { Notice("This folder is no longer in the library.") }
            folder.error?.let { block("error") { Notice(it, "Its titles stay until it can be read again.", danger = true) } }
            block("what") {
                SettingsGroup {
                    row { TextRow("Name", folder.name, help = "Also the heading of its section on Home.", maxLength = 80) { change(LocalFolderChange(name = it)) } }
                    row {
                        val kind = LocalKind.of(folder.kind)
                        ChoiceRow(
                            "What is in it", LocalKind.entries, kind, { it.label },
                            help = if (kind == LocalKind.Other) "Each video stands by itself under its file's name."
                            else "Shows are told by season and episode numbers. Say which it is if that goes wrong.",
                        ) { change(LocalFolderChange(kind = it.id)) }
                    }
                }
            }
            block("home") {
                SettingsGroup(label = "On Home") {
                    row { SwitchRow("Show as a section", folder.onHome, help = "Its titles can be found by search either way.") { change(LocalFolderChange(onHome = it)) } }
                    if (!folder.onHome) return@SettingsGroup
                    row { ChoiceRow("Order", LocalSort.entries, LocalSort.of(folder.sort), { it.label }) { change(LocalFolderChange(sort = it.id)) } }
                    row { SwitchRow("Wide pictures", folder.wide, help = "Landscape instead of posters.") { change(LocalFolderChange(wide = it)) } }
                    if (folders.size > 1) row {
                        SettingRow("Place among the folders", help = "${at + 1} of ${folders.size}") {
                            @Composable
                            fun move(icon: ImageVector, label: String, by: Int) {
                                val can = at + by in folders.indices
                                // A control that turns disabled drops the remote's focus, so on TV it stays and only ignores presses.
                                IconButton({ if (can) local.move(id, by) }, Modifier.tvFocusIndicator(CircleShape), enabled = tv || can) {
                                    Icon(icon, label, tint = if (can) Palette.text else Palette.muted)
                                }
                            }
                            move(Lucide.ArrowUp, "Move up", -1)
                            move(Lucide.ArrowDown, "Move down", 1)
                        }
                    }
                }
            }
            block("remove") {
                SettingsGroup {
                    row { ActionRow("Remove this folder", help = "Only from the library. Its files stay where they are.", icon = Lucide.Trash2, tone = Tone.Danger) { removing = true } }
                }
            }
        }
    }
    if (removing && folder != null) ConfirmDialog(
        "Remove ${folder.name}?",
        (if (folder.titles > 0) "Its ${count(folder.titles, "title")} no longer show" else "It no longer shows") +
            " in the source “Local”. No file is deleted, and what you watched is known again if you add the folder back.",
        confirm = "Remove", onDismiss = { removing = false },
    ) {
        removing = false
        // Leave the page before its folder goes.
        actions.back()
        local.change { removeLocalFolder(id) }
    }
}

@Composable
private fun LocalTitlesPage(part: String, vm: SettingsViewModel) {
    val local = vm.local
    val checking = part == LocalPart.CHECK
    var find by rememberSaveable { mutableStateOf(LocalPart.nameIn(part)) }
    var fixing by remember { mutableStateOf<LocalTitleDto?>(null) }
    LaunchedEffect(local) { local.loadTitles() }
    val all = (local.titles as? Load.Ok)?.value?.filter { !checking || it.match == LocalMatch.UNSURE }
    val shown = remember(all, find) { all?.let { findTitles(it, find) } }
    SettingsPageFrame(if (checking) "Titles to check" else "All titles", intro = "Which entry of TMDB each title is. Pick one to change it.") {
        whenRead(vm) {
            val failed = local.titles as? Load.Failed
            if (failed != null) return@whenRead block("problem") { RetryNotice("Couldn't load the titles", failed.message, vm.retrying, vm::retry) }
            if (all == null || shown == null) return@whenRead block("loading") { SettingsPlaceholder() }
            if (all.size > 6 || find.isNotEmpty()) block("find") { FindTitles(find) { find = it } }
            if (shown.isEmpty()) block("none") {
                Notice(if (find.isNotBlank()) "Nothing called “${find.trim()}”." else if (checking) "Every title has its entry." else "There are no movies or shows in the folders yet.")
            } else longGroup(shown, { "title:${it.id}" }, label = count(shown.size, "title")) { t ->
                LinkRow(
                    named(t.name, t.year), help = "${takenFor(t)}\n${t.file}", helpTone = if (!checking && t.match == LocalMatch.UNSURE) Tone.Warning else Tone.Plain,
                    lead = { PosterTile(t.found?.poster, if (t.show) Lucide.Tv else Lucide.Film, 36.dp) },
                ) { fixing = t }
            }
        }
    }
    fixing?.let { title -> MatchSheet(title, local) { fixing = null } }
}

@Composable
private fun FindTitles(query: String, onQuery: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    RemoteTextField(
        query, { onQuery(it.replace("\n", "")) }, Modifier.fillMaxWidth().semantics { contentDescription = "Find a title or file" },
        placeholder = { Text("Find a title or file") },
        leadingIcon = { Icon(Lucide.Search, null) },
        trailingIcon = if (query.isEmpty()) null else ({ IconButton(onClick = { onQuery("") }, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.X, "Clear") } }),
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
        shape = CircleShape,
        colors = findFieldColors(),
    )
}

/** A small poster, or [fallback] on its place where there is none. */
@Composable
internal fun PosterTile(url: String?, fallback: ImageVector, width: Dp) {
    Box(Modifier.width(width).aspectRatio(2f / 3f).clip(RoundedCornerShape(6.dp)).background(Palette.surface2), contentAlignment = Alignment.Center) {
        Icon(fallback, null, Modifier.size(18.dp), tint = Palette.muted)
        val request = imageRequest(url)
        if (request != null) AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
