package com.istarvin.cloudstream.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.lifecycleScope
import com.istarvin.cloudstream.app
import desktop.device.download.PickedFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun AutoplayPage(vm: SettingsViewModel) {
    SettingsPageFrame(SettingsPage.Autoplay.title) {
        whenLoaded(vm) { s ->
            block {
                SettingsGroup(label = "Auto-play") {
                    row {
                        SwitchRow(
                            "Play the best link automatically", s.autoplayBest,
                            help = "Starts as soon as a link reaches the auto-play score of your source profile, now ${s.activeProfile.autoPlayPriority}. The rest keep loading in the background.",
                        ) { on -> vm.save("autoplay_best", on) { it.copy(autoplayBest = on) } }
                    }
                    row { SwitchRow("Play the next episode automatically", s.autoplayNext) { on -> vm.save("autoplay_next", on) { it.copy(autoplayNext = on) } } }
                }
            }
            block {
                SettingsGroup(
                    label = "Skipping",
                    note = "Times come from AniSkip, for titles whose provider gives a MyAnimeList or AniList id.",
                ) {
                    row {
                        ChoiceRow("Anime openings and endings", SkipMode.entries, SkipMode.of(s.skipSegments), { it.label }) { mode ->
                            vm.save("skip_segments", JsonPrimitive(mode.id)) { it.copy(skipSegments = mode.id) }
                        }
                    }
                }
            }
        }
    }
}

/** The choices, plus the stored value when it isn't one of them, so the row never shows a value that isn't set. */
private fun withCurrent(choices: List<Int>, current: Int) = if (current in choices) choices else (choices + current).sorted()

@Composable
internal fun DownloadsPage(vm: SettingsViewModel) {
    val tools = vm.status?.downloads
    val missing = tools?.missing().orEmpty()
    SettingsPageFrame(SettingsPage.Downloads.title) {
        whenLoaded(vm) { s ->
            if (tools != null && !tools.enabled) block {
                Notice("Downloads are turned off on this server.", "Set downloads.enabled in its config.toml to turn them on.")
            } else if (missing.isNotEmpty()) block {
                val several = missing.size > 1
                Notice(
                    "Downloads won't start until ${missing.joinToString(" and ")} ${if (several) "are" else "is"} installed.",
                    "Install ${if (several) "them" else "it"} on the computer that runs the server.", danger = true,
                )
            }
            block {
                SettingsGroup(label = "What gets downloaded") {
                    row {
                        val known = s.sourceProfiles.map { it.id }
                        ChoiceRow(
                            "Download profile", withCurrent(known, s.downloadSourceProfile), s.downloadSourceProfile,
                            { id -> s.sourceProfiles.firstOrNull { it.id == id }?.name ?: "Unknown profile ($id)" },
                            help = "Decides which link is downloaded. Its priorities are set in Source priority.",
                        ) { id -> vm.save("download_source_profile", id) { it.copy(downloadSourceProfile = id) } }
                    }
                    row {
                        SwitchRow("Save subtitles", s.downloadSubtitles, help = "Up to three in your language, next to the video.") { on ->
                            vm.save("download_subtitles", on) { it.copy(downloadSubtitles = on) }
                        }
                    }
                }
            }
            s.downloadWifiOnly?.let { only ->
                block {
                    SettingsGroup {
                        row {
                            SwitchRow("Download only on Wi-Fi", only, help = "Without Wi-Fi, downloads wait. Turn this off to use mobile data too.") { on ->
                                vm.save("download_wifi_only", on) { it.copy(downloadWifiOnly = on) }
                            }
                        }
                    }
                }
            }
            s.downloadFolder?.let { folder ->
                block {
                    SettingsGroup(label = "Where downloads go", note = "What is downloaded already stays where it is.") {
                        row { DownloadFolderRow(vm, folder) }
                        if (folder.isNotEmpty()) row { ActionRow("Use the app's own folder", icon = Lucide.RotateCcw) { vm.saveDownloadFolder("") } }
                    }
                }
            }
            block {
                SettingsGroup(label = "Speed") {
                    row {
                        ChoiceRow(
                            "Downloads at once", withCurrent((1..5).toList(), s.downloadConcurrent), s.downloadConcurrent, { "$it" },
                            help = "The rest wait their turn.",
                        ) { n -> vm.save("download_concurrent", n) { it.copy(downloadConcurrent = n) } }
                    }
                    row {
                        ChoiceRow(
                            "Connections per download", withCurrent(listOf(1, 2, 4, 6, 8, 12, 16), s.downloadConnections), s.downloadConnections, { "$it" },
                            help = "More can be faster, but some hosts block clients that open many." + if (tools?.builtIn == true) " Downloads that run together share them." else "",
                        ) { n -> vm.save("download_connections", n) { it.copy(downloadConnections = n) } }
                    }
                }
            }
            if (tools?.enabled == true && !tools.builtIn) block {
                SettingsGroup(label = "Tools on the server") {
                    fun tool(name: String, what: String, version: String?, needed: Boolean) =
                        row { ValueRow(name, version ?: "Not installed", help = what, tone = if (version == null && needed) Tone.Danger else Tone.Plain) }
                    tool("yt-dlp", "Downloads streams.", tools.ytDlp, needed = true)
                    tool("aria2c", "Downloads files.", tools.aria2c, needed = true)
                    tool("ffmpeg", "Puts finished streams in an .mkv file. Without it they stay as they come.", tools.ffmpeg, needed = false)
                }
            }
        }
    }
}

private fun SettingsViewModel.saveDownloadFolder(folder: String) =
    save("download_folder", JsonPrimitive(folder)) { it.copy(downloadFolder = folder) }

/** [folder] as Android's picker names it, empty for the app's own. Picks another one when pressed. */
@Composable
private fun DownloadFolderRow(vm: SettingsViewModel, folder: String) {
    val context = LocalContext.current
    /** Null until looked at; a folder that can't be reached has an empty name. */
    var name by remember(folder) { mutableStateOf<String?>(null) }
    LifecycleResumeEffect(folder) {
        val look = lifecycleScope.launch { name = if (folder.isEmpty()) "" else withContext(Dispatchers.IO) { PickedFolder.name(context, folder) }.orEmpty() }
        onPauseOrDispose { look.cancel() }
    }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree == null) return@rememberLauncherForActivityResult
        try {
            // For good, and not just until the device restarts.
            context.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            vm.saveDownloadFolder(tree.toString())
        } catch (_: SecurityException) {
            vm.tell("Downloads can't be saved in that folder. Pick another one.")
        }
    }
    val away = folder.isNotEmpty() && name?.isEmpty() == true
    ActionRow(
        "Download folder",
        help = when {
            folder.isEmpty() -> "The app's own folder, which is deleted with the app. You can pick another, such as one on an SD card."
            away -> "The folder can't be reached now. Until it can, finished downloads stay in the app's own folder."
            else -> listOfNotNull(name?.takeIf { it.isNotEmpty() }, "Downloads move there once they finish.").joinToString(". ")
        },
        helpTone = if (away) Tone.Warning else Tone.Plain, icon = Lucide.Folder,
    ) {
        // Many TVs have no picker.
        try { pick.launch(null) } catch (_: ActivityNotFoundException) { vm.tell("This device has no way to pick a folder.") }
    }
}

@Composable
internal fun DesktopPlayerPage(vm: SettingsViewModel) {
    SettingsPageFrame(SettingsPage.DesktopPlayer.title, intro = "For videos you play in mpv on the server's own screen.") {
        whenLoaded(vm) { s ->
            if (vm.status?.mpvAvailable == false) block {
                Notice("This server can't open mpv, so these settings have no effect.", "It needs mpv installed and a screen to show it on.")
            }
            block {
                SettingsGroup {
                    row {
                        SwitchRow("Send every stream through the proxy", s.proxyAll, help = "Only needed when a site rejects mpv's own requests.") { on ->
                            vm.save("proxy_all", on) { it.copy(proxyAll = on) }
                        }
                    }
                    // The server takes these only from its own computer.
                    row { ValueRow("Extra mpv options", s.mpvExtraArgs.joinToString(" ").ifEmpty { "None" }, help = "You can only change these on the server's own computer.") }
                }
            }
        }
    }
}

@Composable
internal fun BrowserPage(vm: SettingsViewModel) {
    val b = (vm.browser as? Load.Ok)?.value
    SettingsPageFrame(
        SettingsPage.Browser.title,
        intro = "Some sites only work in a real browser. The server runs Chromium in the background for them.",
    ) {
        whenLoaded(vm) { s ->
            if (b != null && b.executable == null) block {
                Notice("Chromium isn't installed on the server.", "Sites behind a Cloudflare check won't load until it is.", danger = true)
            } else b?.error?.let { error -> block { Notice(error, danger = true) } }
            block {
                SettingsGroup(
                    note = "Cloudflare often refuses a browser without a window. A virtual display passes more checks; a visible window lets you click " +
                        "through them yourself. Checks that still fail show a Solve button.",
                ) {
                    if (b != null) row {
                        if (b.running) ActionRow(
                            "Stop Chromium", busy = vm.browserBusy,
                            help = when (BrowserMode.of(b.mode ?: b.configuredMode)) {
                                BrowserMode.Visible -> "Running in a window on the server."
                                BrowserMode.Virtual -> "Running on a virtual display."
                                BrowserMode.Headless -> "Running without a window."
                            },
                        ) { vm.stopBrowser() }
                        else ValueRow("Chromium", "Not running", help = "Starts when a plugin needs it.")
                    }
                    row {
                        ChoiceRow("How it runs", BrowserMode.entries, BrowserMode.of(s.chromiumMode), { it.label }, describe = { it.about }) { vm.setBrowserMode(it) }
                    }
                }
            }
            if (b != null && b.clearances.isNotEmpty()) block {
                SettingsGroup(
                    label = "Passed Cloudflare checks", detail = "${b.clearances.size}",
                    note = "Reused until the site asks again. Forget one to solve it from scratch.",
                ) {
                    b.clearances.forEach { host ->
                        row { SettingRow(host) { TextButton(onClick = { vm.forgetClearance(host) }, enabled = !vm.browserBusy, modifier = Modifier.tvFocusIndicator()) { Text("Forget") } } }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ServersPage(vm: SettingsViewModel, actions: SettingsActions) {
    val app = LocalContext.current.app
    val device = deviceNoun()
    val onDevice = LocalOnDevice.current
    var signingOut by rememberSaveable { mutableStateOf(false) }
    var approving by rememberSaveable { mutableStateOf(false) }
    SettingsPageFrame(SettingsPage.Servers.titleFor(onDevice)) {
        // The page is already called what the list would be.
        block { ServerList(onPick = actions.pickServer, onAdd = actions.addServer, label = "Servers".takeUnless { onDevice }) { app.servers.forget(it.config) } }
        // The server in the app has no accounts.
        if (onDevice) return@SettingsPageFrame
        block {
            val server = app.api.server ?: return@block
            val withPlugins by remember(server.baseUrl) { app.prefs.pluginSettingsCopied(server.baseUrl) }.collectAsState(null)
            SettingsGroup(
                label = "If this server can't be reached",
                note = "This $device keeps a copy of the server's repositories, plugins and playback settings, and is set up with it the first time you use This device.",
            ) {
                row {
                    SwitchRow("Copy plugin settings too", withPlugins == true, help = "They can hold logins. The copy is encrypted on this $device.") { on ->
                        app.scope.launch { app.setups.includePluginSettings(server, on) }
                    }
                }
            }
        }
        // With the Worker, other devices are approved on the account's own site.
        if (vm.auth?.mode == "local") block {
            SettingsGroup(label = "Other devices") {
                row { ActionRow("Sign in another device", help = "Approve the code a TV, phone or browser shows on its sign-in screen.") { approving = true } }
            }
        }
        block { SettingsGroup { row { ActionRow("Sign out this $device", help = "Your history and library stay on the server.", tone = Tone.Danger) { signingOut = true } } } }
    }
    if (approving) ApproveDeviceSheet { approving = false }
    if (signingOut) ConfirmDialog(
        "Sign out this $device?", "You can sign in again with a device code or your password. Your history and library stay on the server.",
        confirm = "Sign out", onDismiss = { signingOut = false },
    ) { signingOut = false; actions.signOut() }
}
