package com.istarvin.cloudstream.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.update.AndroidRelease
import com.istarvin.cloudstream.update.ReleaseNotes
import com.istarvin.cloudstream.update.UpdateState
import java.util.Locale

/** Kept outside the page's lazy items, so permission callbacks and prompts survive scrolling. */
@Composable
internal fun AppUpdatePrompts() {
    val context = LocalContext.current
    val updater = context.app.updater
    val state by updater.state.collectAsState()
    var showPrompt by rememberSaveable { mutableStateOf(false) }
    // What the prompt was last shown for, so turning the screen doesn't ask again.
    var asked by rememberSaveable { mutableStateOf<String?>(null) }
    var installError by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state) {
        val question = when (val s = state) {
            is UpdateState.Available -> if (s.prompt) "download ${s.release.version}" else null
            is UpdateState.Ready -> "install ${s.release.version}"
            else -> null
        }
        if (question != null && question != asked) { asked = question; showPrompt = true }
    }

    fun install() {
        val ready = updater.state.value as? UpdateState.Ready ?: return
        try {
            check(ready.file.isFile) { "The downloaded update is missing. Check for updates to download it again." }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.updates", ready.file)
            context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
            showPrompt = false
        } catch (e: Exception) {
            installError = e.message ?: "Couldn't open Android's installer. Try again."
        }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else installError = "Installation wasn't allowed. Tap Install update to allow Cloudstream to install this download."
    }
    fun requestInstall() {
        if (context.packageManager.canRequestPackageInstalls()) install()
        else try {
            permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri()))
        } catch (e: Exception) {
            installError = "Couldn't open installation settings. Allow Cloudstream under Install unknown apps in Android settings, then try again."
        }
    }

    // The inline Install button can reopen this prompt after the installer is dismissed.
    val requested by updater.installPrompt.collectAsState()
    var answered by rememberSaveable { mutableIntStateOf(updater.installPrompt.value) }
    LaunchedEffect(requested) { if (requested > answered) { answered = requested; showPrompt = true } }
    val available = state as? UpdateState.Available
    val ready = state as? UpdateState.Ready
    val newer by updater.newer.collectAsState()
    if (showPrompt && (available != null || ready != null)) {
        val release = available?.release ?: ready!!.release
        AppUpdateDialog(
            release, newer, ready = ready != null, onDismiss = { showPrompt = false },
            onConfirm = { if (ready != null) requestInstall() else { showPrompt = false; updater.download(release) } },
        )
    }
    installError?.let { message ->
        AlertDialog(onDismissRequest = { installError = null }, title = { Text("Couldn't install update") },
            text = { Text(message) }, confirmButton = {
                TextButton(onClick = { installError = null }, modifier = Modifier.tvFocusIndicator()) { Text("OK") }
            })
    }
}

/** Offers to download [release], or to install it once it is [ready], and shows what it and the versions before it changed. */
@Composable
internal fun AppUpdateDialog(release: AndroidRelease, newer: List<ReleaseNotes>, ready: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val context = LocalContext.current
    val confirm = remember { FocusRequester() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (ready) "Update ready to install" else "Update available") },
        text = {
            // The notes can take a remote's focus to be scrolled, but it starts on the button.
            InitialTvFocus(confirm)
            Column(Modifier.sizeIn(maxHeight = 320.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Cloudstream ${release.version}")
                Text(if (ready) "The download is complete and verified. Android will ask you to confirm installation."
                    else "Download ${formatUpdateSize(release.apk()!!.size)} in the app, then install the update.")
                if (ready && !context.packageManager.canRequestPackageInstalls()) {
                    Text("First, allow Cloudstream to install apps on the next screen. Return here to continue.")
                }
                newer.forEach { notes ->
                    Column {
                        // Only an update over several versions has to say what came with which.
                        if (newer.size > 1) Text(
                            "Version ${notes.version}", style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(start = notesInset(), bottom = 8.dp).semantics { heading() },
                        )
                        ReleaseNotesText(notes.text)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.focusRequester(confirm).tvFocusIndicator()) { Text(if (ready) "Install update" else "Download update") }
        },
        dismissButton = { TextButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) { Text("Later") } },
    )
}

@Composable
internal fun UpdatesPage() {
    val updater = LocalContext.current.app.updater
    val state by updater.state.collectAsState()
    val notes by updater.notes.collectAsState()
    val newer by updater.newer.collectAsState()
    // The versions opened or closed by hand; otherwise only the newest one is open.
    var opened by rememberSaveable { mutableStateOf(mapOf<String, Boolean>()) }
    SettingsPageFrame(SettingsPage.Updates.title) {
        block {
            AppUpdateContent(
                installedVersion = updater.installedVersion,
                state = state,
                onCheck = updater::check,
                onDownload = {
                    val release = when (val current = state) {
                        is UpdateState.Available -> current.release
                        is UpdateState.Failed -> current.release
                        else -> null
                    }
                    release?.let(updater::download)
                },
                onInstall = updater::showInstallPrompt,
                onCancel = updater::cancelDownload,
            )
        }
        if (notes.isNotEmpty()) longGroup(notes, { "notes:${it.version}" }, label = "What's new") { version ->
            val open = opened[version.version] ?: (version == notes.first())
            val new = newer.any { it.version == version.version }
            ReleaseNotesRow(
                version, if (new) "Not installed yet" else if (version.version == updater.installedVersion) "Installed" else null,
                if (new) Tone.Accent else Tone.Plain, open,
            ) { opened = opened + (version.version to !open) }
        }
    }
    AppUpdatePrompts()
}

@Composable
internal fun AppUpdateContent(
    installedVersion: String,
    state: UpdateState,
    onCheck: () -> Unit,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onCancel: () -> Unit,
) {
    val title = when (state) {
        UpdateState.Idle -> null
        UpdateState.Checking -> "Checking for updates…"
        UpdateState.Current -> "You're up to date."
        is UpdateState.Available -> "Version ${state.release.version} is available"
        is UpdateState.Downloading -> "Downloading version ${state.release.version}…"
        is UpdateState.Ready -> "Version ${state.release.version} is ready to install"
        is UpdateState.Failed -> if (state.release != null) "Couldn't download the update" else "Couldn't check for updates"
    }
    SettingsGroup(note = "Updates come from this app's stable releases on GitHub, and download and install here.") {
        row { ValueRow("Installed version", installedVersion) }
        if (title != null) row {
            UpdateStatus(
                title, (state as? UpdateState.Failed)?.message, busy = state is UpdateState.Checking,
                icon = when (state) {
                    UpdateState.Current -> Icons.Rounded.CheckCircleOutline
                    is UpdateState.Failed -> Icons.Rounded.ErrorOutline
                    else -> Icons.Rounded.SystemUpdate
                },
                tint = when (state) {
                    UpdateState.Current -> Palette.good
                    is UpdateState.Failed -> Palette.danger
                    else -> Palette.accent
                },
                progress = (state as? UpdateState.Downloading)?.let { it.received to it.total },
            )
        }
        if (state is UpdateState.Ready) row { ActionRow("Install update", icon = Icons.Rounded.SystemUpdate, tone = Tone.Accent, onClick = onInstall) }
        if (state is UpdateState.Available) row { ActionRow("Download update", icon = Icons.Rounded.Download, tone = Tone.Accent, onClick = onDownload) }
        if (state is UpdateState.Failed && state.release != null) row { ActionRow("Retry download", icon = Icons.Rounded.Download, tone = Tone.Accent, onClick = onDownload) }
        if (state is UpdateState.Downloading) row { ActionRow("Cancel download", onClick = onCancel) }
        else row { ActionRow("Check for updates", busy = state is UpdateState.Checking, onClick = onCheck) }
    }
}

/** What the updater is doing or found, with a bar while it downloads ([progress]: bytes received and in total). */
@Composable
private fun UpdateStatus(title: String, detail: String?, busy: Boolean, icon: ImageVector, tint: Color, progress: Pair<Long, Long>?) {
    Row(
        Modifier.fillMaxWidth().clip(LocalRowShape.current).background(Palette.surface).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else Icon(icon, null, Modifier.size(24.dp), tint = tint)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = Palette.muted)
            if (progress != null) {
                val (received, total) = progress
                LinearProgressIndicator(progress = { (received.toFloat() / total.coerceAtLeast(1)).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("${formatUpdateSize(received)} of ${formatUpdateSize(total)}", style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = Palette.muted)
            }
        }
    }
}

private fun formatUpdateSize(bytes: Long): String = String.format(Locale.getDefault(), "%.1f MB", bytes / (1024.0 * 1024.0))
