package desktop.config

import java.io.File

/** Fixed startup configuration from `~/.config/cloudstream-desktop/config.toml`. Settings the UI can change live in [Settings]. */
data class Config(
    val bindHost: String,
    val bindPort: Int,
    val devPath: File,
    val buildOnStart: Boolean,
    val mpvPath: String,
    /** False on a headless host (a container): the server never starts mpv, and playback stays with the clients' own players. */
    val mpvEnabled: Boolean,
    val androidSdk: File?,
    val chromiumPath: String,
    val chromiumIdleMinutes: Long,
    val chromiumAutoClick: Boolean,
    /** OkHttp's per-host limit for the plugins' shared client (the extensions repo's rule is 2). */
    val maxRequestsPerHost: Int,
    /** Defaults for the UI-editable settings, by [Settings] key. */
    val settingDefaults: Map<String, Any>,
    val downloads: DownloadConfig = DownloadConfig(),
    /** Folders that the library's may be in, so that not every signed-in device can have the server read all it can. */
    val localRoots: List<File> = emptyList(),
) {
    companion object {
        const val DEFAULT_REPO_URL = "https://raw.githubusercontent.com/NropVox/cloudstream-extensions-nropvox/builds/repo.json"

        fun load(file: File = Paths.configFile): Config {
            if (!file.exists()) {
                file.parentFile.mkdirs()
                file.writeText(javaClass.getResource("/default-config.toml")!!.readText())
            }
            val t = Toml.parse(file.readText())
            val bind = (t["bind"] as? String ?: "0.0.0.0:6969")
            val host = bind.substringBeforeLast(':')
            val port = bind.substringAfterLast(':').toInt()
            fun str(k: String) = t[k] as? String
            fun bool(k: String) = t[k] as? Boolean
            fun long(k: String) = (t[k] as? Number)?.toLong()
            val devPath = File(str("plugins.dev_path") ?: "/mnt/AJ/Projects/cloudstream-extensions-istarvin")

            val defaults = mapOf(
                Settings.MPV_EXTRA_ARGS to ((t["mpv.extra_args"] as? List<*>)?.map { it.toString() } ?: emptyList<String>()),
                Settings.SYNC_PLUGIN_SETTINGS to true,
                Settings.AUTOPLAY_BEST to (bool("playback.autoplay_best") ?: true),
                Settings.AUTOPLAY_NEXT to (bool("playback.autoplay_next") ?: true),
                Settings.SHOW_NSFW to (bool("ui.show_nsfw") ?: false),
                Settings.PROXY_ALL to (bool("playback.proxy_all") ?: false),
                Settings.SKIP_SEGMENTS to (str("playback.skip_segments")?.takeIf { it in Settings.choices.getValue(Settings.SKIP_SEGMENTS) } ?: "prompt"),
                Settings.DISABLED_PLUGINS to ((t["plugins.disabled"] as? List<*>)?.map { it.toString() } ?: listOf("Fetcharr", "StreamCorner")),
                Settings.ENABLED_PLUGINS to emptyList<String>(),
                // Without a local extensions repo, plugins come from the published one.
                Settings.PLUGIN_SOURCE to (str("plugins.source")?.takeIf { it in Settings.choices.getValue(Settings.PLUGIN_SOURCE) }
                    ?: if (File(devPath, "settings.gradle.kts").exists()) "dev" else "repo"),
                Settings.PLUGIN_REPO_URLS to ((t["plugins.repo_urls"] as? List<*>)?.map { it.toString() }?.takeIf { it.isNotEmpty() }
                    ?: listOf(str("plugins.repo_url") ?: DEFAULT_REPO_URL)),
                Settings.AUTO_UPDATE_PLUGINS to (bool("plugins.auto_update") ?: true),
                Settings.CHROMIUM_MODE to (str("chromium.mode")?.takeIf { it in Settings.choices.getValue(Settings.CHROMIUM_MODE) } ?: "headless"),
                Settings.DOWNLOAD_CONCURRENT to (long("downloads.concurrent") ?: 3L).coerceIn(Settings.ranges.getValue(Settings.DOWNLOAD_CONCURRENT)),
                Settings.DOWNLOAD_CONNECTIONS to (long("downloads.connections") ?: 4L).coerceIn(Settings.ranges.getValue(Settings.DOWNLOAD_CONNECTIONS)),
                Settings.DOWNLOAD_SUBTITLES to (bool("downloads.subtitles") ?: true),
                Settings.LOCAL_RECENT to true,
            )
            return Config(
                bindHost = host,
                bindPort = port,
                devPath = devPath,
                buildOnStart = bool("plugins.build_on_start") ?: true,
                mpvPath = str("mpv.path") ?: "mpv",
                mpvEnabled = bool("mpv.enabled") ?: true,
                androidSdk = str("android.sdk_path")?.let(::File),
                chromiumPath = str("chromium.path") ?: "chromium",
                chromiumIdleMinutes = long("chromium.idle_minutes") ?: 10L,
                chromiumAutoClick = bool("chromium.auto_click") ?: true,
                maxRequestsPerHost = (long("network.max_requests_per_host") ?: 2L).toInt().coerceAtLeast(1),
                settingDefaults = defaults,
                downloads = DownloadConfig(
                    enabled = bool("downloads.enabled") ?: true,
                    dir = str("downloads.path")?.takeIf { it.isNotBlank() }?.let(::path)
                        ?: Paths.defaultDownloadDir,
                    ytDlpPath = str("downloads.yt_dlp_path") ?: "yt-dlp",
                    aria2cPath = str("downloads.aria2c_path") ?: "aria2c",
                    ffmpegPath = str("downloads.ffmpeg_path") ?: "ffmpeg",
                ),
                localRoots = (t["local.roots"] as? List<*>)?.map { path(it.toString()) } ?: defaultLocalRoots(),
            )
        }

        private fun path(text: String) = File(text.replaceFirst(Regex("^~(?=/|$)"), Regex.escapeReplacement(System.getProperty("user.home"))))

        /** The home folder and wherever drives are mounted, on Windows every drive. */
        private fun defaultLocalRoots(): List<File> = buildList {
            add(File(System.getProperty("user.home")))
            if (File.separatorChar == '\\') addAll(File.listRoots()) else for (at in listOf("/media", "/mnt", "/run/media", "/Volumes")) add(File(at))
        }
    }
}
/** Where downloads go and the tools that fetch them. Paths of programs to run stay out of the UI on purpose. */
data class DownloadConfig(
    val enabled: Boolean = true,
    val dir: File = Paths.defaultDownloadDir,
    val ytDlpPath: String = "yt-dlp",
    val aria2cPath: String = "aria2c",
    val ffmpegPath: String = "ffmpeg",
)

object Paths {
    private val home = System.getProperty("user.home")
    private fun xdg(env: String, fallback: String) = File(System.getenv(env)?.takeIf { it.isNotBlank() } ?: "$home/$fallback")

    val configDir = File(xdg("XDG_CONFIG_HOME", ".config"), "cloudstream-desktop")
    val configFile = File(configDir, "config.toml")
    val dataDir = File(xdg("XDG_DATA_HOME", ".local/share"), "cloudstream-desktop").apply { mkdirs() }
    /**
     * `$CLOUDSTREAM_DOWNLOAD_DIR` as is (the Docker image sets `/downloads`), else `$XDG_DOWNLOAD_DIR/Cloudstream`
     * (from user-dirs.dirs when the variable isn't set), else `~/Downloads/Cloudstream`.
     */
    val defaultDownloadDir: File get() {
        System.getenv("CLOUDSTREAM_DOWNLOAD_DIR")?.takeIf { it.isNotBlank() }?.let { return File(it) }
        val fromEnv = System.getenv("XDG_DOWNLOAD_DIR")?.takeIf { it.isNotBlank() }
        val fromFile = fromEnv ?: runCatching {
            File(configHome, "user-dirs.dirs").readLines().firstNotNullOfOrNull { line ->
                Regex("""^XDG_DOWNLOAD_DIR="(.+)"$""").find(line.trim())?.groupValues?.get(1)
            }?.replace("\$HOME", home)
        }.getOrNull()
        return File(fromFile ?: "$home/Downloads", "Cloudstream")
    }
    private val configHome = xdg("XDG_CONFIG_HOME", ".config")
    val runtimeDir = File(System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() } ?: System.getProperty("java.io.tmpdir"))
}
