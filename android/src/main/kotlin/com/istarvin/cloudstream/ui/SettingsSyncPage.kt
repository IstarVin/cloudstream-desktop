package com.istarvin.cloudstream.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.istarvin.cloudstream.data.Api
import com.istarvin.cloudstream.data.ApiException
import desktop.api.SyncBackupDto
import desktop.api.SyncStatusDto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.net.URI
import java.text.DateFormat
import java.util.Date

/** Sharing with other servers through a hub, for [SyncPage]. The web UI's SyncPage.svelte is the same page. */
internal class SyncController(private val api: Api, private val scope: CoroutineScope, private val tell: (String) -> Unit, private val onReplaced: () -> Unit) {
    /** A value of null is a server from before sync. */
    var status by mutableStateOf<Load<SyncStatusDto?>>(Load.Loading)
        private set
    /** The change being made, which can take a while with a lot to exchange. */
    var busy by mutableStateOf<String?>(null)
        private set
    /** Why the hub couldn't be connected to the last time. */
    var connectError by mutableStateOf<String?>(null)

    suspend fun refresh() {
        // Its answer is newer than one asked for now.
        if (busy != null) return
        try {
            status = Load.Ok(api.sync())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is ApiException && e.code == 404) status = Load.Ok(null)
            else if (status !is Load.Ok) status = Load.Failed(e.userMessage())
        }
    }

    fun connect(url: String, key: String, onDone: () -> Unit) {
        connectError = null
        change("connect", failed = { connectError = it }) {
            api.syncConnect(url, key).also {
                if (it.state == "joined") tell("Connected. The hub has this server's data now.")
                onDone()
            }
        }
    }

    /** [say] is null for what shows by itself. */
    fun run(name: String, say: String?, block: suspend Api.() -> SyncStatusDto) = change(name) { api.block().also { if (say != null) tell(say) } }

    private fun change(name: String, failed: (String) -> Unit = tell, block: suspend () -> SyncStatusDto) {
        if (busy != null) return
        busy = name
        scope.launch {
            try {
                status = Load.Ok(block())
                busy = null
                // Anything may be other data now.
                if (name != "now") onReplaced()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e.userMessage())
                busy = null
                // It may have failed halfway.
                refresh()
            } finally {
                busy = null
            }
        }
    }
}

private sealed interface Asked {
    data object Hub : Asked
    data object Merge : Asked
    data object Replace : Asked
    data object Disconnect : Asked
    data class Restore(val backup: SyncBackupDto) : Asked
}

private fun timeOf(time: Long): String = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

@Composable
internal fun SyncPage(vm: SettingsViewModel) {
    val sync = vm.sync
    val here = if (LocalOnDevice.current) "this ${deviceNoun()}" else "this server"
    var asked by remember { mutableStateOf<Asked?>(null) }
    var backupsOpen by rememberSaveable { mutableStateOf(false) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(sync, owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                sync.refresh()
                delay(5_000)
            }
        }
    }
    val s = (sync.status as? Load.Ok)?.value
    val hubEmpty = s?.hub?.values?.none { it > 0 } == true
    SettingsPageFrame(
        SettingsPage.Sync.title,
        intro = "Servers on the same hub share their history, library, plugins with their settings, source profiles and playback settings.",
    ) {
        when (val status = sync.status) {
            Load.Loading -> block("loading") { SettingsPlaceholder() }
            is Load.Failed -> block("problem") { RetryNotice("Couldn't load the sync status", status.message, vm.retrying, vm::retry) }
            is Load.Ok -> when {
                s == null -> block { Notice("This server can't sync yet.", "Update it to connect it to a hub.") }
                s.state == "off" -> block("connect") { ConnectGroup(sync) }
                else -> {
                    val error = s.error
                    if (error != null) block("notice") {
                        Notice(error, "Everything keeps working here${if (s.pending > 0) ", and changes are sent later" else ""}.", danger = true)
                    } else if (s.paused == "emptied") block("notice") {
                        Notice("The hub has no data any more, so sync is paused.", "Nothing was deleted here.")
                    }
                    if (vm.plugins.source?.mode == "dev") block("dev") {
                        Notice("This server uses local plugins (developer mode).", "Its plugins and repos aren't shared. Everything else is.")
                    }
                    block("hub") {
                        SettingsGroup {
                            row {
                                ActionRow(
                                    if (s.state == "joined") "Sync now" else "Check the hub again",
                                    help = listOfNotNull(
                                        runCatching { URI(s.url).host }.getOrNull(),
                                        when {
                                            s.state != "joined" -> s.hub?.let { "Has ${syncCounts(it)}" } ?: "Looking at what the hub has…"
                                            s.lastSync == 0L -> "Not synced since the server started"
                                            else -> "Last synced ${watchedAgo(s.lastSync).replaceFirstChar { it.lowercase() }}"
                                        },
                                        if (s.pending > 0) "${s.pending} ${if (s.pending == 1) "change" else "changes"} to send" else null,
                                    ).joinToString(". "),
                                    icon = Lucide.RefreshCw, busy = sync.busy == "now",
                                ) { sync.run("now", null) { syncDo("now") } }
                            }
                        }
                    }
                    if (s.state == "choose" && s.hub != null) block("join") {
                        SettingsGroup(
                            label = "How should $here join?",
                            note = (if (s.local.isEmpty()) "It has nothing to share yet. " else "It has ${syncCounts(s.local)}. That is saved to a backup first. ") +
                                "After joining, a change on any server reaches all of them.",
                        ) {
                            if (!hubEmpty) {
                                row { ActionRow("Use the hub's data", help = "Replaces what is shared here. Recommended.", busy = sync.busy == "hub") { asked = Asked.Hub } }
                                row { ActionRow("Merge", help = "Keeps both. Where both have the same episode, the newest stays.", busy = sync.busy == "merge") { asked = Asked.Merge } }
                            }
                            row {
                                ActionRow(
                                    if (hubEmpty) "Fill the hub from here" else "Use the data from here",
                                    help = if (hubEmpty) null else "Replaces what is on the hub, and with it on every other server.",
                                    tone = if (hubEmpty) Tone.Plain else Tone.Danger, busy = sync.busy == "replace",
                                ) { asked = Asked.Replace }
                            }
                        }
                    }
                    if (s.state == "joined" || !s.fixed) block("leave") {
                        SettingsGroup(note = if (s.fixed) "The hub is set by CLOUDSTREAM_SYNC_URL on the server, so it can only be left there." else null) {
                            if (s.state == "joined") row {
                                ActionRow(
                                    "Replace the hub's data", help = "Puts the data from here on the hub and on every other server, to start over from here.",
                                    tone = Tone.Danger, busy = sync.busy == "replace",
                                ) { asked = Asked.Replace }
                            }
                            if (!s.fixed) row {
                                ActionRow("Disconnect", help = "Everything stays here and stops being shared.", busy = sync.busy == "disconnect") { asked = Asked.Disconnect }
                            }
                        }
                    }
                }
            }
        }
        (vm.settings as? Load.Ok)?.value?.syncPluginSettings?.takeIf { s != null }?.let { on ->
            block("plugin-settings") {
                SettingsGroup {
                    row {
                        SwitchRow(
                            "Share plugin settings", on,
                            help = "What you enter in a plugin's settings, which can include logins. The hub keeps them unencrypted in your Cloudflare account.",
                        ) { share -> vm.save("sync_plugin_settings", share) { it.copy(syncPluginSettings = share) } }
                    }
                }
            }
        }
        if (!s?.backups.isNullOrEmpty()) block("backups") {
            SettingsGroup(note = "What was shared here before something took its place. The last five are kept.") {
                row {
                    FoldRow("Backups", backupsOpen, help = "${s.backups.size} saved · latest ${timeOf(s.backups.first().at)}") { backupsOpen = !backupsOpen }
                }
                if (backupsOpen) s.backups.forEach { backup ->
                    row {
                        ActionRow(
                            when (backup.reason) {
                                "join" -> "Before using the hub's data"
                                "merge" -> "Before merging with the hub"
                                "replaced" -> "Before another server replaced the hub's data"
                                else -> "Before restoring a backup"
                            },
                            help = "${timeOf(backup.at)} · ${syncCounts(backup.counts)}", icon = Lucide.RotateCcw, busy = sync.busy == backup.id,
                        ) { asked = Asked.Restore(backup) }
                    }
                }
            }
        }
    }
    if (s != null) asked?.let { AskDialog(it, s, here, hubEmpty, sync) { asked = null } }
}

@Composable
private fun ConnectGroup(sync: SyncController) {
    var url by rememberSaveable { mutableStateOf("") }
    // Not kept with the screen's state, which Android writes to its own files.
    var key by remember { mutableStateOf("") }
    SettingsGroup(
        label = "Connect to a hub",
        note = "The hub is a Cloudflare Worker you deploy yourself. Connect the server whose data you want everywhere first: it fills an empty hub, and the others can take that data.",
    ) {
        row {
            TextRow(
                "Hub address", url, help = "Such as https://cloudstream-hub.example.workers.dev", maxLength = 300,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            ) { url = it }
        }
        row {
            TextRow(
                "API key", key, help = "Make one for this server on the hub's Servers page.", shown = if (key.isEmpty()) "Not set" else "Entered",
                maxLength = 200, secret = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            ) { key = it }
        }
        row {
            ActionRow(
                "Connect", help = sync.connectError, helpTone = Tone.Danger, icon = Lucide.RefreshCw,
                enabled = url.isNotBlank() && key.isNotBlank(), busy = sync.busy == "connect",
            ) { sync.connect(url, key) { key = "" } }
        }
    }
}

@Composable
private fun AskDialog(asked: Asked, s: SyncStatusDto, here: String, hubEmpty: Boolean, sync: SyncController, onClose: () -> Unit) {
    val local = syncCounts(s.local)
    val hub = syncCounts(s.hub.orEmpty())
    val backup = if (s.local.isEmpty()) "" else " A backup is saved first."
    when (asked) {
        Asked.Hub -> ConfirmDialog(
            "Use the hub's data?", "What $here has ($local) is replaced with what the hub has ($hub). Downloads and sign-ins stay.$backup",
            confirm = "Use hub's data", onDismiss = onClose,
        ) { onClose(); sync.run("hub", "The hub's data is here now") { syncJoin("hub") } }
        Asked.Merge -> {
            // They are numbered, so two lists of profiles can't be put together.
            val both = (s.hub?.get("profiles") ?: 0) > 0 && (s.local["profiles"] ?: 0) > 0
            fun merge(keep: Boolean) { onClose(); sync.run("merge", "Merged with the hub") { syncJoin("merge", keep) } }
            ConfirmDialog(
                "Merge with the hub?",
                "Every connected server gets what $here has ($local), and it gets what the hub has ($hub).$backup" +
                    if (both) "\n\nBoth have source profiles, and only one list can stay. Which one?" else "",
                confirm = if (both) "Keep the hub's profiles" else "Merge", onDismiss = onClose,
                other = if (both) "Keep the profiles here" else null, onOther = { merge(true) },
            ) { merge(false) }
        }
        Asked.Replace -> {
            val fill = hubEmpty && s.state == "choose"
            ConfirmDialog(
                if (fill) "Fill the hub?" else "Replace the hub's data?",
                "The hub gets what $here has ($local)" +
                    if (fill) "." else ", and what other servers added is gone from it. Every other server takes this data too, and saves a backup of its own first.",
                confirm = if (fill) "Fill" else "Replace", onDismiss = onClose,
            ) { onClose(); sync.run("replace", "The hub has the data from here now") { syncDo("replace-hub") } }
        }
        Asked.Disconnect -> ConfirmDialog(
            "Disconnect from the hub?", "Nothing is deleted, here or on the hub. To take the access away too, remove it on the hub's Servers page.",
            confirm = "Disconnect", onDismiss = onClose,
        ) { onClose(); sync.run("disconnect", "Disconnected. Everything stays here") { syncDo("disconnect") } }
        is Asked.Restore -> ConfirmDialog(
            "Restore this backup?",
            "What is shared here is replaced with the backup from ${timeOf(asked.backup.at)}: ${syncCounts(asked.backup.counts)}. " +
                (if (s.state == "off") "" else "Sync stops here, or the hub's data would replace it again. ") + "What is here now is saved to a backup first.",
            confirm = "Restore", onDismiss = onClose,
        ) { onClose(); sync.run(asked.backup.id, "Backup restored") { syncRestore(asked.backup.id) } }
    }
}
