package com.istarvin.cloudstream.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.SavedServer
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.data.ServerState

/** The screens' view models, kept per server: they survive rotation, and end when the app leaves that server. */
class ServerViewModels : ViewModel() {
    private val owners = mutableMapOf<String, ViewModelStoreOwner>()

    fun owner(server: String): ViewModelStoreOwner = owners.getOrPut(server) {
        object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
    }

    fun clear(server: String) { owners.remove(server)?.viewModelStore?.clear() }

    override fun onCleared() { owners.values.forEach { it.viewModelStore.clear() } }
}

/** Starts [content] afresh for each server, so no screen, back stack or loaded list carries over from another. */
@Composable
internal fun ServerScope(server: String, content: @Composable () -> Unit) {
    val holder: ServerViewModels = viewModel()
    val activity = LocalActivity.current
    key(server) {
        val owner = remember(holder) { holder.owner(server) }
        DisposableEffect(holder) {
            onDispose { if (activity?.isChangingConfigurations != true) holder.clear(server) }
        }
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner, content = content)
    }
}

/** Home's shortcut to the server picker; there is nothing to switch to until a second server is saved. */
@Composable
internal fun ServerButton(onClick: () -> Unit) {
    val app = LocalContext.current.app
    val servers by app.servers.list.collectAsState()
    if (servers.size < 2) return
    val label = servers.firstOrNull { it.baseUrl == app.api.server?.baseUrl }?.label ?: "none"
    val description = "Server: $label. Switch server"
    if (LocalTv.current) TextButton(
        onClick = onClick,
        shape = MaterialTheme.shapes.small,
        colors = ButtonDefaults.textButtonColors(contentColor = Palette.text),
        modifier = Modifier.widthIn(max = 200.dp).tvFocusIndicator().semantics { contentDescription = description },
    ) {
        Icon(Icons.Rounded.Dns, null, Modifier.size(20.dp))
        Text(label, Modifier.padding(start = 8.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else IconButton(onClick = onClick) { Icon(Icons.Rounded.Dns, description) }
}

@Composable
internal fun ServerSheet(onPick: (SavedServer) -> Unit, onAdd: () -> Unit, onDismiss: () -> Unit) {
    AdaptiveSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
            Text("Switch server", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(12.dp).semantics { heading() })
            ServerList(onPick = onPick, onAdd = onAdd)
            Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
    }
}

/** The saved servers with the one in use marked, each checked when shown. [onForget] adds a remove button to the others. */
@Composable
internal fun ServerList(onPick: (SavedServer) -> Unit, onAdd: () -> Unit, onForget: ((SavedServer) -> Unit)? = null) {
    val app = LocalContext.current.app
    val servers by app.servers.list.collectAsState()
    var forgetting by remember { mutableStateOf<SavedServer?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            servers.forEach { server ->
                key(server.baseUrl) {
                    val active = server.baseUrl == app.api.server?.baseUrl
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        ServerRow(server, active, Modifier.weight(1f)) { onPick(server) }
                        if (onForget != null && !active) IconButton(onClick = { forgetting = server }, modifier = Modifier.tvFocusIndicator()) {
                            Icon(Icons.Rounded.Delete, "Remove ${server.label}", tint = Palette.muted)
                        }
                    }
                }
            }
        }
        TextButton(onClick = onAdd, shape = MaterialTheme.shapes.small, modifier = Modifier.heightIn(min = 48.dp).tvFocusIndicator()) {
            Icon(Icons.Rounded.Add, null, Modifier.size(20.dp))
            Text("Add server", Modifier.padding(start = 8.dp))
        }
    }
    forgetting?.let { server ->
        AlertDialog(
            onDismissRequest = { forgetting = null },
            title = { Text("Remove ${server.label}?") },
            text = { Text("This device signs out of ${server.address}. Your history and library stay on that server.") },
            confirmButton = { TextButton(onClick = { forgetting = null; onForget?.invoke(server) }, modifier = Modifier.tvFocusIndicator()) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { forgetting = null }, modifier = Modifier.tvFocusIndicator()) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ServerRow(server: SavedServer, active: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val app = LocalContext.current.app
    var state by remember(server.token) { mutableStateOf<ServerState?>(null) }
    LaunchedEffect(server.token) { state = app.servers.check(server) }
    val status = when (state) {
        null -> "Checking…"
        ServerState.Online -> "Online"
        ServerState.SignedOut -> "Needs sign-in"
        ServerState.Unreachable -> "Not reachable"
    }
    Row(
        modifier.heightIn(min = 60.dp).clip(MaterialTheme.shapes.small)
            .background(if (active) Palette.accentSoft else Color.Transparent)
            .tvFocusIndicator()
            .selectable(active, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Rounded.Dns, null, tint = if (active) Palette.accent else Palette.muted)
        Column(Modifier.weight(1f)) {
            Text(server.label, color = if (active) Palette.accent else Palette.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                if (server.label == server.address) status else "${server.address} · $status",
                style = MaterialTheme.typography.bodySmall,
                color = if (state == ServerState.SignedOut || state == ServerState.Unreachable) Palette.danger else Palette.muted,
            )
        }
        if (active) Icon(Icons.Rounded.Check, null, tint = Palette.accent)
    }
}

/** Signing in to another server, over the app: cancelling returns to the same screen on the server in use. */
@Composable
internal fun AddServerDialog(onAdded: (ServerConfig) -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            PairScreen(message = null, onCancel = onDismiss, onPaired = onAdded)
        }
    }
}
