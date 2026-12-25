package com.istarvin.cloudstream.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.DeviceLinks
import desktop.api.DeviceRequest
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Lets this signed-in device approve another one's sign-in code, e.g. a phone approving the TV. Only for a server that
 * signs devices in itself (local mode); with the Worker, approval happens on the account site instead.
 */
@Composable
internal fun ApproveDeviceSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = context.app.api
    val tv = LocalTv.current
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("") }
    var request by remember { mutableStateOf<DeviceRequest?>(null) }
    var result by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    val canScan = remember { !tv && context.hasCamera() }
    var error by remember { mutableStateOf<String?>(null) }
    val normalized = code.uppercase().filter { it.isLetterOrDigit() }

    fun run(block: suspend () -> Unit) {
        busy = true; error = null
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.userMessage() }
            finally { busy = false }
        }
    }
    fun lookup(userCode: String = normalized) = run { request = api.lookupDevice(userCode) }
    fun decide(approve: Boolean) = run {
        api.approveDevice(normalized, approve)
        result = if (approve) "${request?.deviceName ?: "The device"} is now signed in." else "Declined. That device has to request a new code to try again."
    }

    if (scanning) QrScanner(
        title = "Scan the QR code on the other device",
        onDismiss = { scanning = false },
        onResult = { text ->
            scanning = false
            val scanned = DeviceLinks.activateCode(text)
            // A scan only pre-fills the code; the Approve/Decline step still shows who is asking.
            if (scanned == null) error = "That isn't a Cloudstream sign-in QR code." else { code = scanned; lookup(scanned) }
        },
    )

    AdaptiveSheet(onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = if (tv) 24.dp else 0.dp, bottom = 24.dp).navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            val current = request
            Text(
                if (current != null && result == null) "Sign in ${current.deviceName}?" else "Sign in another device",
                style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() },
            )
            when {
                result != null -> {
                    Text(result.orEmpty(), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    Button(onClick = onDismiss, shape = MaterialTheme.shapes.control, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(onAccent = true)) { Text("Done") }
                }
                current != null -> {
                    Text("Code ${normalized.chunked(3).joinToString(" ")} · from ${describe(current.address)} · at ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(current.requestedAt))}", color = Palette.muted)
                    Text("Approve only if this is the device in front of you. It can then use this server for 30 days.")
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { decide(true) }, enabled = !busy, shape = MaterialTheme.shapes.control, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(onAccent = true)) { Text("Approve") }
                        OutlinedButton(onClick = { decide(false) }, enabled = !busy, shape = MaterialTheme.shapes.control, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) { Text("Decline") }
                    }
                }
                else -> {
                    Text("Enter the code the TV, phone or browser shows on its sign-in screen.", color = Palette.muted)
                    RemoteTextField(code, { if (it.length <= 8) code = it }, label = { Text("Device code") }, enabled = !busy, singleLine = true,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                        keyboardActions = KeyboardActions(onGo = { if (!busy && normalized.length == 6) lookup() }), modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Button(onClick = { lookup() }, enabled = !busy && normalized.length == 6, shape = MaterialTheme.shapes.control, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator(onAccent = true)) { Text(if (busy) "Checking…" else "Continue") }
                        if (canScan) OutlinedButton(onClick = { error = null; scanning = true }, enabled = !busy, shape = MaterialTheme.shapes.control, modifier = Modifier.heightIn(min = 48.dp)) { Text("Scan QR code") }
                    }
                }
            }
            error?.let { Text(it, color = Palette.danger, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive }) }
        }
    }
}

internal fun describe(address: String): String =
    if (address == "localhost" || address == "::1" || address == "0:0:0:0:0:0:0:1" || address.startsWith("127.") || address.startsWith("::ffff:127.")) "the server's computer" else address
