package com.istarvin.cloudstream.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.state.ToggleableState
import com.istarvin.cloudstream.data.linkName
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.istarvin.cloudstream.data.saveToDownloads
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

/** What a title's downloads are kept under while its episodes are shown. */
private fun DownloadDto.groupKey() = "$provider\n$url"

private val KeysSaver = Saver<Set<String>, ArrayList<String>>(save = { ArrayList(it) }, restore = { it.toSet() })

/** The rows of the screen from top to bottom, by the key each has in the list. */
internal fun rowKeys(queue: List<DownloadDto>, finished: List<List<DownloadDto>>, expanded: Set<String>): List<String> = buildList {
    queue.mapTo(this) { "q${it.id}" }
    for (group in finished) {
        val key = group.first().groupKey()
        if (group.size > 1) add("g$key")
        if (group.size == 1 || key in expanded) group.mapTo(this) { "d${it.id}" }
    }
}

/** Where the focus goes when the rows in [gone] leave [rows]: to the one that moves into their place, else to the one before. */
internal fun nextFocus(rows: List<String>, gone: Set<String>): List<String> {
    val at = rows.indexOfFirst { it in gone }.takeIf { it >= 0 } ?: return emptyList()
    return (rows.drop(at) + rows.take(at).reversed()).filter { it !in gone }
}

/** What the finished [items] take on the server. */
private fun sizeOf(items: List<DownloadDto>): Long = items.sumOf { if (it.missing) 0 else it.bytesDone }

/** Joined so that a line breaks between the parts and not inside "3 min left"; a long name may still break. */
private fun joined(parts: List<String>): String =
    parts.filter { it.isNotEmpty() }.joinToString("\u00a0· ") { if (it.length > 14) it else it.replace(' ', '\u00a0') }

/** Under the name of a title with several downloads. */
internal fun groupLine(items: List<DownloadDto>): String {
    val size = sizeOf(items)
    return joined(listOf(
        "${items.size} ${if (items.all { it.episode != null }) "episodes" else "videos"}",
        if (size > 0) formatBytes(size) else "", items.first().provider,
    ))
}

/** Includes the title, which a bare "S1 E2" doesn't say. */
private fun DownloadDto.pickLabel(): String = if (episode != null) "$title, ${label()}" else label()

@Composable
fun DownloadsScreen(onTitle: (String, String) -> Unit, onBrowse: () -> Unit) {
    val context = LocalContext.current
    val downloads = context.app.downloads
    val api = context.app.api
    val onDevice = LocalOnDevice.current
    val place = if (onDevice) "this device" else "the server"
    // Files that the app alone can see, and doesn't list, would only take up room.
    val keep = "Keep files".takeUnless { onDevice }
    fun orKeep(what: String) = if (onDevice) "." else ", or only remove $what from this list and keep the files."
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
    /** The titles whose episodes are shown. */
    var expanded by rememberSaveable(stateSaver = KeysSaver) { mutableStateOf<Set<String>>(emptySet()) }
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
    val rows = remember(queue, finished, expanded) { rowKeys(queue, finished, expanded) }
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    /** Rows a remote has asked to delete, and where its focus goes once they are gone. */
    var leaving by remember { mutableStateOf<Pair<Set<String>, List<String>>?>(null) }
    fun leave(items: List<DownloadDto>) {
        if (!tv || selecting) return
        val ids = items.mapTo(HashSet()) { it.id }
        val gone = queue.filter { it.id in ids }.map { "q${it.id}" } +
            finished.flatten().filter { it.id in ids }.map { "d${it.id}" } +
            finished.filter { group -> group.all { it.id in ids } }.map { "g${it.first().groupKey()}" }
        leaving = gone.toSet().let { it to nextFocus(rows, it) }
    }
    fun toggleSelecting() { selecting = !selecting; selected = emptySet() }
    fun pick(d: DownloadDto) { selected = if (d.id in selected) selected - d.id else selected + d.id }
    fun pickAll(items: List<DownloadDto>) {
        val ids = items.map { it.id }
        selected = if (selected.containsAll(ids)) selected - ids.toSet() else selected + ids
    }
    fun toggleGroup(key: String) { expanded = if (key in expanded) expanded - key else expanded + key }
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
            val target = if (selecting) rowFocus[rows.firstOrNull()] ?: selectToggle else selectToggle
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
    /** Copies a finished file of the app's own server, which the system downloader can't reach. In the app's scope: it can take a while. */
    fun copy(d: DownloadDto) {
        val app = context.app
        say("Saving ${d.label()} to Downloads")
        downloads.launch {
            val said = try {
                saveToDownloads(app, api.downloadFileUrl(d.id), saveFileName(d))
                "Saved ${d.label()} to Downloads"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                "Couldn't save ${d.label()}: ${e.userMessage()}"
            }
            Toast.makeText(app, said, Toast.LENGTH_LONG).show()
        }
    }
    /** Hands a finished file to the system downloader, which fetches it from the server with this device's token and shows its own progress notification. */
    fun save(d: DownloadDto) {
        if (onDevice) return copy(d)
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

    // Not before the dialog is gone, which has the focus until then.
    LaunchedEffect(rows, anyDialog) {
        val (gone, next) = leaving ?: return@LaunchedEffect
        if (anyDialog || rows.any { it in gone }) return@LaunchedEffect
        // The dialog's window hands the focus back in the first frame, and what then has it may be a button above the list.
        repeat(2) { withFrameNanos { } }
        leaving = null
        next.firstOrNull { it in rows }?.let { key -> runCatching { rowFocus[key]?.requestFocus() } }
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
    fun removeRow(d: DownloadDto) { if (d.bytesDone > 0) asking = d to Ask.Remove else { leave(listOf(d)); scope.launch { attempt { downloads.bulk(BulkAction.Clear, listOf(d)) } } } }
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
                val details = api.details(d.provider, d.url, d.data)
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
        leave(ask.items)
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
        if (kind != Ask.Cancel) leave(listOf(d))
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
        pausable.takeIf { it.isNotEmpty() }?.let { MenuAction("Pause all", Lucide.Pause) { bulk(BulkAction.Pause, it) } },
        resumable.takeIf { it.isNotEmpty() }?.let { MenuAction("Resume all", Lucide.Play) { bulk(BulkAction.Resume, it) } },
        retryable.takeIf { it.isNotEmpty() }?.let { MenuAction("Retry failed", Lucide.RotateCw) { bulk(BulkAction.Retry, it) } },
        clearable.takeIf { it.isNotEmpty() }?.let { MenuAction("Clear failed", Lucide.Trash2) { clearFailed() } },
        stoppable.takeIf { it.isNotEmpty() }?.let { MenuAction("Stop all", Lucide.X, danger = true) { askingAll = AskAll(BulkAction.Stop) } },
    )
    val tools: @Composable (List<MenuAction>) -> Unit = { actions ->
        TextButton(
            onClick = ::toggleSelecting, shape = MaterialTheme.shapes.control,
            modifier = Modifier.heightIn(min = 48.dp).focusRequester(selectToggle).tvFocusIndicator(),
            colors = ButtonDefaults.textButtonColors(contentColor = Palette.muted),
        ) {
            Icon(Lucide.ListChecks, null, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text("Select")
        }
        if (actions.isNotEmpty()) MoreActions(actions, "Actions for all unfinished downloads")
    }
    fun entry(key: String) = Modifier.focusRequester(rowFocus.getOrPut(key) { FocusRequester() })

    val bar = LocalBarSpace.current
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        // The bar sits below the list, not over it, so every row can be reached and a remote can move between the two.
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.widthIn(max = pageWidth()).fillMaxSize().align(Alignment.TopCenter), state = listState, contentPadding = PaddingValues(top = bar.top, bottom = 32.dp + if (selecting) 0.dp else bar.bottom)) {
                item { ScreenHeading("Downloads", subtitle = if (onDevice) "Episodes and movies saved on this device, to watch without a connection." else "Episodes and movies saved on the server. They keep downloading when you close the app.", bottom = 12.dp) { CastButton() } }
                if (loaded && !connected) item { Notice("Lost the connection to the server. Reconnecting…") }
                if (serverTools != null && !downloads.available) item { Notice(downloads.unavailableReason()) }

                if (queue.isNotEmpty()) {
                    item(key = "queue-head") { SectionHead(queueTitle(queue), queue.size.toString(), first = true) { if (!selecting) tools(bulkActions) } }
                    itemsIndexed(queue, key = { _, d -> "q" + d.id }) { i, d -> JoinedRow(i, queue.size) {
                        QueueRow(
                            d, canMoveFirst = d.status == "pending" && pendingIds.firstOrNull() != d.id,
                            selecting = selecting, picked = d.id in selected, onPick = { pick(d) },
                            onOpen = { onTitle(d.provider, d.url) },
                            onFirst = { first(d) },
                            onAction = { act(d, it) },
                            onStop = { if (d.status == "stopped" || d.status == "failed") removeRow(d) else asking = d to Ask.Cancel },
                            modifier = Modifier.cardMotion(this), mainModifier = entry("q${d.id}"),
                        )
                    } }
                }
                if (finished.isNotEmpty()) {
                    val size = sizeOf(finished.flatten())
                    item(key = "finished-head") { SectionHead("Downloaded", if (size > 0) formatBytes(size) else null, first = queue.isEmpty()) { if (!selecting && queue.isEmpty()) tools(emptyList()) } }
                    finished.forEachIndexed { at, group ->
                        val head = group.first()
                        val gap = Modifier.padding(top = if (at == 0) 0.dp else 12.dp)
                        fun saved(d: DownloadDto) = Saved(
                            d, playing = playingId == d.id, selecting = selecting, picked = d.id in selected, onPick = { pick(d) },
                            onMain = { if (d.missing) again(d) else play(d) }, onOpen = { onTitle(d.provider, d.url) },
                            onSave = { saveToDevice(d) }, onDelete = { asking = d to Ask.Delete },
                        )
                        if (group.size == 1) item(key = "d" + head.id) { JoinedRow(0, 1) { SavedTitle(saved(head), Modifier.cardMotion(this).then(gap), entry("d${head.id}")) } }
                        else {
                            val key = head.groupKey()
                            val open = key in expanded
                            val rows = if (open) group.size + 1 else 1
                            item(key = "g$key") {
                                JoinedRow(0, rows) {
                                    GroupHead(
                                        group, open, selecting, picked = group.count { it.id in selected },
                                        onToggle = { toggleGroup(key) }, onPick = { pickAll(group) },
                                        onOpen = { onTitle(head.provider, head.url) }, onDeleteAll = { askingSeries = AskDelete(group, head.title) },
                                        modifier = Modifier.cardMotion(this).then(gap), mainModifier = entry("g$key"),
                                    )
                                }
                            }
                            if (open) itemsIndexed(group, key = { _, d -> "d" + d.id }) { i, d -> JoinedRow(i + 1, rows) { SavedEpisode(saved(d), Modifier.cardMotion(this), entry("d${d.id}")) } }
                        }
                    }
                }
                if (!loaded) item {
                    when {
                        denied -> ErrorBox("The server no longer accepts this device. Sign in again to see your downloads.", onRetry = downloads::retry)
                        !connected -> ErrorBox(UNREACHABLE, onRetry = downloads::retry)
                        else -> DownloadsLoading()
                    }
                }
                else if (queue.isEmpty() && finished.isEmpty()) item {
                    EmptyState(
                        Lucide.Download, "Nothing downloaded yet",
                        "Use the download button on an episode or a movie to save it on $place. Links are picked with your download profile in Settings.",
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
            "Delete the videos and their subtitles from $place" + orKeep("them"),
            "Delete files", onDismiss = { if (!working) askingSeries = null },
            other = keep, onOther = { deleteSeries(ask, false) }, busy = working,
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
                ", and what it has saved so far is deleted from $place. Finished downloads are not touched.",
            if (all.ids != null) "Stop and delete" else "Stop all and delete", dismiss, dismiss = "Keep downloading", busy = working, onConfirm = confirm,
        ) else ConfirmDialog(
            "Remove $n failed or stopped $noun?",
            "They are removed from this list and the parts that were saved are deleted from $place.",
            "Remove", dismiss, busy = working, onConfirm = confirm,
        )
    }

    asking?.let { (d, kind) ->
        val name = d.label()
        val dismiss = { if (!working) asking = null }
        when (kind) {
            Ask.Cancel -> ConfirmDialog(
                "Stop $name?", "The download stops and what it has saved so far is deleted from $place.",
                "Stop and delete", dismiss, dismiss = "Keep downloading", busy = working,
            ) { confirm(d, kind, true) }
            Ask.Remove -> ConfirmDialog(
                "Remove $name?", "It is removed from this list and the part that was saved is deleted from $place.",
                "Remove", dismiss, busy = working,
            ) { confirm(d, kind, true) }
            Ask.Delete -> ConfirmDialog(
                "Delete $name?",
                if (d.missing) "The video can't be found on $place. Delete what is left of it, such as subtitles" + if (onDevice) "." else ", or only remove it from this list."
                else "Delete the video and its subtitles from $place" + orKeep("it"),
                "Delete files", dismiss, other = keep, onOther = { confirm(d, kind, false) }, busy = working,
            ) { confirm(d, kind, true) }
        }
    }
}

private class MenuAction(val label: String, val icon: ImageVector, val danger: Boolean = false, val onClick: () -> Unit)

/** Several actions, out of the way behind one button. */
@Composable
private fun MoreActions(actions: List<MenuAction>, description: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.Ellipsis, description, tint = Palette.muted) }
        AppMenu(open, { open = false }) {
            val first = remember { FocusRequester() }
            InitialTvFocus(first)
            actions.forEachIndexed { i, action ->
                val color = if (action.danger) Palette.danger else MaterialTheme.colorScheme.onSurface
                AppMenuItem(
                    action.label, icon = action.icon, color = color,
                    onClick = { open = false; action.onClick() },
                    modifier = if (i == 0) Modifier.focusRequester(first) else Modifier,
                )
            }
        }
    }
}

/** A section's name, with how many or how much is in it, and what acts on the whole of it. */
@Composable
private fun SectionHead(title: String, note: String? = null, first: Boolean = false, actions: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(start = Gutter, end = Gutter - 12.dp, top = if (first) 0.dp else 16.dp, bottom = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            buildAnnotatedString {
                append(title)
                if (note != null) withStyle(SpanStyle(color = Palette.muted, fontWeight = FontWeight.Medium, fontSize = MaterialTheme.typography.bodyMedium.fontSize)) { append("  $note") }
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
        Column(Modifier.widthIn(max = pageWidth()).fillMaxWidth().padding(horizontal = Gutter, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("$count selected", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                val all = total > 0 && count == total
                TextButton(onClick = if (all) onSelectNone else onSelectAll, modifier = Modifier.focusRequester(focus).tvFocusIndicator()) {
                    Text(if (all) "Select none" else "Select all")
                }
                TextButton(onClick = onDone, modifier = Modifier.tvFocusIndicator()) { Text("Done") }
            }
            if (count > 0) Row(Modifier.fillMaxWidth()) {
                if (pausable > 0) Action(Lucide.Pause, "Pause", onClick = onPause)
                if (resumable > 0) Action(Lucide.Play, "Resume", onClick = onResume)
                if (retryable > 0) Action(Lucide.RotateCw, "Retry", onClick = onRetry)
                if (clearable > 0) Action(Lucide.Trash2, "Remove", onClick = onRemove)
                if (stoppable > 0) Action(Lucide.X, "Stop", danger = true, onClick = onStop)
                if (deletable > 0) Action(Lucide.Trash2, "Delete", danger = true, onClick = onDelete)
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
        Icon(Lucide.CircleAlert, null, tint = Palette.muted, modifier = Modifier.size(20.dp))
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

/** A finished download: its size, the link it came from and, for a title's only one, the [provider]; or that the file is gone. */
private fun DownloadDto.savedLine(provider: String = ""): String =
    if (missing) statusText()
    else joined(listOf(if (bytesDone > 0) formatBytes(bytesDone) else "", linkName(), provider)).ifEmpty { "Downloaded" }

/** The status, and the link it is using. */
private fun DownloadDto.statusLine(): String {
    val status = statusText()
    // An error is a sentence: it wraps like one.
    if (this.status == "failed" || !error.isNullOrEmpty()) return status
    return joined(status.split(" · ") + linkName())
}

private val LeadWidth = 48.dp
private val RowPadding = 14.dp
/** Where the words of a row begin: after the first column, which has the artwork, what plays or what picks. */
private val RowTextStart = RowPadding + LeadWidth + 14.dp

/** Phones have room for two buttons beside an unfinished download and one beside a finished one; "…" has the others. */
@Composable
private fun compact() = !LocalTv.current && LocalCatalogLayout.current.width < 600.dp

/** Rows glide to their new place when a title opens or closes, or something above them goes. */
private fun Modifier.cardMotion(item: LazyItemScope): Modifier =
    with(item) { animateItem(fadeInSpec = tween(200), placementSpec = tween(200), fadeOutSpec = tween(90)) }

/** One row of a card. Its parts are side by side, each a target of its own, so a remote reaches all of them. */
@Composable
private fun CardRow(modifier: Modifier, picked: Boolean, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = Gutter).clip(LocalRowShape.current)
            .background(if (picked) ChosenFill.compositeOver(Palette.surface) else Palette.surface).rowDivider(RowTextStart),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

/** The part of a row that reacts as a whole to [interaction]; [key] is what a TV finds it again by. */
@Composable
private fun RowScope.RowMain(key: String, modifier: Modifier, interaction: Modifier, vertical: Dp = 12.dp, content: @Composable RowScope.() -> Unit) {
    val shape = LocalRowShape.current
    Row(
        modifier.weight(1f).tvRemembersFocus(key).clip(shape).rowFocus(shape).then(interaction)
            .heightIn(min = 60.dp).padding(start = RowPadding, end = if (LocalTv.current) 16.dp else 8.dp, top = vertical, bottom = vertical),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), content = content,
    )
}

/** The first column with artwork, and what lies on it. */
@Composable
private fun ArtLead(d: DownloadDto, mark: (@Composable () -> Unit)? = null) {
    Box(Modifier.size(LeadWidth, 72.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().clip(MaterialTheme.shapes.small).background(Palette.surface2), contentAlignment = Alignment.Center) {
            val request = imageRequest(d.poster)
            if (request != null) AsyncImage(request, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else if (mark == null) Icon(Lucide.Film, null, Modifier.size(20.dp), tint = Palette.muted)
        }
        mark?.invoke()
    }
}

/** What pressing a finished download does: it plays, or is downloaded again when its file is gone. */
@Composable
private fun PlayMark(s: Saved, onArt: Boolean) {
    Box(
        Modifier.size(if (onArt) 32.dp else 36.dp).clip(CircleShape).background(if (onArt) Color.Black.copy(alpha = 0.6f) else Palette.surface3),
        contentAlignment = Alignment.Center,
    ) {
        val tint = if (onArt) Palette.onImage else Palette.text
        if (s.playing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = tint, trackColor = Color.Transparent)
        else Icon(if (s.d.missing) Lucide.RotateCw else Lucide.PlayFilled, null, Modifier.size(16.dp), tint = tint)
    }
}

/** The round check of the selection, which takes the place of what plays. */
@Composable
private fun CheckMark(state: ToggleableState, description: String) {
    val on = state != ToggleableState.Off
    Box(
        Modifier.size(26.dp).clip(CircleShape).background(if (on) Palette.accent else Color.Black.copy(alpha = 0.55f))
            .border(2.dp, if (on) Palette.accent else Palette.onImage, CircleShape).semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        if (on) Icon(if (state == ToggleableState.On) Lucide.CheckBold else Lucide.Minus, null, Modifier.size(16.dp), tint = Palette.accentInk)
    }
}

@Composable
private fun RowScope.RowWords(content: @Composable () -> Unit) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}

@Composable
private fun NameText(text: String) = Text(text, style = MaterialTheme.typography.titleMedium.copy(fontSize = MaterialTheme.typography.bodyLarge.fontSize), maxLines = 2, overflow = TextOverflow.Ellipsis)

@Composable
private fun LabelText(text: String) = Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)

@Composable
private fun NoteText(text: String, color: Color = Palette.muted, maxLines: Int = Int.MAX_VALUE) =
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, maxLines = maxLines, overflow = TextOverflow.Ellipsis)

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
    modifier: Modifier,
    mainModifier: Modifier,
) {
    val label = d.label()
    val fraction = d.fraction()
    val halted = d.status == "stopped" || d.status == "failed"
    // A phone has no room for the numbers or a failure's reason beside the artwork, so they go under the whole row.
    val below = compact() && d.status in setOf("downloading", "paused", "resolving", "failed")
    val interaction =
        if (selecting) Modifier.toggleable(picked, role = Role.Checkbox, onValueChange = { onPick() })
        else Modifier.clickable(role = Role.Button, onClickLabel = "Open ${d.title}", onClick = onOpen).semantics { stateDescription = d.statusName() }
    val progress: @Composable () -> Unit = {
        // Numbers that change never wrap, so the row keeps its height. A failure's reason is what to act on, so none of it
        // is cut. Under the row, the link's name is left out: it is beside the artwork.
        NoteText(
            if (below) d.statusText() else d.statusLine(), if (d.status == "failed") Palette.danger else Palette.muted,
            maxLines = if (d.status == "downloading") 1 else Int.MAX_VALUE,
        )
        if (d.status == "downloading" || d.status == "paused" || d.status == "resolving") {
            val color = if (d.status == "paused") Palette.muted else Palette.accent
            if (fraction != null) LinearProgressIndicator(progress = { fraction }, Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3, drawStopIndicator = {})
            else if (d.status != "paused") LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp).height(4.dp), color = color, trackColor = Palette.surface3)
        }
    }
    val words: @Composable RowScope.() -> Unit = {
        ArtLead(d, if (selecting) ({ CheckMark(ToggleableState(picked), d.pickLabel()) }) else null)
        RowWords {
            NameText(d.title)
            LabelText(rowLabel(d))
            if (!below) progress()
            else d.linkName().takeIf { it.isNotEmpty() }?.let { NoteText(it, maxLines = 1) }
        }
    }
    val buttons: @Composable () -> Unit = {
        if (!selecting) Row(Modifier.padding(end = 4.dp)) {
            val folded = canMoveFirst && compact()
            if (canMoveFirst && !folded) RowAction(Lucide.ArrowUp, "Download $label next", onClick = onFirst)
            // One button for all three, so a remote stays on it when the status changes.
            val main = when {
                d.status in ActiveDownloadStatuses -> Triple(Lucide.Pause, "Pause $label", "pause")
                d.status == "paused" -> Triple(Lucide.Play, "Resume $label", "resume")
                halted -> Triple(Lucide.RotateCw, "Retry download: $label", "retry")
                else -> null
            }
            main?.let { (icon, description, action) -> RowAction(icon, description) { onAction(action) } }
            if (folded) MoreActions(
                listOf(MenuAction("Download next", Lucide.ArrowUp, onClick = onFirst), MenuAction("Stop and delete", Lucide.X, danger = true, onClick = onStop)),
                "More actions for ${d.pickLabel()}",
            ) else RowAction(Lucide.X, if (halted) "Remove $label" else "Stop $label and delete what it has", onClick = onStop)
        }
    }
    CardRow(modifier, picked = selecting && picked) {
        if (below) {
            val shape = LocalRowShape.current
            Column(mainModifier.weight(1f).clip(shape).rowFocus(shape).then(interaction).padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).padding(start = RowPadding, end = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), content = words)
                    buttons()
                }
                Column(Modifier.padding(horizontal = RowPadding), verticalArrangement = Arrangement.spacedBy(2.dp)) { progress() }
            }
        } else {
            RowMain("q${d.id}", mainModifier, interaction, content = words)
            buttons()
        }
    }
}

@Composable
private fun RowAction(icon: ImageVector, description: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.tvFocusIndicator()) { Icon(icon, description, Modifier.size(20.dp), tint = Palette.muted) }
}

/** A finished download and what can be done with it. */
private class Saved(
    val d: DownloadDto, val playing: Boolean, val selecting: Boolean, val picked: Boolean, val onPick: () -> Unit,
    /** Plays it, or downloads it again when its file is gone. */
    val onMain: () -> Unit,
    val onOpen: () -> Unit, val onSave: () -> Unit, val onDelete: () -> Unit,
) {
    fun mainLabel() = if (d.missing) "Download ${d.label()} again" else "Play ${d.label()}"
}

/** Plays, or picks while selecting. Stays enabled while it opens, so the remote doesn't lose its place; a second press is ignored. */
private fun Modifier.presses(s: Saved): Modifier =
    if (s.selecting) toggleable(s.picked, role = Role.Checkbox, onValueChange = { s.onPick() })
    else clickable(role = Role.Button, onClickLabel = s.mainLabel(), onClick = s.onMain)

/**
 * A title's row on a touch screen, as two targets side by side: the poster, and the words with the rest of the row.
 * [modifier] and [interaction] are the latter's.
 */
@Composable
private fun RowScope.PosterAndRest(
    d: DownloadDto, poster: Modifier.() -> Modifier, mark: (@Composable () -> Unit)?, modifier: Modifier, interaction: Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val small = MaterialTheme.shapes.small
    Box(Modifier.padding(start = RowPadding, top = 12.dp, bottom = 12.dp).clip(small).rowFocus(small).poster()) { ArtLead(d, mark) }
    val shape = LocalRowShape.current
    Row(
        modifier.weight(1f).clip(shape).rowFocus(shape).then(interaction)
            .heightIn(min = 96.dp).padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp), content = content,
    )
}

/**
 * A title with several downloads: pressing it shows them, or hides them again. On a touch screen its poster opens the
 * title's page instead; a remote finds the page behind "…".
 */
@Composable
private fun GroupHead(
    items: List<DownloadDto>, open: Boolean, selecting: Boolean, picked: Int,
    onToggle: () -> Unit, onPick: () -> Unit, onOpen: () -> Unit, onDeleteAll: () -> Unit,
    modifier: Modifier, mainModifier: Modifier,
) {
    val head = items.first()
    val state = when (picked) { 0 -> ToggleableState.Off; items.size -> ToggleableState.On; else -> ToggleableState.Indeterminate }
    val change = if (open) "Hide the downloads" else "Show the downloads"
    val turn by animateFloatAsState(if (open) 180f else 0f, tween(200), label = "arrow")
    val arrow: @Composable (String?) -> Unit = { Icon(Lucide.ChevronDown, it, Modifier.size(20.dp).rotate(turn), tint = Palette.muted) }
    val press =
        if (selecting) Modifier.triStateToggleable(state, role = Role.Checkbox, onClick = onPick)
        else Modifier.clickable(role = Role.Button, onClickLabel = change, onClick = onToggle).semantics { stateDescription = if (open) "Expanded" else "Collapsed" }
    val words: @Composable RowScope.() -> Unit = {
        RowWords {
            NameText(head.title)
            NoteText(groupLine(items))
            val gone = items.count { it.missing }
            if (gone > 0) NoteText("$gone can't be found", Palette.warning)
        }
        if (!selecting) arrow(null)
    }
    CardRow(modifier, picked = selecting && state == ToggleableState.On) {
        if (selecting || LocalTv.current) RowMain("g${head.provider} ${head.url}", mainModifier, press) {
            ArtLead(head, if (selecting) ({ CheckMark(state, "All ${items.size} downloads of ${head.title}") }) else null)
            words()
        } else PosterAndRest(
            head,
            poster = { clickable(role = Role.Button, onClickLabel = "Open ${head.title}", onClick = onOpen).semantics { contentDescription = "Open ${head.title}" } },
            mark = null, modifier = mainModifier, interaction = press, content = words,
        )
        // While selecting, pressing the row picks the title, so the arrow is a button of its own.
        Box(Modifier.padding(end = 4.dp)) {
            if (selecting) IconButton(onClick = onToggle, modifier = Modifier.tvFocusIndicator()) { arrow("$change of ${head.title}") }
            else MoreActions(
                listOf(MenuAction("Open title page", Lucide.Info, onClick = onOpen), MenuAction("Delete all ${items.size}", Lucide.Trash2, danger = true, onClick = onDeleteAll)),
                "More actions for ${head.title}",
            )
        }
    }
}

/** One of a title's downloads, under its [GroupHead]. */
@Composable
private fun SavedEpisode(s: Saved, modifier: Modifier, mainModifier: Modifier) {
    val d = s.d
    CardRow(modifier, picked = s.selecting && s.picked) {
        RowMain("d${d.id}", mainModifier, Modifier.presses(s), vertical = 10.dp) {
            Box(Modifier.width(LeadWidth), contentAlignment = Alignment.Center) {
                if (s.selecting) CheckMark(ToggleableState(s.picked), d.pickLabel()) else PlayMark(s, onArt = false)
            }
            RowWords {
                Text(rowLabel(d), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium), maxLines = 1, overflow = TextOverflow.Ellipsis)
                NoteText(d.savedLine(), if (d.missing) Palette.warning else Palette.muted)
            }
        }
        if (!s.selecting) SavedActions(s)
    }
}

/**
 * A title with a single download, all in one row. On a touch screen the poster plays and the rest opens the title's page,
 * like a Continue-watching card; a remote plays from the whole row and finds the page behind "…".
 */
@Composable
private fun SavedTitle(s: Saved, modifier: Modifier, mainModifier: Modifier) {
    val d = s.d
    val words: @Composable RowScope.() -> Unit = {
        RowWords {
            NameText(d.title)
            rowLabel(d).takeIf { it != "Movie" }?.let { LabelText(it) }
            NoteText(d.savedLine(d.provider), if (d.missing) Palette.warning else Palette.muted)
        }
    }
    CardRow(modifier, picked = s.selecting && s.picked) {
        if (s.selecting || LocalTv.current) RowMain("d${d.id}", mainModifier, Modifier.presses(s)) {
            ArtLead(d) { if (s.selecting) CheckMark(ToggleableState(s.picked), d.pickLabel()) else PlayMark(s, onArt = true) }
            words()
        } else PosterAndRest(
            d,
            poster = { presses(s).semantics { contentDescription = s.mainLabel() } },
            mark = { PlayMark(s, onArt = true) }, modifier = mainModifier,
            interaction = Modifier.clickable(role = Role.Button, onClickLabel = "Open ${d.title}", onClick = s.onOpen), content = words,
        )
        if (!s.selecting) SavedActions(s, alone = true)
    }
}

/** The buttons beside a finished download. The system downloader is a phone affordance; on TV the file stays on the server's machine. */
@Composable
private fun SavedActions(s: Saved, alone: Boolean = false) {
    val label = s.d.label()
    val delete = MenuAction("Delete", Lucide.Trash2, danger = true, onClick = s.onDelete)
    Row(Modifier.padding(end = 4.dp)) {
        when {
            LocalTv.current && alone -> MoreActions(listOf(MenuAction("Open title page", Lucide.Info, onClick = s.onOpen), delete), "More actions for ${s.d.pickLabel()}")
            s.d.missing || LocalTv.current -> RowAction(Lucide.Trash2, "Delete $label", s.onDelete)
            compact() -> MoreActions(listOf(MenuAction(if (LocalOnDevice.current) "Save to Downloads" else "Save to this device", Lucide.Download, onClick = s.onSave), delete), "More actions for ${s.d.pickLabel()}")
            else -> {
                RowAction(Lucide.Download, if (LocalOnDevice.current) "Save $label to Downloads" else "Save $label to this device", s.onSave)
                RowAction(Lucide.Trash2, "Delete $label", s.onDelete)
            }
        }
    }
}

/** Cards that are still loading. */
@Composable
private fun DownloadsLoading() {
    Column(Modifier.padding(top = 16.dp).clearAndSetSemantics { contentDescription = "Loading downloads" }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(3) {
            JoinedRow(0, 1) {
                CardRow(Modifier, picked = false) {
                    Row(Modifier.padding(horizontal = RowPadding, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Box(Modifier.size(LeadWidth, 72.dp).loadingFill(MaterialTheme.shapes.small))
                        Column {
                            LinePlaceholder(MaterialTheme.typography.bodyLarge.lineHeight, Modifier.width(180.dp))
                            LinePlaceholder(MaterialTheme.typography.bodySmall.lineHeight, Modifier.width(110.dp))
                        }
                    }
                }
            }
        }
    }
}

/** On a TV the page starts level with all the others, beside the rail. */
@Composable
private fun pageWidth() = if (LocalTv.current) Dp.Unspecified else 760.dp
