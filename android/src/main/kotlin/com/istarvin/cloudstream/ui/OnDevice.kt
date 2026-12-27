package com.istarvin.cloudstream.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.SavedServer

/**
 * Whether the app runs on its own server ("This device", see [com.istarvin.cloudstream.data.ThisDevice]) and not a desktop's. That one
 * has no casting, browser checks, mpv, sign-in or other devices, so nothing on the screen may offer them.
 */
val LocalOnDevice = staticCompositionLocalOf { false }

/** Moves the app to its own server; null where that can't be offered: it's in use already, or this isn't the app's main window. */
val LocalUseThisDevice = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Asks once, with the first download, to show how downloads go while the app isn't open. They go on without it, but unseen. */
@Composable
internal fun AskToNotify(downloading: Boolean) {
    val keeper = LocalContext.current.app.downloadKeeper
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(downloading) {
        if (downloading && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && keeper.shouldAskToNotify()) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** The desktop the app left because it couldn't be reached, once it can be again. */
@Composable
internal fun rememberReturnedServer(): SavedServer? {
    val servers = LocalContext.current.app.servers
    val away by servers.awayFrom.collectAsState()
    var returned by remember(away) { mutableStateOf<SavedServer?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(away, lifecycle) {
        if (away != null) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { returned = servers.awaitReturn() }
    }
    return returned
}

/** Offers the way back to [server]. The app never goes back by itself: the history there is a different one. */
@Composable
internal fun SwitchBack(server: SavedServer, onSwitch: () -> Unit, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            "${server.label} can be reached again.", style = MaterialTheme.typography.bodyMedium, color = Palette.muted,
            modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
        )
        TextButton(shape = MaterialTheme.shapes.control, onClick = onSwitch, modifier = Modifier.padding(start = 4.dp).tvFocusIndicator()) { Text("Switch back") }
        IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.X, "Stay on this ${deviceNoun()}", tint = Palette.muted) }
    }
}
