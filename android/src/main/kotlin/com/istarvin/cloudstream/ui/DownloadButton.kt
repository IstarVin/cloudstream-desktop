package com.istarvin.cloudstream.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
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
    status == "done" -> "${statusName()} (opens Downloads)"
    else -> statusName()
}

/** One episode's or movie's download as its controls show it, and what pressing one does now. */
class DownloadControl(private val download: DownloadDto?, val available: Boolean, val description: String, val click: () -> Unit) {
    private val idle get() = download.downloadable()
    val status: String? get() = download?.status?.takeUnless { idle }
    val fraction: Float? get() = download?.fraction()

    /** False when there is nothing to do: downloads can't be started on this server. */
    val enabled get() = !idle || available

    /** The press in words, for menus and accessibility actions. */
    val action get() = when (status) {
        null -> if (download?.missing == true) "Download again" else "Download"
        "downloading" -> "Pause download"
        "paused" -> "Resume download"
        "failed" -> "Retry download"
        else -> "Open Downloads"
    }
}

@Composable
fun rememberDownloadControl(provider: String, url: String, data: String, ui: DownloadUi): DownloadControl {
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

    fun click() {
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

    return DownloadControl(d, available, d.describe(available, downloads.unavailableReason()), ::click)
}

/** The icons on episode rows, cards and their heading: Lucide's fill their box, so Material's 24 looks too big there. */
internal val EpisodeIconSize = 18.dp

/**
 * Downloads one episode or movie on the server and shows how that is going: a progress ring while it downloads, a check
 * once it's done. Tapping pauses, resumes or retries; a finished one opens the Downloads screen.
 */
@Composable
fun DownloadButton(provider: String, url: String, data: String, label: String, ui: DownloadUi, modifier: Modifier = Modifier) =
    DownloadButton(rememberDownloadControl(provider, url, data, ui), label, modifier)

@Composable
fun DownloadButton(control: DownloadControl, label: String, modifier: Modifier = Modifier) {
    // A remote loses its place on a control that turns disabled, so the TV keeps it and the press says why.
    val enabled = LocalTv.current || control.enabled
    IconButton(
        onClick = control.click, enabled = enabled,
        modifier = modifier.downloadSemantics(control, label).tvFocusIndicator(),
        colors = IconButtonDefaults.iconButtonColors(contentColor = Palette.muted),
    ) { Box(contentAlignment = Alignment.Center) { DownloadIcon(control, EpisodeIconSize) } }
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
        status == "done" -> Icon(Lucide.CircleCheck, null, icon, tint = Palette.accent)
        status == "failed" -> Icon(Lucide.CircleAlert, null, icon, tint = Palette.danger)
        status == "paused" -> Icon(Lucide.Pause, null, icon)
        status == "downloading" && fraction != null ->
            CircularProgressIndicator(progress = { fraction }, modifier = ring, strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
        else -> CircularProgressIndicator(modifier = ring, strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
    }
}
