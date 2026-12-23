package com.istarvin.cloudstream.ui

import android.Manifest
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.compose.AsyncImage
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ActiveDownloadStatuses
import com.istarvin.cloudstream.data.BulkAction
import com.istarvin.cloudstream.data.targets
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.statusName
import com.istarvin.cloudstream.data.statusText
import desktop.api.DownloadDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Still to finish, in queue order: running and waiting first, then paused, failed and stopped. */
internal fun downloadQueue(all: List<DownloadDto>): List<DownloadDto> {
    fun rank(d: DownloadDto) = if (d.status in ActiveDownloadStatuses) (if (d.status == "pending") 1 else 0) else 2
    return all.filter { it.status != "done" }.sortedWith(compareBy<DownloadDto>({ rank(it) }, { it.position }))
}

/** Finished, grouped by title (newest title first), each group by season and episode. */
internal fun finishedDownloads(all: List<DownloadDto>): List<List<DownloadDto>> =
    all.filter { it.status == "done" }.groupBy { it.provider to it.url }.values
        .map { items -> items.sortedWith(compareBy<DownloadDto>({ it.season ?: 0 }, { it.episode ?: 0 })) }
        .sortedByDescending { items -> items.maxOf { it.updated } }

private enum class Ask { Delete, Cancel, Remove }

/** Those of [items] that are still finished downloads in [all]: what a delete can still act on. */
internal fun stillFinished(items: List<DownloadDto>, all: List<DownloadDto>): List<DownloadDto> {
    val done = all.filter { it.status == "done" }.mapTo(HashSet()) { it.id }
    return items.filter { it.id in done }
}

/** Under the 255 bytes a file name may take, leaving room for what Android adds to tell duplicates and unfinished files apart. */
private const val MAX_NAME_BYTES = 200

/** The longest start of this that is at most [max] bytes of UTF-8, without splitting a character. */
private fun String.takeUtf8(max: Int): String {
    var bytes = 0
    var end = 0
    while (end < length) {
        val c = codePointAt(end)
        bytes += if (c < 0x80) 1 else if (c < 0x800) 2 else if (c < 0x10000) 3 else 4
        if (bytes > max) break
        end += Character.charCount(c)
    }
    return substring(0, end)
}

/** The name a finished download gets in the public Downloads folder: the server's file name when it has one, without characters Android's storage rejects. */
internal fun saveFileName(d: DownloadDto): String {
    val named = d.fileName?.takeIf { it.isNotBlank() }
    val raw = named ?: (if (d.episode != null) "${d.title} - ${d.label()}" else d.label()) + ".mkv"
    val clean = raw.replace(Regex("[\\u0000-\\u001f\\\\/:*?\"<>|]"), "_").trim().trim('.')
    // A long tail after a dot is part of the title, not an extension.
    val dot = clean.lastIndexOf('.').takeIf { it >= 0 && clean.length - it <= 16 }
    val extension = dot?.let { clean.substring(it) } ?: ".mkv"
    val stem = (dot?.let { clean.substring(0, it) } ?: clean).takeUtf8(MAX_NAME_BYTES - extension.toByteArray().size).trim()
    return stem.ifEmpty { "download" } + extension
}

/** A question about every download an "all" control acts on: stop them all, or clear the failed and stopped ones. */
private class AskAll(val action: BulkAction, val ids: Set<Long>? = null) {
    /** What the question applies to now: every download the action fits, or only the selected ones that it fits. */
    fun targets(list: List<DownloadDto>): List<DownloadDto> = list.targets(action).let { all -> if (ids == null) all else all.filter { it.id in ids } }
}

/** A question about deleting finished downloads: all of one title's ([title] set), or the selected ones. */
private class AskDelete(val items: List<DownloadDto>, val title: String?)

/** Includes the title, which a bare "S1 E2" doesn't say. */
private fun DownloadDto.pickLabel(): String = if (episode != null) "$title, ${label()}" else label()

@Composable
fun DownloadsScreen(onTitle: (String, String) -> Unit, onBrowse: () -> Unit) {
    val context = LocalContext.current
    val downloads = context.app.downloads
    val api = context.app.api
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val list by downloads.list.collectAsState()
    val loaded by downloads.loaded.collectAsState()
    val connected by downloads.connected.collectAsState()
    val denied by downloads.denied.collectAsState()
    val tools by downloads.tools.collectAsState()
    // Follow the list only while this screen is on screen: a player in front of the app stops it too.
    LifecycleStartEffect(Unit) {
        val release = downloads.use(scope)
        onStopOrDispose { release() }
    }

    val queue = remember(list) { downloadQueue(list) }
    val pendingIds = remember(queue) { queue.filter { it.status == "pending" }.map { it.id } }
    val finished = remember(list) { finishedDownloads(list) }
    val pausable = remember(queue) { queue.targets(BulkAction.Pause) }
    val resumable = remember(queue) { queue.targets(BulkAction.Resume) }
    val retryable = remember(queue) { queue.targets(BulkAction.Retry) }
    val stoppable = remember(queue) { queue.targets(BulkAction.Stop) }
    val clearable = remember(queue) { queue.targets(BulkAction.Clear) }
    var asking by remember { mutableStateOf<Pair<DownloadDto, Ask>?>(null) }
    var askingSeries by remember { mutableStateOf<AskDelete?>(null) }
    var askingAll by remember { mutableStateOf<AskAll?>(null) }
    var working by remember { mutableStateOf(false) }
    var playingId by remember { mutableStateOf<Long?>(null) }
    // Selection mode: rows get checkboxes and a bar at the bottom acts on the ticked ones.
    var selecting by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Set<Long>>(emptySet()) }
    val chosen = remember(list, selected) { list.filter { it.id in selected } }
    val chosenPausable = remember(chosen) { chosen.targets(BulkAction.Pause) }
    val chosenResumable = remember(chosen) { chosen.targets(BulkAction.Resume) }
    val chosenRetryable = remember(chosen) { chosen.targets(BulkAction.Retry) }
    val chosenStoppable = remember(chosen) { chosen.targets(BulkAction.Stop) }
    val chosenClearable = remember(chosen) { chosen.targets(BulkAction.Clear) }
    val chosenDone = remember(chosen) { chosen.filter { it.status == "done" } }
    val tv = LocalTv.current
    val selectToggle = remember { FocusRequester() }
    val barFocus = remember { FocusRequester() }
    fun toggleSelecting() { selecting = !selecting; selected = emptySet() }
    fun pick(d: DownloadDto) { selected = if (d.id in selected) selected - d.id else selected + d.id }
    /** The bar's first button never goes away, so TV focus has somewhere to land when the button that was pressed does. */
    suspend fun refocusBar() {
        if (!tv) return
        withFrameNanos { }
        runCatching { barFocus.requestFocus() }
    }
    BackHandler(enabled = selecting) { toggleSelecting() }
    // Rows that disappear (finished elsewhere, removed, cleared) drop out of the selection.
    LaunchedEffect(list) {
        if (selected.isNotEmpty()) {
            val ids = list.mapTo(HashSet()) { it.id }
            if (selected.any { it !in ids }) selected = selected.filterTo(HashSet()) { it in ids }
        }
        if (selecting && loaded && list.isEmpty()) selecting = false
    }
    // Leaving selection puts TV focus back on the toggle that started it (the bar it was on is gone).
    var wasSelecting by remember { mutableStateOf(false) }
    LaunchedEffect(selecting) {
        if (!selecting && wasSelecting && tv) {
            withFrameNanos { }
            runCatching { selectToggle.requestFocus() }
        }
        wasSelecting = selecting
    }
    /** One message at a time: a new one replaces the one on screen instead of waiting behind it. */
    suspend fun show(text: String) {
        snackbar.currentSnackbarData?.dismiss()
        snackbar.showSnackbar(text)
    }
    fun say(text: String) { scope.launch { show(text) } }
    /** Hands a finished file to the system downloader, which fetches it from the server with this device's token and shows its own progress notification. */
    fun save(d: DownloadDto) {
        val token = api.server?.token
        try {
            val request = DownloadManager.Request(Uri.parse(api.downloadFileUrl(d.id)))
                .setTitle(d.label())
                .setDescription(d.title)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, saveFileName(d))
            if (!token.isNullOrEmpty()) request.addRequestHeader("Authorization", "Bearer $token")
            (context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            say("Saving ${d.label()} to Downloads")
        } catch (e: Exception) {
            say("Couldn't save ${d.label()}: ${e.userMessage()}")
        }
    }
    // Android 9 and older need storage access to write to the public Downloads folder; newer versions don't.
    var savingAfterPermission by remember { mutableStateOf<DownloadDto?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val d = savingAfterPermission
        savingAfterPermission = null
        if (d != null) { if (granted) save(d) else say("Allow storage access to save ${d.label()} to Downloads") }
    }
    fun saveToDevice(d: DownloadDto) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            savingAfterPermission = d
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else save(d)
    }

    // A question about a row that has since gone, or changed what it can do, no longer applies.
    LaunchedEffect(list) {
        asking?.let { (d, _) -> if (list.none { it.id == d.id && it.status == d.status }) asking = null }
        askingAll?.let { all -> if (all.targets(list).isEmpty()) askingAll = null }
        askingSeries?.let { ask -> if (!working && ask.items.any { d -> list.none { it.id == d.id && it.status == "done" } }) askingSeries = null }
    }
    // A dialog opened from the selection bar hands TV focus back to the bar when it closes, however it closes.
    val anyDialog = asking != null || askingAll != null || askingSeries != null
    var hadDialog by remember { mutableStateOf(false) }
    LaunchedEffect(anyDialog) {
        if (anyDialog) hadDialog = true
        else if (hadDialog) {
            hadDialog = false
            if (selecting) refocusBar()
        }
    }

    /** Runs a change on the server; a refusal is said out loud. Resolves to whether it went through. */
    suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        say(e.userMessage())
        false
    }
    fun act(d: DownloadDto, action: String) { scope.launch { attempt { downloads.action(d, action) } } }
    /** A failed or stopped row with nothing on disk can go without asking. */
    fun removeRow(d: DownloadDto) { if (d.bytesDone > 0) asking = d to Ask.Remove else scope.launch { attempt { downloads.remove(d, true) } } }
    fun bulk(action: BulkAction, targets: List<DownloadDto>, then: () -> Unit = {}) {
        if (working) return
        working = true
        scope.launch {
            try {
                var changed = 0
                if (attempt { changed = downloads.bulk(action, targets) }) {
                    then()
                    say("${action.done} $changed download${if (changed == 1) "" else "s"}")
                }
            } finally {
                working = false
            }
        }
    }
    /** Clearing asks only when something saved would be deleted; an empty failed row can go without asking. */
    fun clearFailed() { if (clearable.any { it.bytesDone > 0 }) askingAll = AskAll(BulkAction.Clear) else bulk(BulkAction.Clear, clearable) }
    /** Removing the selected failed or stopped rows asks only when something saved would be deleted. */
    fun clearChosen() {
        if (chosenClearable.any { it.bytesDone > 0 }) askingAll = AskAll(BulkAction.Clear, selected) else bulk(BulkAction.Clear, chosenClearable) { scope.launch { refocusBar() } }
    }
    fun first(d: DownloadDto) { scope.launch { attempt { downloads.reorder(listOf(d.id) + pendingIds.filter { it != d.id }) } } }
    /** Plays the finished copy: the server puts its "Downloaded" link first, so this is the same as playing the episode. */
    fun play(d: DownloadDto) {
        if (playingId != null) return
        playingId = d.id
        scope.launch {
            try {
                val details = api.details(d.provider, d.url)
                playEpisode(context, scope, details, d.data) { show(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't open ${d.label()}: ${e.userMessage()}")
            } finally {
                playingId = null
            }
        }
    }
    /** Deletes the finished downloads asked about; stays open with the ones left when the server refuses, so it can be retried. */
    fun deleteSeries(ask: AskDelete, files: Boolean) {
        if (working) return
        working = true
        scope.launch {
            try {
                val result = downloads.removeMany(ask.items, files)
                if (result.error == null) {
                    askingSeries = null
                    say("Deleted ${result.queued} download${if (result.queued == 1) "" else "s"}")
                } else {
                    askingSeries = stillFinished(ask.items, downloads.list.value).takeIf { it.isNotEmpty() }?.let { AskDelete(it, ask.title) }
                    if (result.queued > 0) say("Deleted ${result.queued} of ${result.wanted} before it failed: ${result.error.userMessage()}")
                    else say(result.error.userMessage())
                }
            } finally {
                working = false
            }
        }
    }
    fun confirm(d: DownloadDto, kind: Ask, files: Boolean) {
        if (working) return
        working = true
        scope.launch {
            try {
                val ok = attempt { if (kind == Ask.Cancel) downloads.action(d, "cancel") else downloads.remove(d, files) }
                if (ok) asking = null
            } finally {
                working = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (selecting) 220.dp else 32.dp)) {
            item { ScreenHeading("Downloads", subtitle = "Episodes and movies saved on the server. They keep downloading when you close the app.") { CastButton() } }
            if (loaded && !connected) item { Notice("Lost the connection to the server. Reconnecting…") }
            if (tools != null && !downloads.available) item { Notice(downloads.unavailableReason()) }
            if (list.isNotEmpty() || selecting) item {
                Row(Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(bottom = 8.dp), horizontalArrangement = Arrangement.End) {
                    OutlinedButton(
                        onClick = ::toggleSelecting, shape = MaterialTheme.shapes.small,
                        modifier = Modifier.heightIn(min = 48.dp).focusRequester(selectToggle).tvFocusIndicator(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (selecting) Palette.accent else MaterialTheme.colorScheme.onSurface),
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (selecting) "Done selecting" else "Select")
                    }
                }
            }

            if (queue.isNotEmpty()) {
                item { SectionTitle("In progress · ${queue.size}", Modifier.padding(horizontal = Gutter, vertical = 8.dp)) }
                item {
                    BulkControls(
                        working = working,
                        pausable = pausable.size, resumable = resumable.size, retryable = retryable.size, clearable = clearable.size, stoppable = stoppable.size,
                        onPause = { bulk(BulkAction.Pause, pausable) },
                        onResume = { bulk(BulkAction.Resume, resumable) },
                        onRetry = { bulk(BulkAction.Retry, retryable) },
                        onClear = ::clearFailed,
                        onStop = { askingAll = AskAll(BulkAction.Stop) },
                    )
                }
                items(queue, key = { "q" + it.id }) { d ->
                    QueueRow(
                        d, canMoveFirst = d.status == "pending" && pendingIds.firstOrNull() != d.id,
                        selecting = selecting, picked = d.id in selected, onPick = { pick(d) },
                        onOpen = { onTitle(d.provider, d.url) },
                        onFirst = { first(d) },
                        onAction = { act(d, it) },
                        onStop = { if (d.status == "stopped" || d.status == "failed") removeRow(d) else asking = d to Ask.Cancel },
                    )
                }
            }
            if (finished.isNotEmpty()) {
                item { SectionTitle("Downloaded", Modifier.padding(horizontal = Gutter).padding(top = 24.dp, bottom = 8.dp)) }
                for (group in finished) {
                    val head = group.first()
                    item(key = "g" + head.provider + head.url) { GroupHead(head, onOpen = { onTitle(head.provider, head.url) }, onDeleteAll = if (group.size > 1 && !selecting) ({ askingSeries = AskDelete(group, head.title) }) else null) }
                    items(group, key = { "d" + it.id }) { d -> FinishedRow(d, playing = playingId == d.id, selecting = selecting, picked = d.id in selected, onPick = { pick(d) }, onPlay = { play(d) }, onSave = { saveToDevice(d) }, onDelete = { asking = d to Ask.Delete }) }
                }
            }
            if (!loaded) item {
                when {
                    denied -> ErrorBox("The server no longer accepts this device. Sign in again to see your downloads.", onRetry = downloads::retry)
                    !connected -> ErrorBox(UNREACHABLE, onRetry = downloads::retry)
                    else -> Loading()
                }
            }
            else if (queue.isEmpty() && finished.isEmpty()) item {
                EmptyState(
                    Icons.Rounded.Download, "Nothing downloaded yet",
                    "Use the download button on an episode, a movie or a source to save it on the server. Links are picked with your download profile in Settings.",
                    actionLabel = "Browse titles", onAction = onBrowse,
                )
            }
        }
        Column(Modifier.align(Alignment.BottomCenter)) {
            SnackbarHost(snackbar)
            if (selecting) SelectionBar(
                count = selected.size, working = working, focus = barFocus,
                pausable = chosenPausable.size, resumable = chosenResumable.size, retryable = chosenRetryable.size,
                clearable = chosenClearable.size, stoppable = chosenStoppable.size, deletable = chosenDone.size,
                onSelectAll = { selected = list.mapTo(HashSet()) { it.id } },
                onClear = { selected = emptySet() },
                onPause = { bulk(BulkAction.Pause, chosenPausable) { scope.launch { refocusBar() } } },
                onResume = { bulk(BulkAction.Resume, chosenResumable) { scope.launch { refocusBar() } } },
                onRetry = { bulk(BulkAction.Retry, chosenRetryable) { scope.launch { refocusBar() } } },
                onRemove = ::clearChosen,
                onStop = { askingAll = AskAll(BulkAction.Stop, selected) },
                onDelete = { askingSeries = AskDelete(chosenDone, null) },
            )
        }
    }

    askingSeries?.let { ask ->
        val items = ask.items
        val dismiss = { if (!working) askingSeries = null }
        val safe = remember { FocusRequester() }
        InitialTvFocus(safe)
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (ask.title != null) "Delete all ${items.size} downloads of ${ask.title}?" else "Delete ${items.size} download${if (items.size == 1) "" else "s"}?") },
            text = { Text("Delete the videos and their subtitles from the server, or only remove them from this list and keep the files.") },
            confirmButton = { TextButton(onClick = { deleteSeries(ask, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Delete files") } },
            dismissButton = {
                Row {
                    TextButton(onClick = dismiss, modifier = Modifier.focusRequester(safe).tvFocusIndicator()) { Text("Cancel") }
                    TextButton(onClick = { deleteSeries(ask, false) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Keep files") }
                }
            },
        )
    }

    askingAll?.let { all ->
        val targets = all.targets(list)
        val n = targets.size
        val noun = "$n download${if (n == 1) "" else "s"}"
        val dismiss = { if (!working) askingAll = null }
        val stop = all.action == BulkAction.Stop
        val safe = remember { FocusRequester() }
        InitialTvFocus(safe)
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (stop) "Stop $noun?" else "Remove $n failed or stopped download${if (n == 1) "" else "s"}?") },
            text = {
                Text(
                    if (stop) (if (all.ids != null) "The selected downloads that are running, waiting or paused stop" else "Everything that is running, waiting or paused stops") +
                        ", and what it has saved so far is deleted from the server. Finished downloads are not touched."
                    else "They are removed from this list and the parts that were saved are deleted from the server.",
                )
            },
            confirmButton = {
                TextButton(onClick = { bulk(all.action, targets) { askingAll = null } }, enabled = !working, modifier = Modifier.tvFocusIndicator()) {
                    Text(if (stop) (if (all.ids != null) "Stop and delete" else "Stop all and delete") else "Remove")
                }
            },
            dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.focusRequester(safe).tvFocusIndicator()) { Text(if (stop) "Keep downloading" else "Cancel") } },
        )
    }

    asking?.let { (d, kind) ->
        val name = d.label()
        val dismiss = { if (!working) asking = null }
        val safe = remember { FocusRequester() }
        InitialTvFocus(safe)
        when (kind) {
            Ask.Cancel -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Stop $name?") },
                text = { Text("The download stops and what it has saved so far is deleted from the server.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Stop and delete") } },
                dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.focusRequester(safe).tvFocusIndicator()) { Text("Keep downloading") } },
            )
            Ask.Remove -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Remove $name?") },
                text = { Text("It is removed from this list and the part that was saved is deleted from the server.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Remove") } },
                dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.focusRequester(safe).tvFocusIndicator()) { Text("Cancel") } },
            )
            Ask.Delete -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Delete $name?") },
                text = { Text("Delete the video and its subtitles from the server, or only remove it from this list and keep the files.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Delete files") } },
                dismissButton = {
                    Row {
                        TextButton(onClick = dismiss, modifier = Modifier.focusRequester(safe).tvFocusIndicator()) { Text("Cancel") }
                        TextButton(onClick = { confirm(d, kind, false) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Keep files") }
                    }
                },
            )
        }
    }
}

/** The "all" controls above the queue; each stays in place (so TV focus isn't dropped) and is disabled while it has nothing to act on. */
@Composable
private fun BulkControls(
    working: Boolean,
    pausable: Int, resumable: Int, retryable: Int, clearable: Int, stoppable: Int,
    onPause: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit, onClear: () -> Unit, onStop: () -> Unit,
) {
    @Composable
    fun Control(count: Int, icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
        val color = if (danger) Palette.danger else MaterialTheme.colorScheme.onSurface
        OutlinedButton(
            onClick = onClick, enabled = !working && count > 0, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = color),
        ) {
            Icon(icon, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(text)
        }
    }
    FlowRow(
        Modifier.fillMaxWidth().padding(horizontal = Gutter).padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Control(pausable, Icons.Rounded.Pause, "Pause all", onClick = onPause)
        Control(resumable, Icons.Rounded.PlayArrow, "Resume all", onClick = onResume)
        Control(retryable, Icons.Rounded.Refresh, "Retry failed", onClick = onRetry)
        Control(clearable, Icons.Rounded.Delete, "Clear failed", onClick = onClear)
        Control(stoppable, Icons.Rounded.Close, "Stop all", danger = true, onClick = onStop)
    }
}

/** The actions for the ticked rows, at the bottom; an action shows only when it fits some of them. Select all stays put so TV focus has a place to return to. */
@Composable
private fun SelectionBar(
    count: Int, working: Boolean, focus: FocusRequester,
    pausable: Int, resumable: Int, retryable: Int, clearable: Int, stoppable: Int, deletable: Int,
    onSelectAll: () -> Unit, onClear: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit,
    onRemove: () -> Unit, onStop: () -> Unit, onDelete: () -> Unit,
) {
    InitialTvFocus(focus)
    @Composable
    fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector?, text: String, modifier: Modifier = Modifier, enabled: Boolean = true, danger: Boolean = false, onClick: () -> Unit) {
        OutlinedButton(
            onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small, modifier = modifier.heightIn(min = 48.dp).tvFocusIndicator(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) Palette.danger else MaterialTheme.colorScheme.onSurface),
        ) {
            if (icon != null) {
                Icon(icon, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(text)
        }
    }
    Column(Modifier.fillMaxWidth().background(Palette.surface).semantics { contentDescription = "Selected downloads" }) {
        HorizontalDivider(color = Palette.line)
        Column(Modifier.padding(horizontal = Gutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("$count selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Action(null, "Select all", Modifier.focusRequester(focus), onClick = onSelectAll)
                Action(null, "Clear selection", enabled = count > 0, onClick = onClear)
                if (pausable > 0) Action(Icons.Rounded.Pause, "Pause", enabled = !working, onClick = onPause)
                if (resumable > 0) Action(Icons.Rounded.PlayArrow, "Resume", enabled = !working, onClick = onResume)
                if (retryable > 0) Action(Icons.Rounded.Refresh, "Retry", enabled = !working, onClick = onRetry)
                if (clearable > 0) Action(Icons.Rounded.Delete, "Remove", enabled = !working, onClick = onRemove)
                if (stoppable > 0) Action(Icons.Rounded.Close, "Stop", enabled = !working, danger = true, onClick = onStop)
                if (deletable > 0) Action(Icons.Rounded.Delete, "Delete", enabled = !working, danger = true, onClick = onDelete)
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 4.dp).clip(MaterialTheme.shapes.small)
            .background(Palette.surface2).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = Palette.muted, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun Art(d: DownloadDto, modifier: Modifier = Modifier) {
    Box(modifier.clip(MaterialTheme.shapes.small).background(Palette.surface2)) {
        val request = imageRequest(d.poster)
        if (request != null) AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** The status, and the link it is using. */
private fun DownloadDto.statusLine(): String {
    val link = if (!source.isNullOrEmpty() && status != "failed") source + (quality?.takeIf { it.isNotEmpty() }?.let { " $it" } ?: "") else ""
    return listOf(statusText(), link).filter { it.isNotEmpty() }.joinToString(" · ")
}

@Composable
private fun QueueRow(
    d: DownloadDto,
    canMoveFirst: Boolean,
    selecting: Boolean,
    picked: Boolean,
    onPick: () -> Unit,
    onOpen: () -> Unit,
    onFirst: () -> Unit,
    onAction: (String) -> Unit,
    onStop: () -> Unit,
) {
    val label = d.label()
    val fraction = d.fraction()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter - 8.dp, vertical = 2.dp).clip(MaterialTheme.shapes.medium)
            .tvFocusIndicator(MaterialTheme.shapes.medium)
            .then(
                if (selecting) Modifier.toggleable(picked, role = Role.Checkbox, onValueChange = { onPick() })
                else Modifier.clickable(role = Role.Button, onClickLabel = "Open ${d.title}", onClick = onOpen).semantics { stateDescription = d.statusName() },
            )
            .padding(start = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) Checkbox(picked, onCheckedChange = null, modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = d.pickLabel() })
        Art(d, Modifier.size(48.dp, 72.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(d.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (label != d.title) Text(label, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                d.statusLine(), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (d.status == "failed") Palette.danger else Palette.muted,
            )
            if (d.status == "downloading" || d.status == "paused" || d.status == "resolving") {
                val color = if (d.status == "paused") Palette.muted else Palette.accent
                if (fraction != null) LinearProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3, drawStopIndicator = {})
                else if (d.status != "paused") LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3)
            }
        }
        if (!selecting) Row {
            if (canMoveFirst) RowAction(Icons.Rounded.ArrowUpward, "Download $label next", onFirst)
            when {
                d.status in ActiveDownloadStatuses -> RowAction(Icons.Rounded.Pause, "Pause $label") { onAction("pause") }
                d.status == "paused" -> RowAction(Icons.Rounded.PlayArrow, "Resume $label") { onAction("resume") }
                else -> RowAction(Icons.Rounded.Refresh, "Retry $label") { onAction("retry") }
            }
            if (d.status == "stopped" || d.status == "failed") RowAction(Icons.Rounded.Close, "Remove $label", onStop)
            else RowAction(Icons.Rounded.Close, "Stop $label and delete what it has", onStop)
        }
    }
}

@Composable
private fun RowAction(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.tvFocusIndicator()) { Icon(icon, description, tint = Palette.muted) }
}

@Composable
private fun GroupHead(head: DownloadDto, onOpen: () -> Unit, onDeleteAll: (() -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter - 8.dp, vertical = 4.dp).clip(MaterialTheme.shapes.medium)
            .tvFocusIndicator(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClickLabel = "Open ${head.title}", onClick = onOpen)
            .padding(start = 8.dp, top = 8.dp, bottom = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Art(head, Modifier.size(32.dp, 48.dp))
        Column(Modifier.weight(1f)) {
            Text(head.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(head.provider, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (onDeleteAll != null) RowAction(Icons.Rounded.Delete, "Delete all downloads of ${head.title}", onDeleteAll)
        else Spacer(Modifier.width(8.dp))
    }
}

@Composable
private fun FinishedRow(d: DownloadDto, playing: Boolean, selecting: Boolean, picked: Boolean, onPick: () -> Unit, onPlay: () -> Unit, onSave: () -> Unit, onDelete: () -> Unit) {
    val label = d.label()
    Row(
        Modifier.fillMaxWidth().padding(start = Gutter + 12.dp, end = Gutter - 8.dp).clip(MaterialTheme.shapes.medium)
            .tvFocusIndicator(MaterialTheme.shapes.medium)
            .then(
                if (selecting) Modifier.toggleable(picked, role = Role.Checkbox, onValueChange = { onPick() })
                else Modifier.clickable(enabled = !playing, role = Role.Button, onClickLabel = "Play $label", onClick = onPlay),
            )
            .padding(start = 12.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (selecting) Checkbox(picked, onCheckedChange = null, modifier = Modifier.semantics { contentDescription = d.pickLabel() })
        else if (playing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Palette.accent, trackColor = Palette.surface3)
        else Icon(Icons.Rounded.PlayArrow, null, tint = Palette.accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                d.statusText() + (d.fileName?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall,
                color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        // The system downloader is a phone affordance; on TV the file stays on the server's machine.
        if (!selecting) {
            if (!LocalTv.current) RowAction(Icons.Rounded.SaveAlt, "Save $label to this device", onSave)
            RowAction(Icons.Rounded.Delete, "Delete $label", onDelete)
        }
    }
}
