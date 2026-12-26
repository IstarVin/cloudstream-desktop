package desktop

import desktop.compat.DesktopContext
import desktop.config.Config
import desktop.config.Paths
import desktop.config.Settings
import desktop.db.Database
import desktop.plugins.DesktopPackage
import desktop.plugins.DevSource
import desktop.plugins.JarPluginLoader
import desktop.plugins.PluginHost
import desktop.plugins.PluginRuntime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.slf4j.bridge.SLF4JBridgeHandler
import java.io.File
import kotlin.system.exitProcess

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
    val host = PluginHost(
        settings, Paths.dataDir, JarPluginLoader(config.androidSdk, config.devPath), DesktopPackage, DevSource(config.devPath, config.buildOnStart),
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
        "serve" -> serve(config, db, settings, host, scope)
        else -> {
            System.err.println("usage: cloudstream-desktop [serve | spike <Plugin> <query>]")
            exitProcess(2)
        }
    }
}
