package com.istarvin.cloudstream.ui

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.ApiException
import desktop.api.PendingDevice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * While the app is on screen and signed in to a server that signs devices in itself (local mode), offers another
 * device's pending sign-in without typing its code: pick the code that device shows. The server declines a wrong pick.
 * Polling stops for good when the server answers 404 (the Worker backend has no such endpoint).
 */
@Composable
fun DeviceRequestPrompt() {
    val context = LocalContext.current
    val api = context.app.api
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var pending by remember { mutableStateOf<List<PendingDevice>>(emptyList()) }
    val dismissed = remember { mutableStateListOf<String>() }
    var shown by remember { mutableStateOf<PendingDevice?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    // A 410 means the server has dropped the request (wrong pick, declined, expired): nothing left to retry.
    var gone by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        var unsupported = false
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (!unsupported) {
                try { pending = api.pendingDevices() }
                catch (e: CancellationException) { throw e }
                catch (e: ApiException) { if (e.code == 404) { unsupported = true; pending = emptyList() } }
                catch (e: Exception) { /* offline or restarting: try again on the next tick */ }
                if (!unsupported) delay(5000)
            }
        }
    }
    // Hold the request on screen even after the server drops it from the list (a wrong pick declines it).
    val next by remember { derivedStateOf { pending.filter { it.id !in dismissed }.minByOrNull { it.requestedAt } } }
    LaunchedEffect(next, shown) { if (shown == null) shown = next }
    val request = shown ?: return

    fun close() { dismissed.add(request.id); shown = null; failure = null; gone = false }
    fun run(block: suspend () -> Unit) {
        busy = true; failure = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { failure = e.userMessage(); gone = e is ApiException && e.code == 410 }
            finally { busy = false }
        }
    }
    val tv = LocalTv.current
    // Focus never starts on a code: the dialog appears unprompted, so a stray OK must not approve anything.
    val notNow = remember(request.id) { FocusRequester() }
    val ok = remember(request.id) { FocusRequester() }
    InitialTvFocus(notNow)
    LaunchedEffect(busy, gone) {
        if (tv && !busy) { withFrameNanos { }; runCatching { (if (gone) ok else notNow).requestFocus() } }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("${request.deviceName} wants to sign in") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("From ${describe(request.address)} at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(request.requestedAt))}", color = Palette.muted)
                val message = failure
                if (message != null) Text(message, color = Palette.danger, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive })
                if (!gone) {
                    Text("Pick the code shown on that device. Approve only if it's in front of you.", fontWeight = FontWeight.SemiBold)
                    request.choices.forEach { choice ->
                        OutlinedButton(
                            onClick = {
                                run {
                                    val name = api.confirmDevice(request.id, choice).ifBlank { request.deviceName }
                                    Toast.makeText(context, "$name is signed in.", Toast.LENGTH_LONG).show()
                                    close()
                                }
                            },
                            enabled = !busy, shape = MaterialTheme.shapes.control,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).tvFocusIndicator(),
                        ) { Text(choice.chunked(3).joinToString(" "), style = MaterialTheme.typography.titleMedium) }
                    }
                }
            }
        },
        confirmButton = {
            if (gone) TextButton(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp).focusRequester(ok).tvFocusIndicator()) { Text("OK") }
            else TextButton(onClick = { run { api.declineDevice(request.id); close() } }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) { Text("Decline") }
        },
        dismissButton = {
            if (!gone) TextButton(onClick = ::close, modifier = Modifier.heightIn(min = 48.dp).focusRequester(notNow).tvFocusIndicator()) { Text("Not now") }
        },
    )
}
