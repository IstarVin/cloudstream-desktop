package com.istarvin.cloudstream.ui

import androidx.compose.ui.graphics.vector.ImageVector
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.update.UpdateState
import desktop.api.BrowserStatusDto
import desktop.api.DownloadToolsDto
import desktop.api.LocalLibraryDto
import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.StatusDto
import desktop.api.SyncStatusDto
import kotlin.math.roundToInt

/** Where a page's settings live: on this device, on the server for everyone, or with this device's sign-in. */
internal enum class SettingsArea { Device, Server, Account }

/** The settings pages, in list order. Pages the web UI has too go by the same [id] there. */
internal enum class SettingsPage(
    val id: String, val title: String, val area: SettingsArea, val icon: ImageVector,
    /** Sets up something the server in the app doesn't have. */
    private val desktopOnly: Boolean = false,
) {
    General("general", "General", SettingsArea.Device, Lucide.AppWindow),
    Player("player", "Player", SettingsArea.Device, Lucide.CirclePlay),
    Subtitles("subtitles", "Subtitles", SettingsArea.Device, Lucide.Captions),
    Updates("updates", "App updates", SettingsArea.Device, Lucide.CircleArrowUp),
    Plugins("plugins", "Plugins", SettingsArea.Server, Lucide.Puzzle),
    Local("local", "Local files", SettingsArea.Server, Lucide.HardDrive),
    Autoplay("autoplay", "Auto-play and skipping", SettingsArea.Server, Lucide.SkipForward),
    Priority("priority", "Source priority", SettingsArea.Server, Lucide.ListOrdered),
    Downloads("downloads", "Downloads", SettingsArea.Server, Lucide.Download),
    DesktopPlayer("desktop-player", "Desktop player", SettingsArea.Server, Lucide.MonitorPlay, desktopOnly = true),
    Browser("browser", "Server browser", SettingsArea.Server, Lucide.Globe, desktopOnly = true),
    Sync("sync", "Sync", SettingsArea.Server, Lucide.RefreshCw),
    Servers("servers", "Servers and sign-in", SettingsArea.Account, Lucide.Server);

    /** Whether there is such a page; [onDevice] is for the app's own server. */
    fun listed(onDevice: Boolean) = !onDevice || !desktopOnly

    /** Nobody signs in to the server in the app. */
    fun titleFor(onDevice: Boolean) = if (onDevice && this == Servers) "Servers" else title

    companion object {
        fun of(id: String?): SettingsPage? = entries.firstOrNull { it.id == id }
    }
}

/** What the settings say instead of naming a server that can't be reached, when that is the one in the app. */
internal const val DEVICE_NOT_ANSWERING = "This device's server isn't answering"

/** What a page is set to right now, shown under its name in the list. */
internal data class Summary(val text: String, val tone: Tone = Tone.Plain)

private fun join(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")
internal fun count(n: Int, one: String, many: String = "${one}s") = "$n ${if (n == 1) one else many}"

internal fun generalSummary(deviceName: String, castHere: Boolean) = Summary(join(deviceName, if (castHere) null else "Casting off"))

/** General on the server in the app, where there is no casting to name the device for. */
internal fun onDeviceGeneralSummary(showNsfw: Boolean) = Summary(if (showNsfw) "NSFW providers shown" else "NSFW providers hidden")

/** "2×", "1.5×". */
internal fun speedLabel(speed: Float) = (if (speed % 1f == 0f) "${speed.toInt()}" else "$speed") + "×"

internal fun playerSummary(p: PlayerPrefs, tv: Boolean) =
    Summary(join("Seek ${p.seekStep} s", if (tv) null else "Hold for ${speedLabel(p.holdSpeed)}"))

internal fun subtitleSummary(p: PlayerPrefs) =
    Summary(join("${(p.subtitleScale * 100).roundToInt()}%", if (p.subtitleBackground) "Dark box" else "Outline"))

internal fun updatesSummary(installed: String, state: UpdateState) = when (state) {
    is UpdateState.Available -> Summary("Version ${state.release.version} is available", Tone.Warning)
    is UpdateState.Ready -> Summary("Version ${state.release.version} is ready to install", Tone.Warning)
    is UpdateState.Downloading -> Summary("Downloading version ${state.release.version}…")
    else -> Summary("Version $installed")
}

internal fun pluginsSummary(plugins: List<PluginDto>, source: PluginSourceDto): Summary {
    if (source.mode == "repo" && source.repoUrls.isEmpty()) return Summary("Add a repository to get started", Tone.Warning)
    if (plugins.isEmpty()) return Summary("No plugins found")
    val on = plugins.count { it.enabled }
    if (on == 0) return Summary("None of ${plugins.size} turned on", Tone.Warning)
    val failed = plugins.count { it.status.equals("error", ignoreCase = true) }
    return Summary(
        join(
            "$on of ${plugins.size} on",
            count(source.updates.size, "update").takeIf { source.updates.isNotEmpty() },
            "$failed failed".takeIf { failed > 0 },
        ),
    )
}

/** [library] is null on a server from before it had one. */
internal fun localSummary(library: LocalLibraryDto?): Summary {
    if (library == null) return Summary("Not available on this server")
    if (library.folders.isEmpty()) return Summary("No folders yet")
    val away = library.folders.count { it.error != null }
    if (away > 0) return Summary("${count(away, "folder")} can't be read", Tone.Warning)
    val state = if (library.scanning) "Reading" else "${library.tmdb.unsure} to check".takeIf { library.tmdb.unsure > 0 }
    return Summary(join(count(library.folders.size, "folder"), state))
}

/** How the player treats openings and endings: the stored value, its name in the settings and what it says in the list. */
internal enum class SkipMode(val id: String, val label: String, val summary: String) {
    Prompt("prompt", "Offer to skip", "Offers to skip intros"),
    Auto("auto", "Skip", "Skips intros"),
    Off("off", "Off", "");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: Prompt
    }
}

internal fun autoplaySummary(s: ServerSettings) = Summary(
    join(
        when {
            s.autoplayBest && s.autoplayNext -> "Auto-play on"
            s.autoplayBest -> "Plays the best link"
            s.autoplayNext -> "Plays the next episode"
            else -> "Auto-play off"
        },
        SkipMode.of(s.skipSegments).summary,
    ),
)

internal fun prioritySummary(s: ServerSettings, unsaved: Boolean) =
    if (unsaved) Summary("Unsaved changes", Tone.Warning) else Summary(s.activeProfile.name)

/** The tools downloads need that the server doesn't have. */
internal fun DownloadToolsDto.missing(): List<String> =
    if (builtIn) emptyList() else listOfNotNull("yt-dlp".takeIf { ytDlp == null }, "aria2c".takeIf { aria2c == null })

internal fun downloadsSummary(s: ServerSettings, tools: DownloadToolsDto?): Summary {
    if (tools != null && !tools.enabled) return Summary("Turned off on the server")
    val missing = tools?.missing().orEmpty()
    if (missing.isNotEmpty()) return Summary("Needs ${missing.joinToString(" and ")}", Tone.Danger)
    return Summary(join("Wi-Fi only".takeIf { s.downloadWifiOnly == true }, "${s.downloadConcurrent} at once", "With subtitles".takeIf { s.downloadSubtitles }))
}

internal fun desktopPlayerSummary(s: ServerSettings, status: StatusDto?) = Summary(
    when {
        status != null && !status.mpvAvailable -> "Not available on this server"
        s.proxyAll -> "Streams go through the proxy"
        else -> "Plays streams directly"
    },
)

/** How the server runs Chromium. */
internal enum class BrowserMode(val id: String, val label: String, val about: String) {
    Headless("headless", "Headless", "No window"),
    Virtual("xvfb", "Virtual display", "Passes more checks"),
    Visible("headed", "Visible window", "Solve checks yourself");

    companion object {
        fun of(id: String) = entries.firstOrNull { it.id == id } ?: Headless
    }
}

internal fun browserSummary(b: BrowserStatusDto): Summary {
    if (b.executable == null) return Summary("Chromium isn't installed", Tone.Danger)
    return Summary(
        join(
            BrowserMode.of(b.configuredMode).label,
            "Running".takeIf { b.running },
            count(b.clearances.size, "saved check").takeIf { b.clearances.isNotEmpty() },
        ),
    )
}

/** [status] is null on a server from before sync. */
internal fun syncSummary(status: SyncStatusDto?): Summary = when {
    status == null -> Summary("Not available on this server")
    status.state == "off" -> Summary("Not connected")
    status.error != null -> Summary("Couldn't reach the hub", Tone.Warning)
    status.state == "choose" -> if (status.hub == null) Summary("Connecting…") else Summary("Choose how to join", Tone.Warning)
    else -> Summary(if (status.pending > 0) "${count(status.pending, "change")} to send" else "In step")
}

/** What a hub or a server has, in words, the same as in web/src/lib/settings/summary.ts. */
internal fun syncCounts(counts: Map<String, Int>): String {
    fun some(kind: String, text: (Int) -> String) = counts[kind]?.takeIf { it > 0 }?.let(text)
    return listOfNotNull(
        some("history") { "${count(it, "title")} in the history" },
        some("watched") { count(it, "watched episode") },
        some("bookmark") { "$it in the library" },
        some("repo") { count(it, "plugin repo") },
        some("plugin") { "${count(it, "plugin")} turned on" },
        some("plugin-setting") { count(it, "plugin setting") },
        some("profiles") { "source profiles" },
        some("setting") { "playback settings" },
    ).joinToString(", ").ifEmpty { "nothing yet" }
}

internal fun serversSummary(name: String, saved: Int, problem: Boolean, onDevice: Boolean = false) = when {
    problem -> Summary(if (onDevice) DEVICE_NOT_ANSWERING else "Can't reach $name", Tone.Danger)
    saved > 1 -> Summary("$name · ${count(saved, "server")} saved")
    else -> Summary(name)
}
