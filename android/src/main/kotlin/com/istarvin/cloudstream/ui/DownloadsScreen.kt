package com.istarvin.cloudstream.ui

import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import android.Manifest
import android.app.DownloadManager
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SaveAlt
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
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import coil3.compose.AsyncImage
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ActiveDownloadStatuses
import com.istarvin.cloudstream.data.BulkAction
import com.istarvin.cloudstream.data.BulkResult
import com.istarvin.cloudstream.data.json
import com.istarvin.cloudstream.data.targets
import com.istarvin.cloudstream.data.formatBytes
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.statusName
import com.istarvin.cloudstream.data.statusText
import desktop.api.DownloadDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.net.URLEncoder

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

/** What to call the unfinished list, so a list of failures doesn't read "In progress" (as web/src/lib/downloads.svelte.ts). */
internal fun queueTitle(queue: List<DownloadDto>): String = when {
    queue.all { it.status == "failed" } -> "Failed"
    queue.all { it.status == "stopped" } -> "Stopped"
    queue.all { it.status == "failed" || it.status == "stopped" } -> "Failed or stopped"
    queue.all { it.status in ActiveDownloadStatuses || it.status == "paused" } -> "In progress"
    else -> "Not finished"
}

/** A queue row already names its title, so a movie says "Movie" instead of saying it twice. */
internal fun rowLabel(d: DownloadDto): String =
    if (d.episode == null && (d.episodeName.isNullOrEmpty() || d.episodeName == d.title)) d.copy(episodeName = "Movie").label() else d.label()

internal enum class Ask { Delete, Cancel, Remove }

/**
 * Whether the question about [asked] still applies to that row in [list]. Stopping applies for as long as the row can
 * be stopped. The questions that delete what was saved only hold while the status they spoke of does: a question about
 * a failed download must never delete one that has finished meanwhile.
 */
internal fun stillApplies(kind: Ask, asked: DownloadDto, list: List<DownloadDto>): Boolean {
    val now = list.firstOrNull { it.id == asked.id } ?: return false
    return if (kind == Ask.Cancel) now.status in BulkAction.Stop.statuses else now.status == asked.status
}

/** Those of [items] that are still finished downloads in [all]: what a delete can still act on. */
internal fun stillFinished(items: List<DownloadDto>, all: List<DownloadDto>): List<DownloadDto> {
    val done = all.filter { it.status == "done" }.mapTo(HashSet()) { it.id }
    return items.filter { it.id in done }
}

private fun BulkResult.deletedSummary(): String = when {
    error == null -> "Deleted $queued download${if (queued == 1) "" else "s"}"
    queued > 0 -> "Deleted $queued of $wanted before it failed: ${error.userMessage()}"
    else -> error.userMessage()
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

/** [saveFileName] as the system downloader takes it: it appends the name as an already encoded path, where a `#` or `%` means something else. */
internal fun saveDestination(d: DownloadDto): String = URLEncoder.encode(saveFileName(d), "UTF-8").replace("+", "%20")

/** A selection outlives rotation; a set isn't something a saved state takes as it is. */
private val IdsSaver = Saver<Set<Long>, LongArray>(save = { it.toLongArray() }, restore = { it.toSet() })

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
    val serverTools by downloads.tools.collectAsState()
    // Follow the list only while this screen is on screen: a player in front of the app stops it too.
    LifecycleStartEffect(Unit) {
        val release = downloads.use(scope)
        downloads.launch { downloads.checkFiles() }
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
    var selecting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable(stateSaver = IdsSaver) { mutableStateOf<Set<Long>>(emptySet()) }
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
    val firstRow = remember { FocusRequester() }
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
        // Before the first list arrives, a restored selection has nothing to be checked against.
        if (loaded && selected.isNotEmpty()) {
            val ids = list.mapTo(HashSet()) { it.id }
            if (selected.any { it !in ids }) selected = selected.filterTo(HashSet()) { it in ids }
        }
        if (selecting && loaded && list.isEmpty()) selecting = false
    }
    // Selecting starts on the first row, ready to tick; leaving it goes back to the button that started it.
    var wasSelecting by remember { mutableStateOf(selecting) }
    val listState = rememberLazyListState()
    LaunchedEffect(selecting) {
        if (tv && selecting != wasSelecting) {
            withFrameNanos { }
            val target = if (selecting) firstRow else selectToggle
            // The button is gone from a list that was scrolled far down; it is back once the top is showing.
            if (runCatching { target.requestFocus() }.getOrDefault(false) != true) {
                listState.scrollToItem(0)
                withFrameNanos { }
                runCatching { target.requestFocus() }
            }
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
        try {
            val request = DownloadManager.Request(Uri.parse(api.downloadFileUrl(d.id)))
                .setTitle(d.label())
                .setDescription(d.title)
                .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, saveDestination(d))
            api.sessionHeaders().forEach { (name, value) -> request.addRequestHeader(name, value) }
            (context.getSystemService(android.content.Context.DOWNLOAD_SERVICE) as DownloadManager).enqueue(request)
            say("Saving ${d.label()} to Downloads")
        } catch (e: Exception) {
            say("Couldn't save ${d.label()}: ${e.userMessage()}")
        }
    }
    // Android 9 and older need storage access to write to the public Downloads folder; newer versions don't.
    // As JSON, so rotating while the system asks doesn't forget which file was wanted.
    var savingAfterPermission by rememberSaveable { mutableStateOf<String?>(null) }
    val storagePermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val d = savingAfterPermission?.let { json.decodeFromString<DownloadDto>(it) }
        savingAfterPermission = null
        if (d != null) { if (granted) save(d) else say("Allow storage access to save ${d.label()} to Downloads") }
    }
    fun saveToDevice(d: DownloadDto) {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
        ) {
            savingAfterPermission = json.encodeToString(d)
            storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else save(d)
    }

    // A question about a row that has since gone, or changed what it can do, no longer applies.
    LaunchedEffect(list) {
        asking?.let { (d, kind) -> if (!stillApplies(kind, d, list)) asking = null }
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
    /** A failed or stopped row with nothing on disk can go without asking. If it has moved on since, it stays. */
    fun removeRow(d: DownloadDto) { if (d.bytesDone > 0) asking = d to Ask.Remove else scope.launch { attempt { downloads.bulk(BulkAction.Clear, listOf(d)) } } }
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
    /** A finished download whose file is gone from the server starts over. */
    fun again(d: DownloadDto) { scope.launch { attempt { downloads.start(d.provider, d.url, d.data) } } }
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
        // Said app-wide, and deleted in the app's scope: rotating mustn't leave the rest behind.
        val app = context.applicationContext
        val deletion = downloads.removeInBackground(ask.items, files) { result ->
            Toast.makeText(app, result.deletedSummary(), Toast.LENGTH_LONG).show()
        }
        scope.launch {
            try {
                val result = deletion.await()
                askingSeries = if (result.error == null) null
                else stillFinished(ask.items, downloads.list.value).takeIf { it.isNotEmpty() }?.let { AskDelete(it, ask.title) }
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
                val ok = attempt {
                    when (kind) {
                        Ask.Cancel -> downloads.action(d, "cancel")
                        Ask.Delete -> downloads.remove(d, files)
                        // Unlike a delete, clearing leaves a row that has finished since, and so its video.
                        Ask.Remove -> downloads.bulk(BulkAction.Clear, listOf(d))
                    }
                }
                if (ok) asking = null
            } finally {
                working = false
            }
        }
    }

    // Only what applies to something in the queue right now.
    val bulkActions = listOfNotNull(
        pausable.takeIf { it.isNotEmpty() }?.let { MenuAction("Pause all", Icons.Rounded.Pause) { bulk(BulkAction.Pause, it) } },
        resumable.takeIf { it.isNotEmpty() }?.let { MenuAction("Resume all", Icons.Rounded.PlayArrow) { bulk(BulkAction.Resume, it) } },
        retryable.takeIf { it.isNotEmpty() }?.let { MenuAction("Retry failed", Icons.Rounded.Refresh) { bulk(BulkAction.Retry, it) } },
        clearable.takeIf { it.isNotEmpty() }?.let { MenuAction("Clear failed", Icons.Rounded.Delete) { clearFailed() } },
        stoppable.takeIf { it.isNotEmpty() }?.let { MenuAction("Stop all", Icons.Rounded.Close, danger = true) { askingAll = AskAll(BulkAction.Stop) } },
    )
    val tools: @Composable (List<MenuAction>) -> Unit = { actions ->
        OutlinedButton(
            onClick = ::toggleSelecting, shape = MaterialTheme.shapes.control,
            modifier = Modifier.heightIn(min = 48.dp).focusRequester(selectToggle).tvFocusIndicator(),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
        ) {
            Icon(Icons.Rounded.Checklist, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Select")
        }
        if (actions.isNotEmpty()) MoreActions(actions)
    }
    val firstPickable = queue.firstOrNull()?.id ?: finished.firstOrNull()?.firstOrNull()?.id
    fun entry(d: DownloadDto) = if (d.id == firstPickable) Modifier.focusRequester(firstRow) else Modifier

    val bar = LocalBarSpace.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        // The bar sits below the list, not over it, so every row can be reached and a remote can move between the two.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.widthIn(max = 760.dp).fillMaxSize().align(Alignment.TopCenter), state = listState, contentPadding = PaddingValues(top = bar.top, bottom = 32.dp + if (selecting) 0.dp else bar.bottom)) {
                item { ScreenHeading("Downloads", subtitle = "Episodes and movies saved on the server. They keep downloading when you close the app.") { CastButton() } }
                if (loaded && !connected) item { Notice("Lost the connection to the server. Reconnecting…") }
                if (serverTools != null && !downloads.available) item { Notice(downloads.unavailableReason()) }

                if (queue.isNotEmpty()) {
                    item(key = "queue-head") { SectionHead(queueTitle(queue), queue.size) { if (!selecting) tools(bulkActions) } }
                    items(queue, key = { "q" + it.id }) { d ->
                        QueueRow(
                            d, canMoveFirst = d.status == "pending" && pendingIds.firstOrNull() != d.id,
                            selecting = selecting, picked = d.id in selected, onPick = { pick(d) },
                            onOpen = { onTitle(d.provider, d.url) },
                            onFirst = { first(d) },
                            onAction = { act(d, it) },
                            onStop = { if (d.status == "stopped" || d.status == "failed") removeRow(d) else asking = d to Ask.Cancel },
                            modifier = entry(d),
                        )
                    }
                }
                if (finished.isNotEmpty()) {
                    item(key = "finished-head") { SectionHead("Downloaded") { if (!selecting && queue.isEmpty()) tools(emptyList()) } }
                    for (group in finished) {
                        val head = group.first()
                        item(key = "g" + head.provider + head.url) { GroupHead(head, onOpen = { onTitle(head.provider, head.url) }, onDeleteAll = if (group.size > 1 && !selecting) ({ askingSeries = AskDelete(group, head.title) }) else null) }
                        items(group, key = { "d" + it.id }) { d -> FinishedRow(d, playing = playingId == d.id, selecting = selecting, picked = d.id in selected, onPick = { pick(d) }, onPlay = { play(d) }, onOpen = { onTitle(d.provider, d.url) }, onAgain = { again(d) }, onSave = { saveToDevice(d) }, onDelete = { asking = d to Ask.Delete }, modifier = entry(d)) }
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
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (selecting) 0.dp else bar.bottom))
        }
        if (selecting) SelectionBar(
            count = selected.size, total = list.size, focus = barFocus,
            pausable = chosenPausable.size, resumable = chosenResumable.size, retryable = chosenRetryable.size,
            clearable = chosenClearable.size, stoppable = chosenStoppable.size, deletable = chosenDone.size,
            onSelectAll = { selected = list.mapTo(HashSet()) { it.id } },
            onSelectNone = { selected = emptySet() },
            onDone = ::toggleSelecting,
            onPause = { bulk(BulkAction.Pause, chosenPausable) { scope.launch { refocusBar() } } },
            onResume = { bulk(BulkAction.Resume, chosenResumable) { scope.launch { refocusBar() } } },
            onRetry = { bulk(BulkAction.Retry, chosenRetryable) { scope.launch { refocusBar() } } },
            onRemove = ::clearChosen,
            onStop = { askingAll = AskAll(BulkAction.Stop, selected) },
            onDelete = { askingSeries = AskDelete(chosenDone, null) },
        )
    }

    askingSeries?.let { ask ->
        val n = ask.items.size
        ConfirmDialog(
            if (ask.title != null) "Delete all $n downloads of ${ask.title}?" else "Delete $n download${if (n == 1) "" else "s"}?",
            "Delete the videos and their subtitles from the server, or only remove them from this list and keep the files.",
            "Delete files", onDismiss = { if (!working) askingSeries = null },
            other = "Keep files", onOther = { deleteSeries(ask, false) }, busy = working,
        ) { deleteSeries(ask, true) }
    }

    askingAll?.let { all ->
        val targets = all.targets(list)
        val n = targets.size
        val noun = if (n == 1) "download" else "downloads"
        val dismiss = { if (!working) askingAll = null }
        val confirm = { bulk(all.action, targets) { askingAll = null } }
        if (all.action == BulkAction.Stop) ConfirmDialog(
            "Stop $n $noun?",
            (if (all.ids != null) "The selected downloads that are running, waiting or paused stop" else "Everything that is running, waiting or paused stops") +
                ", and what it has saved so far is deleted from the server. Finished downloads are not touched.",
            if (all.ids != null) "Stop and delete" else "Stop all and delete", dismiss, dismiss = "Keep downloading", busy = working, onConfirm = confirm,
        ) else ConfirmDialog(
            "Remove $n failed or stopped $noun?",
            "They are removed from this list and the parts that were saved are deleted from the server.",
            "Remove", dismiss, busy = working, onConfirm = confirm,
        )
    }

    asking?.let { (d, kind) ->
        val name = d.label()
        val dismiss = { if (!working) asking = null }
        when (kind) {
            Ask.Cancel -> ConfirmDialog(
                "Stop $name?", "The download stops and what it has saved so far is deleted from the server.",
                "Stop and delete", dismiss, dismiss = "Keep downloading", busy = working,
            ) { confirm(d, kind, true) }
            Ask.Remove -> ConfirmDialog(
                "Remove $name?", "It is removed from this list and the part that was saved is deleted from the server.",
                "Remove", dismiss, busy = working,
            ) { confirm(d, kind, true) }
            Ask.Delete -> ConfirmDialog(
                "Delete $name?",
                if (d.missing) "The video is no longer on the server. Delete what is left of it, such as subtitles, or only remove it from this list."
                else "Delete the video and its subtitles from the server, or only remove it from this list and keep the files.",
                "Delete files", dismiss, other = "Keep files", onOther = { confirm(d, kind, false) }, busy = working,
            ) { confirm(d, kind, true) }
        }
    }
}

private class MenuAction(val label: String, val icon: ImageVector, val danger: Boolean = false, val onClick: () -> Unit)

/** The "all" controls, out of the way behind one button. */
@Composable
private fun MoreActions(actions: List<MenuAction>) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.tvFocusIndicator()) { Icon(Icons.Rounded.MoreVert, "More actions") }
        DropdownMenu(open, { open = false }) {
            val first = remember { FocusRequester() }
            InitialTvFocus(first)
            actions.forEachIndexed { i, action ->
                val color = if (action.danger) Palette.danger else MaterialTheme.colorScheme.onSurface
                DropdownMenuItem(
                    text = { Text(action.label, color = color) },
                    leadingIcon = { Icon(action.icon, null, tint = color) },
                    onClick = { open = false; action.onClick() },
                    modifier = (if (i == 0) Modifier.focusRequester(first) else Modifier).tvFocusIndicator(),
                )
            }
        }
    }
}

/** A section's name, with how many are in it, and what acts on the whole of it. */
@Composable
private fun SectionHead(title: String, count: Int? = null, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter - 8.dp, top = 16.dp, bottom = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            buildAnnotatedString {
                append(title)
                if (count != null) withStyle(SpanStyle(color = Palette.muted, fontWeight = FontWeight.Normal)) { append(" $count") }
            },
            style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

/**
 * The actions for the ticked rows, side by side in one row; an action shows only when it fits some of them. "Select all"
 * stays put so the TV focus has a place to return to.
 */
@Composable
private fun SelectionBar(
    count: Int, total: Int, focus: FocusRequester,
    pausable: Int, resumable: Int, retryable: Int, clearable: Int, stoppable: Int, deletable: Int,
    onSelectAll: () -> Unit, onSelectNone: () -> Unit, onDone: () -> Unit, onPause: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit,
    onRemove: () -> Unit, onStop: () -> Unit, onDelete: () -> Unit,
) {
    @Composable
    fun RowScope.Action(icon: ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
        val color = if (danger) Palette.danger else Palette.text
        Column(
            // As wide as its share of the row, but no wider than a thumb needs on a tablet.
            Modifier.weight(1f, fill = false).width(112.dp).clip(MaterialTheme.shapes.small).tvFocusIndicator()
                .clickable(role = Role.Button, onClick = onClick).heightIn(min = 56.dp).padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
        ) {
            Icon(icon, null, Modifier.size(22.dp), tint = color)
            BarLabel(text, color)
        }
    }
    Column(Modifier.fillMaxWidth().background(Palette.surface).padding(bottom = LocalBarSpace.current.bottom).semantics { contentDescription = "Selected downloads" }, horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(color = Palette.line)
        Column(Modifier.widthIn(max = 760.dp).fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$count selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                val all = total > 0 && count == total
                TextButton(onClick = if (all) onSelectNone else onSelectAll, modifier = Modifier.focusRequester(focus).tvFocusIndicator()) {
                    Text(if (all) "Select none" else "Select all")
                }
                TextButton(onClick = onDone, modifier = Modifier.tvFocusIndicator()) { Text("Done") }
            }
            if (count > 0) Row(Modifier.fillMaxWidth()) {
                if (pausable > 0) Action(Icons.Rounded.Pause, "Pause", onClick = onPause)
                if (resumable > 0) Action(Icons.Rounded.PlayArrow, "Resume", onClick = onResume)
                if (retryable > 0) Action(Icons.Rounded.Refresh, "Retry", onClick = onRetry)
                if (clearable > 0) Action(Icons.Rounded.Delete, "Remove", onClick = onRemove)
                if (stoppable > 0) Action(Icons.Rounded.Close, "Stop", danger = true, onClick = onStop)
                if (deletable > 0) Action(Icons.Rounded.Delete, "Delete", danger = true, onClick = onDelete)
            }
        }
    }
}

@Composable
private fun Notice(text: String) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = Gutter, vertical = 4.dp).clip(MaterialTheme.shapes.control)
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

/** What a finished download takes on the server, and the link it came from. */
private fun DownloadDto.savedLine(): String = listOfNotNull(
    bytesDone.takeIf { it > 0 }?.let(::formatBytes),
    source?.takeIf { it.isNotEmpty() }?.let { it + (quality?.takeIf { q -> q.isNotEmpty() }?.let { q -> " $q" } ?: "") },
).joinToString(" · ").ifEmpty { "Downloaded" }

/** The status, and the link it is using. */
private fun DownloadDto.statusLine(): String {
    val link = if (!source.isNullOrEmpty() && status != "failed") source + (quality?.takeIf { it.isNotEmpty() }?.let { " $it" } ?: "") else ""
    return listOf(statusText(), link).filter { it.isNotEmpty() }.joinToString(" · ")
}

/** The card a download sits on. Its parts are side by side, each a target of its own, so a remote reaches all of them. */
private fun Modifier.downloadRow(shape: Shape, gutter: Dp) = fillMaxWidth().padding(horizontal = gutter - 8.dp, vertical = 4.dp).clip(shape).background(Palette.surface)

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
    modifier: Modifier = Modifier,
) {
    val label = d.label()
    val fraction = d.fraction()
    val shape = MaterialTheme.shapes.medium
    val halted = d.status == "stopped" || d.status == "failed"
    Row(Modifier.downloadRow(shape, Gutter), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(
                modifier.fillMaxWidth().tvRemembersFocus("q${d.id}").clip(shape).tvFocusIndicator(shape)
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
                    Text(d.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(rowLabel(d), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    // A failure's reason is what to act on, so none of it is cut.
                    Text(d.statusLine(), style = MaterialTheme.typography.bodySmall, color = if (d.status == "failed") Palette.danger else Palette.muted)
                    if (d.status == "downloading" || d.status == "paused" || d.status == "resolving") {
                        val color = if (d.status == "paused") Palette.muted else Palette.accent
                        if (fraction != null) LinearProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3, drawStopIndicator = {})
                        else if (d.status != "paused") LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3)
                    }
                }
            }
            if (halted && !selecting) TextButton(
                onClick = { onAction("retry") },
                // Its words start under the row's text.
                modifier = Modifier.padding(start = 56.dp, bottom = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = "Retry download: $label" }.tvFocusIndicator(),
                shape = MaterialTheme.shapes.control,
            ) {
                Icon(Icons.Rounded.Refresh, null, Modifier.size(18.dp))
                Text("Retry download", Modifier.padding(start = 8.dp))
            }
        }
        if (!selecting) Row(Modifier.padding(horizontal = 4.dp)) {
            if (canMoveFirst) RowAction(Icons.Rounded.ArrowUpward, "Download $label next", onClick = onFirst)
            if (d.status in ActiveDownloadStatuses) RowAction(Icons.Rounded.Pause, "Pause $label") { onAction("pause") }
            else if (d.status == "paused") RowAction(Icons.Rounded.PlayArrow, "Resume $label") { onAction("resume") }
            RowAction(Icons.Rounded.Close, if (halted) "Remove $label" else "Stop $label and delete what it has", onClick = onStop)
        }
    }
}

@Composable
private fun RowAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.tvFocusIndicator()) { Icon(icon, description, tint = Palette.muted) }
}

@Composable
private fun GroupHead(head: DownloadDto, onOpen: () -> Unit, onDeleteAll: (() -> Unit)?) {
    val shape = MaterialTheme.shapes.medium
    Row(Modifier.fillMaxWidth().padding(horizontal = Gutter - 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).tvRemembersFocus("g${head.provider} ${head.url}").clip(shape).tvFocusIndicator(shape)
                .clickable(role = Role.Button, onClickLabel = "Open ${head.title}", onClick = onOpen)
                .padding(8.dp).heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Art(head, Modifier.size(32.dp, 48.dp))
            Column(Modifier.weight(1f)) {
                Text(head.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(head.provider, style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (onDeleteAll != null) Box(Modifier.padding(horizontal = 4.dp)) { RowAction(Icons.Rounded.Delete, "Delete all downloads of ${head.title}", onDeleteAll) }
    }
}

@Composable
private fun FinishedRow(
    d: DownloadDto, playing: Boolean, selecting: Boolean, picked: Boolean, onPick: () -> Unit, onPlay: () -> Unit, onOpen: () -> Unit, onAgain: () -> Unit,
    onSave: () -> Unit, onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = d.label()
    val shape = MaterialTheme.shapes.medium
    Row(Modifier.downloadRow(shape, Gutter), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(
                modifier.fillMaxWidth().tvRemembersFocus("d${d.id}").clip(shape).tvFocusIndicator(shape)
                    .then(
                        if (selecting) Modifier.toggleable(picked, role = Role.Checkbox, onValueChange = { onPick() })
                        // With no file there is nothing to play, so the row opens the title, as one in the queue does.
                        else if (d.missing) Modifier.clickable(role = Role.Button, onClickLabel = "Open ${d.title}", onClick = onOpen)
                        // Stays enabled while it opens, so the remote doesn't lose its place; a second press is ignored.
                        else Modifier.clickable(role = Role.Button, onClickLabel = "Play $label", onClick = onPlay),
                    )
                    .padding(start = 12.dp).heightIn(min = 64.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (selecting) Checkbox(picked, onCheckedChange = null, modifier = Modifier.semantics { contentDescription = d.pickLabel() })
                else if (d.missing) Icon(Icons.Rounded.ErrorOutline, null, tint = Palette.muted, modifier = Modifier.size(20.dp))
                else if (playing) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Palette.accent, trackColor = Palette.surface3)
                else Icon(Icons.Rounded.PlayArrow, null, tint = Palette.accent, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 10.dp)) {
                    Text(rowLabel(d), style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(if (d.missing) d.statusText() else d.savedLine(), style = MaterialTheme.typography.bodySmall, color = Palette.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            if (d.missing && !selecting) TextButton(
                onClick = onAgain,
                // Its words start under the row's text.
                modifier = Modifier.padding(start = 32.dp, bottom = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = "Download $label again" }.tvFocusIndicator(),
                shape = MaterialTheme.shapes.control,
            ) {
                Icon(Icons.Rounded.Download, null, Modifier.size(18.dp))
                Text("Download again", Modifier.padding(start = 8.dp))
            }
        }
        // The system downloader is a phone affordance; on TV the file stays on the server's machine.
        if (!selecting) Row(Modifier.padding(horizontal = 4.dp)) {
            if (!d.missing && !LocalTv.current) RowAction(Icons.Rounded.SaveAlt, "Save $label to this device", onSave)
            RowAction(Icons.Rounded.Delete, "Delete $label", onDelete)
        }
    }
}
