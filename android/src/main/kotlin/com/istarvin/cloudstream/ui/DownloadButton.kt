package com.istarvin.cloudstream.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.statusName
import desktop.api.DownloadDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * How a download control reports back and opens the Downloads screen; null where downloading isn't offered. [sayWithView]
 * is [say] with a "View" action that opens the Downloads screen, where a screen can offer one.
 */
class DownloadUi(val say: (String) -> Unit, val openDownloads: () -> Unit, val sayWithView: (String) -> Unit = say)

/** What tapping the button does now, and the words a screen reader hears for it. */
private fun DownloadDto?.describe(available: Boolean, reason: String): String = when {
    (this == null || status == "stopped") && !available -> reason
    this == null || status == "stopped" -> "Download"
    status == "downloading" -> "${statusName()} (tap to pause)"
    status == "paused" -> "${statusName()} (tap to resume)"
    status == "failed" -> "${statusName()} (tap to retry)"
    status == "done" -> "${statusName()} (opens Downloads)"
    else -> statusName()
}

/**
 * Downloads one episode or movie on the server and shows how that is going: a progress ring while it downloads, a check
 * once it's done. Tapping pauses, resumes or retries; a finished one opens the Downloads screen.
 */
@Composable
fun DownloadButton(provider: String, url: String, data: String, label: String, ui: DownloadUi, modifier: Modifier = Modifier, tonal: Boolean = false) {
    val context = LocalContext.current
    val downloads = context.app.downloads
    val scope = rememberCoroutineScope()
    val tools by downloads.tools.collectAsState()
    // Only this episode's own row is watched, so the button recomposes when that row changes and not on every snapshot.
    val watched by remember(provider, data) { downloads.watch(provider, data) }.collectAsState(downloads.current(provider, data))
    val available = tools?.available == true
    val d = watched
    val idle = d == null || d.status == "stopped"
    val text = d.describe(available, downloads.unavailableReason())
    // A request in flight, so a double tap doesn't send it twice.
    var busy by remember { mutableStateOf(false) }

    fun click() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                when {
                    idle -> {
                        val started = downloads.start(provider, url, data)
                        if (started.status == "done") ui.say("Already downloaded") else ui.sayWithView("Downloading ${started.label()} on the server")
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

    val icon: @Composable () -> Unit = {
        when {
            idle -> Icon(Icons.Rounded.Download, null)
            d.status == "done" -> Icon(Icons.Rounded.CheckCircle, null, tint = Palette.accent)
            d.status == "failed" -> Icon(Icons.Rounded.ErrorOutline, null, tint = Palette.danger)
            d.status == "paused" -> Icon(Icons.Rounded.Pause, null)
            d.status == "downloading" && d.fraction() != null ->
                CircularProgressIndicator(progress = { d.fraction() ?: 0f }, modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
            else -> CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = Palette.accent, trackColor = Palette.surface3)
        }
    }
    val semantics = Modifier.semantics { contentDescription = "Download $label"; stateDescription = text }
    if (tonal) FilledTonalIconButton(
        onClick = ::click, enabled = !idle || available,
        modifier = modifier.size(52.dp).then(semantics).tvFocusIndicator(MaterialTheme.shapes.small),
        shape = MaterialTheme.shapes.small,
    ) { Box(contentAlignment = Alignment.Center) { icon() } }
    else IconButton(
        onClick = ::click, enabled = !idle || available,
        modifier = modifier.then(semantics).tvFocusIndicator(),
        colors = IconButtonDefaults.iconButtonColors(contentColor = Palette.muted),
    ) { Box(contentAlignment = Alignment.Center) { icon() } }
}
