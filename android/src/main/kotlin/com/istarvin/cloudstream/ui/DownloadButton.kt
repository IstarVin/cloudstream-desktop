package com.istarvin.cloudstream.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.running
import com.istarvin.cloudstream.data.statusName
import com.istarvin.cloudstream.data.statusText
import desktop.api.DownloadDto
import kotlinx.coroutines.CancellationException

/**
 * How a download control reports back and opens the Downloads screen; null where downloading isn't offered. [sayWithView]
 * is [say] with a "View" action that opens the Downloads screen, where a screen can offer one.
 */
class DownloadUi(val say: (String) -> Unit, val openDownloads: () -> Unit, val sayWithView: (String) -> Unit = say)

/** Nothing to show or act on: never downloaded, stopped, or finished with its file gone since. */
internal fun DownloadDto?.downloadable(): Boolean = this == null || status == "stopped" || (status == "done" && missing)

/** What tapping the button does now, and the words a screen reader hears for it. */
private fun DownloadDto?.describe(available: Boolean, reason: String): String = when {
    downloadable() && !available -> reason
    this?.status == "done" && missing -> "${statusText()} (tap to download again)"
    this == null || status == "stopped" -> "Download"
    status == "downloading" -> "${statusName()} (tap to pause)"
    status == "paused" -> "${statusName()} (tap to resume)"
    status == "failed" -> "${statusName()} (tap to retry)"
    status == "done" -> "${statusName()} (tap to delete)"
    else -> statusName()
}

/** One episode's or movie's download as its controls show it, and what pressing one does now. */
class DownloadControl(
    private val download: DownloadDto?, val available: Boolean, val description: String, val click: () -> Unit,
    /** Opens the sources, to pick the one that is downloaded; null while there is nothing to pick. */
    val choose: (() -> Unit)?,
) {
    private val idle get() = download.downloadable()
    val status: String? get() = download?.status?.takeUnless { idle }
    /** Finished, with its file still there: pressing it offers to delete it. */
    val downloaded get() = status == "done"
    val fraction: Float? get() = download?.fraction()

    /** False when there is nothing to do: downloads can't be started on this server. */
    val enabled get() = !idle || available

    /** The press in words, for menus and accessibility actions. */
    val action get() = when (status) {
        null -> if (download?.missing == true) "Download again" else "Download"
        "downloading" -> "Pause download"
        "paused" -> "Resume download"
        "failed" -> "Retry download"
        "done" -> "Delete download"
        else -> "Open Downloads"
    }
}

/** Also shows the sources of what is called [label] once [DownloadControl.choose] has asked for them. */
@Composable
fun rememberDownloadControl(provider: String, url: String, data: String, label: String, ui: DownloadUi): DownloadControl {
    val context = LocalContext.current
    val downloads = context.app.downloads
    val tools by downloads.tools.collectAsState()
    // Only this episode's own row is watched, so the button recomposes when that row changes and not on every snapshot.
    val watched by remember(provider, data) { downloads.watch(provider, data) }.collectAsState(downloads.current(provider, data))
    val available = tools?.available == true
    val onDevice = LocalOnDevice.current
    val d = watched
    val idle = d.downloadable()
    // A request in flight, so a double tap doesn't send it twice.
    var busy by remember { mutableStateOf(false) }

    var deleting by remember(provider, data) { mutableStateOf(false) }

    fun click() {
        if (d?.status == "done" && !idle) {
            deleting = true
            return
        }
        if (busy) return
        if (idle && !available) return ui.say(downloads.unavailableReason())
        busy = true
        downloads.launch {
            try {
                when {
                    d == null || idle -> {
                        val started = downloads.start(provider, url, data)
                        if (started.status == "done") ui.say("Already downloaded") else ui.sayWithView("Downloading ${started.label()}" + if (onDevice) "" else " on the server")
                    }
                    d.status == "downloading" -> downloads.action(d, "pause")
                    d.status == "paused" -> downloads.action(d, "resume")
                    d.status == "failed" -> downloads.action(d, "retry")
                    else -> ui.openDownloads()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.say(e.userMessage())
            } finally {
                busy = false
            }
        }
    }

    // Dropped if the download stops being a finished one while it is asked about.
    val done = d?.takeIf { it.status == "done" && !it.missing }
    if (deleting && done == null) LaunchedEffect(Unit) { deleting = false }
    if (deleting && done != null) ConfirmDialog(
        "Delete $label?", "The video and its subtitles are deleted from " + if (onDevice) "this device." else "the server.",
        "Delete", onDismiss = { deleting = false },
    ) {
        deleting = false
        downloads.launch {
            try {
                downloads.remove(done, true)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ui.say(e.userMessage())
            }
        }
    }

    var choosing by remember(provider, data) { mutableStateOf(false) }
    if (choosing) DownloadSourcesSheet(provider, url, data, label, ui) { choosing = false }
    return DownloadControl(
        d, available, d.describe(available, downloads.unavailableReason()), ::click,
        choose = if (available && d?.running() != true) ({ choosing = true }) else null,
    )
}

/** The icons on episode rows, cards and their heading: Lucide's fill their box, so Material's 24 looks too big there. */
internal val EpisodeIconSize = 18.dp

/**
 * Downloads one episode or movie on the server and shows how that is going: a progress ring while it downloads, a check
 * over a line once it's done. Tapping pauses, resumes or retries; a finished one offers to delete it. Holding it opens the
 * sources, as in Cloudstream.
 */
@Composable
fun DownloadButton(control: DownloadControl, label: String, modifier: Modifier = Modifier) {
    // A remote loses its place on a control that turns disabled, so the TV keeps it and the press says why.
    val enabled = LocalTv.current || control.enabled
    DownloadPress(control, enabled, modifier.size(48.dp).downloadSemantics(control, label).tvFocusIndicator(), Palette.muted) {
        DownloadIcon(control, EpisodeIconSize)
    }
}

/** An icon button that can be held too, which Material's can't. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun DownloadPress(control: DownloadControl, enabled: Boolean, modifier: Modifier, color: Color, icon: @Composable () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box(
        modifier.clip(CircleShape).combinedClickable(
            enabled = enabled, role = Role.Button, onClick = { if (control.downloaded) menu = true else control.click() },
            onLongClickLabel = CHOOSE_SOURCE.takeIf { control.choose != null }, onLongClick = control.choose,
        ),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) color else color.copy(alpha = 0.38f), icon)
        DownloadMenu(control, menu && control.downloaded, sources = false) { menu = false }
    }
}

/** Cloudstream's "download mirror" in the app's words. */
internal const val CHOOSE_SOURCE = "Choose download source"

/**
 * What a press offers on a finished download, and on a movie's while its source can be picked; an episode has the sources
 * among its options instead.
 */
@Composable
internal fun DownloadMenu(control: DownloadControl, expanded: Boolean, sources: Boolean = true, onDismiss: () -> Unit) = AppMenu(expanded, onDismiss) {
    val delete = control.downloaded
    AppMenuItem(
        control.action, onClick = { onDismiss(); control.click() },
        icon = if (delete) Lucide.Trash2 else Lucide.Download, color = if (delete) Palette.danger else Color.Unspecified,
    )
    control.choose?.takeIf { sources }?.let { choose -> AppMenuItem("Choose source", onClick = { onDismiss(); choose() }, icon = Lucide.Layers) }
}

/** What a screen reader calls a download control for [label], and what it says of it. */
internal fun Modifier.downloadSemantics(control: DownloadControl, label: String): Modifier =
    semantics { contentDescription = "Download $label"; stateDescription = control.description }

/** How a download is going: the arrow to start it, a ring while it runs, then what became of it. */
@Composable
internal fun DownloadIcon(control: DownloadControl, size: Dp = 24.dp) {
    val status = control.status
    val fraction = control.fraction
    val icon = Modifier.size(size)
    val ring = Modifier.size(size - 2.dp)
    when {
        status == null -> Icon(Lucide.Download, null, icon)
        status == "done" -> Icon(Lucide.CheckLine, null, icon, tint = Palette.accent)
        status == "failed" -> Icon(Lucide.CircleAlert, null, icon, tint = Palette.danger)
        status == "paused" -> Icon(Lucide.Pause, null, icon)
        status == "downloading" && fraction != null ->
            CircularProgressIndicator(progress = { fraction }, modifier = ring, strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
        else -> CircularProgressIndicator(modifier = ring, strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
    }
}
