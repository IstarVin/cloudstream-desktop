package com.istarvin.cloudstream.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.DesktopWindows
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.ui.graphics.vector.ImageVector
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.update.UpdateState
import desktop.api.BrowserStatusDto
import desktop.api.DownloadToolsDto
import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.StatusDto
import kotlin.math.roundToInt

/** Where a page's settings live: on this device, on the server for everyone, or with this device's sign-in. */
internal enum class SettingsArea { Device, Server, Account }

/** The settings pages, in list order. Pages the web UI has too go by the same [id] there. */
internal enum class SettingsPage(val id: String, val title: String, val area: SettingsArea, val icon: ImageVector) {
    General("general", "General", SettingsArea.Device, Icons.Rounded.Tune),
    Player("player", "Player", SettingsArea.Device, Icons.Rounded.PlayCircleOutline),
    Subtitles("subtitles", "Subtitles", SettingsArea.Device, Icons.Rounded.ClosedCaption),
    Updates("updates", "App updates", SettingsArea.Device, Icons.Rounded.SystemUpdate),
    Plugins("plugins", "Plugins", SettingsArea.Server, Icons.Rounded.Extension),
    Autoplay("autoplay", "Auto-play and skipping", SettingsArea.Server, Icons.Rounded.FastForward),
    Priority("priority", "Source priority", SettingsArea.Server, Icons.Rounded.FormatListNumbered),
    Downloads("downloads", "Downloads", SettingsArea.Server, Icons.Rounded.Download),
    DesktopPlayer("desktop-player", "Desktop player", SettingsArea.Server, Icons.Rounded.DesktopWindows),
    Browser("browser", "Server browser", SettingsArea.Server, Icons.Rounded.Language),
    Servers("servers", "Servers and sign-in", SettingsArea.Account, Icons.Rounded.Dns);

    companion object {
        fun of(id: String?): SettingsPage? = entries.firstOrNull { it.id == id }
    }
}

/** What a page is set to right now, shown under its name in the list. */
internal data class Summary(val text: String, val tone: Tone = Tone.Plain)

private fun join(vararg parts: String?) = parts.filterNot { it.isNullOrEmpty() }.joinToString(" · ")
private fun count(n: Int, one: String, many: String = "${one}s") = "$n ${if (n == 1) one else many}"

internal fun generalSummary(deviceName: String, castHere: Boolean) = Summary(join(deviceName, if (castHere) null else "Casting off"))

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
internal fun DownloadToolsDto.missing(): List<String> = listOfNotNull("yt-dlp".takeIf { ytDlp == null }, "aria2c".takeIf { aria2c == null })

internal fun downloadsSummary(s: ServerSettings, tools: DownloadToolsDto?): Summary {
    if (tools != null && !tools.enabled) return Summary("Turned off on the server")
    val missing = tools?.missing().orEmpty()
    if (missing.isNotEmpty()) return Summary("Needs ${missing.joinToString(" and ")}", Tone.Danger)
    return Summary(join("${s.downloadConcurrent} at once", "With subtitles".takeIf { s.downloadSubtitles }))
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

internal fun serversSummary(name: String, saved: Int, problem: Boolean) = when {
    problem -> Summary("Can't reach $name", Tone.Danger)
    saved > 1 -> Summary("$name · ${count(saved, "server")} saved")
    else -> Summary(name)
}
