package com.istarvin.cloudstream.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ActiveDownloadStatuses
import com.istarvin.cloudstream.data.BulkAction
import com.istarvin.cloudstream.data.targets
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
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

/** A question about every download in [targets]: stop them all, or clear the failed and stopped ones. */
private class AskAll(val action: BulkAction, val targets: List<DownloadDto>)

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
    val tools by downloads.tools.collectAsState()
    DisposableEffect(Unit) {
        val release = downloads.use(scope)
        onDispose(release)
    }

    val queue = downloadQueue(list)
    val pendingIds = queue.filter { it.status == "pending" }.map { it.id }
    val finished = finishedDownloads(list)
    val pausable = queue.targets(BulkAction.Pause)
    val resumable = queue.targets(BulkAction.Resume)
    val retryable = queue.targets(BulkAction.Retry)
    val stoppable = queue.targets(BulkAction.Stop)
    val clearable = queue.targets(BulkAction.Clear)
    var asking by remember { mutableStateOf<Pair<DownloadDto, Ask>?>(null) }
    var askingSeries by remember { mutableStateOf<List<DownloadDto>?>(null) }
    var askingAll by remember { mutableStateOf<AskAll?>(null) }
    var working by remember { mutableStateOf(false) }
    fun say(text: String) { scope.launch { snackbar.showSnackbar(text) } }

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
    fun clearFailed() { if (clearable.any { it.bytesDone > 0 }) askingAll = AskAll(BulkAction.Clear, clearable) else bulk(BulkAction.Clear, clearable) }
    fun first(d: DownloadDto) { scope.launch { attempt { downloads.reorder(listOf(d.id) + pendingIds.filter { it != d.id }) } } }
    /** Plays the finished copy: the server puts its "Downloaded" link first, so this is the same as playing the episode. */
    fun play(d: DownloadDto) {
        scope.launch {
            try {
                val details = api.details(d.provider, d.url)
                playEpisode(context, scope, details, d.data) { snackbar.showSnackbar(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                say("Couldn't open ${d.label()}: ${e.userMessage()}")
            }
        }
    }
    /** Deletes every finished download of one title; stays open when the server refuses, so it can be retried. */
    fun deleteSeries(items: List<DownloadDto>, files: Boolean) {
        if (working) return
        working = true
        scope.launch {
            try {
                val result = downloads.removeMany(items, files)
                if (result.error == null) {
                    askingSeries = null
                    say("Deleted ${result.queued} download${if (result.queued == 1) "" else "s"}")
                } else {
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
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item { ScreenHeading("Downloads", subtitle = "Episodes and movies saved on the server. They keep downloading when you close the app.") { CastButton() } }
            if (!connected) item { Notice("Lost the connection to the server. Reconnecting…") }
            if (tools != null && !downloads.available) item { Notice(downloads.unavailableReason()) }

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
                        onStop = { askingAll = AskAll(BulkAction.Stop, stoppable) },
                    )
                }
                items(queue, key = { "q" + it.id }) { d ->
                    QueueRow(
                        d, canMoveFirst = d.status == "pending" && pendingIds.firstOrNull() != d.id,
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
                    item(key = "g" + head.provider + head.url) { GroupHead(head, onOpen = { onTitle(head.provider, head.url) }, onDeleteAll = if (group.size > 1) ({ askingSeries = group }) else null) }
                    items(group, key = { "d" + it.id }) { d -> FinishedRow(d, onPlay = { play(d) }, onDelete = { asking = d to Ask.Delete }) }
                }
            }
            if (!loaded && queue.isEmpty() && finished.isEmpty()) item { Loading() }
            else if (queue.isEmpty() && finished.isEmpty()) item {
                EmptyState(
                    Icons.Rounded.Download, "Nothing downloaded yet",
                    "Use the download button on an episode, a movie or a source to save it on the server. Links are picked with your download profile in Settings.",
                    actionLabel = "Browse titles", onAction = onBrowse,
                )
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }

    askingSeries?.let { items ->
        val dismiss = { if (!working) askingSeries = null }
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text("Delete all ${items.size} downloads of ${items.first().title}?") },
            text = { Text("Delete the videos and their subtitles from the server, or only remove them from this list and keep the files.") },
            confirmButton = { TextButton(onClick = { deleteSeries(items, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Delete files") } },
            dismissButton = {
                Row {
                    TextButton(onClick = dismiss, modifier = Modifier.tvFocusIndicator()) { Text("Cancel") }
                    TextButton(onClick = { deleteSeries(items, false) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Keep files") }
                }
            },
        )
    }

    askingAll?.let { all ->
        val n = all.targets.size
        val noun = "$n download${if (n == 1) "" else "s"}"
        val dismiss = { if (!working) askingAll = null }
        val stop = all.action == BulkAction.Stop
        AlertDialog(
            onDismissRequest = dismiss,
            title = { Text(if (stop) "Stop $noun?" else "Remove $n failed or stopped download${if (n == 1) "" else "s"}?") },
            text = {
                Text(
                    if (stop) "Everything that is running, waiting or paused stops, and what it has saved so far is deleted from the server. Finished downloads are not touched."
                    else "They are removed from this list and the parts that were saved are deleted from the server.",
                )
            },
            confirmButton = {
                TextButton(onClick = { bulk(all.action, all.targets) { askingAll = null } }, enabled = !working, modifier = Modifier.tvFocusIndicator()) {
                    Text(if (stop) "Stop all and delete" else "Remove")
                }
            },
            dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.tvFocusIndicator()) { Text(if (stop) "Keep downloading" else "Cancel") } },
        )
    }

    asking?.let { (d, kind) ->
        val name = d.label()
        val dismiss = { if (!working) asking = null }
        when (kind) {
            Ask.Cancel -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Stop $name?") },
                text = { Text("The download stops and what it has saved so far is deleted from the server.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Stop and delete") } },
                dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.tvFocusIndicator()) { Text("Keep downloading") } },
            )
            Ask.Remove -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Remove $name?") },
                text = { Text("It is removed from this list and the part that was saved is deleted from the server.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Remove") } },
                dismissButton = { TextButton(onClick = dismiss, modifier = Modifier.tvFocusIndicator()) { Text("Cancel") } },
            )
            Ask.Delete -> AlertDialog(
                onDismissRequest = dismiss,
                title = { Text("Delete $name?") },
                text = { Text("Delete the video and its subtitles from the server, or only remove it from this list and keep the files.") },
                confirmButton = { TextButton(onClick = { confirm(d, kind, true) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Delete files") } },
                dismissButton = {
                    Row {
                        TextButton(onClick = dismiss, modifier = Modifier.tvFocusIndicator()) { Text("Cancel") }
                        TextButton(onClick = { confirm(d, kind, false) }, enabled = !working, modifier = Modifier.tvFocusIndicator()) { Text("Keep files") }
                    }
                },
            )
        }
    }
}

/** The "all" controls above the queue; each shows only while it has something to act on. */
@Composable
private fun BulkControls(
    working: Boolean,
    pausable: Int, resumable: Int, retryable: Int, clearable: Int, stoppable: Int,
    onPause: () -> Unit, onResume: () -> Unit, onRetry: () -> Unit, onClear: () -> Unit, onStop: () -> Unit,
) {
    @Composable
    fun Control(show: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, danger: Boolean = false, onClick: () -> Unit) {
        if (!show) return
        val color = if (danger) Palette.danger else MaterialTheme.colorScheme.onSurface
        OutlinedButton(
            onClick = onClick, enabled = !working, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(),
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
        Control(pausable > 0, Icons.Rounded.Pause, "Pause all", onClick = onPause)
        Control(resumable > 0, Icons.Rounded.PlayArrow, "Resume all", onClick = onResume)
        Control(retryable > 0, Icons.Rounded.Refresh, "Retry failed", onClick = onRetry)
        Control(clearable > 0, Icons.Rounded.Delete, "Clear failed", onClick = onClear)
        Control(stoppable > 0, Icons.Rounded.Close, "Stop all", danger = true, onClick = onStop)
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
            .clickable(role = Role.Button, onClickLabel = "Open ${d.title}", onClick = onOpen)
            .semantics { stateDescription = d.statusLine() }
            .padding(start = 8.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
        Row {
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
private fun FinishedRow(d: DownloadDto, onPlay: () -> Unit, onDelete: () -> Unit) {
    val label = d.label()
    Row(
        Modifier.fillMaxWidth().padding(start = Gutter + 12.dp, end = Gutter - 8.dp).clip(MaterialTheme.shapes.medium)
            .tvFocusIndicator(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClickLabel = "Play $label", onClick = onPlay)
            .padding(start = 12.dp).heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.PlayArrow, null, tint = Palette.accent, modifier = Modifier.size(20.dp))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                d.statusText() + (d.fileName?.let { " · $it" } ?: ""), style = MaterialTheme.typography.bodySmall,
                color = Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }
        RowAction(Icons.Rounded.Delete, "Delete $label", onDelete)
    }
}
