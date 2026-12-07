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
import com.istarvin.cloudstream.data.find
import com.istarvin.cloudstream.data.fraction
import com.istarvin.cloudstream.data.label
import com.istarvin.cloudstream.data.statusText
import desktop.api.DownloadDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** How a download control reports back and opens the Downloads screen; null where downloading isn't offered. */
class DownloadUi(val say: (String) -> Unit, val openDownloads: () -> Unit)

/** What tapping the button does now, and the words a screen reader hears for it. */
private fun DownloadDto?.describe(available: Boolean, reason: String): String = when {
    (this == null || status == "stopped") && !available -> reason
    this == null || status == "stopped" -> "Download"
    status == "downloading" -> "${statusText()} (tap to pause)"
    status == "paused" -> "${statusText()} (tap to resume)"
    status == "failed" -> "${statusText()} (tap to retry)"
    status == "done" -> "${statusText()} (opens Downloads)"
    else -> statusText()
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
    val list by downloads.list.collectAsState()
    val tools by downloads.tools.collectAsState()
    val d = list.find(provider, data)
    val available = tools?.available == true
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
                        ui.say(if (started.status == "done") "Already downloaded" else "Downloading ${started.label()} on the server")
                    }
                    d!!.status == "downloading" -> downloads.action(d, "pause")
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
            d!!.status == "done" -> Icon(Icons.Rounded.CheckCircle, null, tint = Palette.accent)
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
