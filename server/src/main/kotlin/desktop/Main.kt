package desktop

import desktop.auth.Auth
import desktop.compat.DesktopContext
import desktop.config.Config
import desktop.config.Paths
import desktop.config.Settings
import desktop.db.Database
import desktop.local.FfmpegFrames
import desktop.local.LocalLibrary
import desktop.local.PlainStorage
import desktop.local.Thumbnails
import desktop.local.Tmdb
import desktop.plugins.DesktopPackage
import desktop.plugins.DevSource
import desktop.plugins.JarPluginLoader
import desktop.plugins.PluginHost
import desktop.plugins.PluginRuntime
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.slf4j.bridge.SLF4JBridgeHandler

/** Held until the process ends; see [ServerLock]. */
private var serverLock: ServerLock? = null

fun main(args: Array<String>) {
    SLF4JBridgeHandler.removeHandlersForRootLogger()
    SLF4JBridgeHandler.install()
    DesktopContext.dataDir = Paths.dataDir
    // Server state, not downloads: lets the next start stop aria2c/yt-dlp that a killed server left running.
    desktop.download.ToolLedger.file = File(Paths.dataDir, "download-tools.txt")

    val config = Config.load()
    if ((args.firstOrNull() ?: "serve") == "serve") {
        serverLock = ServerLock.acquire(File(Paths.dataDir, "server.lock")) ?: run {
            System.err.println("Another cloudstream-desktop server is already running with ${Paths.dataDir}; stop it first.")
            exitProcess(1)
        }
    }
    val db = Database(File(Paths.dataDir, "cloudstream.db"))
    val settings = Settings(db, config.settingDefaults)
    PluginRuntime.configure(config, settings)
    val thumbnails = Thumbnails(File(Paths.dataDir, "thumbnails"), FfmpegFrames(config.downloads.ffmpegPath))
    val local = LocalLibrary(db, settings, PlainStorage(config.localRoots), System.getProperty("cs.debug.tmdb") ?: Tmdb.API, thumbnails) { file ->
        LocalLibrary.Address("http://127.0.0.1:${config.bindPort}/api/local/files/$file", mapOf(Auth.INTERNAL_HEADER to Auth.INTERNAL_TOKEN))
    }
    val host = PluginHost(
        settings, Paths.dataDir, JarPluginLoader(config.androidSdk, config.devPath), DesktopPackage, DevSource(config.devPath, config.buildOnStart),
        builtIn = local::providers,
    )
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    when (args.firstOrNull() ?: "serve") {
        "spike" -> {
            val (plugin, query) = args.drop(1).takeIf { it.size >= 2 } ?: run {
                System.err.println("usage: spike <Plugin> <query>")
                exitProcess(2)
            }
            runBlocking { host.start(scope) }
            spike(host, plugin, query)
            exitProcess(0)
        }
        "serve" -> serve(config, db, settings, host, local, scope)
        else -> {
            System.err.println("usage: cloudstream-desktop [serve | spike <Plugin> <query>]")
            exitProcess(2)
        }
    }
}
