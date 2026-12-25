package com.istarvin.cloudstream.ui

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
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
        shape = MaterialTheme.shapes.control,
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
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Text("Switch server", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp).semantics { heading() })
            ServerList(onPick = onPick, onAdd = onAdd)
            Spacer(Modifier.navigationBarsPadding().height(16.dp))
        }
    }
}

/** The saved servers with the one in use marked, each checked when shown. [onForget] adds a remove button to the others. */
@Composable
internal fun ServerList(onPick: (SavedServer) -> Unit, onAdd: () -> Unit, label: String? = null, onForget: ((SavedServer) -> Unit)? = null) {
    val app = LocalContext.current.app
    val servers by app.servers.list.collectAsState()
    var forgetting by remember { mutableStateOf<SavedServer?>(null) }
    SettingsGroup(Modifier.selectableGroup(), label = label) {
        servers.forEach { server ->
            row {
                key(server.baseUrl) {
                    val active = server.baseUrl == app.api.server?.baseUrl
                    ServerRow(server, active, onRemove = if (onForget == null || active) null else ({ forgetting = server })) { onPick(server) }
                }
            }
        }
        row { ActionRow("Add a server", icon = Icons.Rounded.Add, onClick = onAdd) }
    }
    forgetting?.let { server ->
        ConfirmDialog(
            "Remove ${server.label}?", "This ${deviceNoun()} signs out of ${server.address}. Your history and library stay on that server.",
            confirm = "Remove", onDismiss = { forgetting = null },
        ) { forgetting = null; onForget?.invoke(server) }
    }
}

@Composable
private fun ServerRow(server: SavedServer, active: Boolean, onRemove: (() -> Unit)?, onClick: () -> Unit) {
    val app = LocalContext.current.app
    var state by remember(server.token) { mutableStateOf<ServerState?>(null) }
    LaunchedEffect(server.token) { state = app.servers.check(server) }
    val status = when (state) {
        null -> "Checking…"
        ServerState.Online -> if (active) "In use" else "Online"
        ServerState.SignedOut -> "Needs sign-in"
        ServerState.Unreachable -> "Can't be reached"
    }
    SplitRow(
        server.label, interaction = Modifier.selectable(active, role = Role.RadioButton, onClick = onClick),
        help = if (server.label == server.address) status else "$status · ${server.address}",
        helpTone = if (state == ServerState.SignedOut || state == ServerState.Unreachable) Tone.Danger else Tone.Plain,
        selected = active,
        lead = {
            val icon = if (active) Icons.Rounded.CheckCircle else Icons.Rounded.Dns
            if (LocalTv.current) Icon(icon, null, tint = if (active) Palette.accent else Palette.muted) else IconBadge(icon)
        },
        control = if (onRemove == null) null else ({
            IconButton(onClick = onRemove, modifier = Modifier.padding(end = 8.dp).tvFocusIndicator()) { Icon(Icons.Rounded.Delete, "Remove ${server.label}", tint = Palette.muted) }
        }),
    )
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
