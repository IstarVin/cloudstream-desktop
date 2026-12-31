package desktop

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.MainAPI
import desktop.compat.DesktopContext
import desktop.config.Settings
import desktop.db.Database
import desktop.plugins.DesktopPackage
import desktop.plugins.DevSource
import desktop.plugins.JarPluginLoader
import desktop.plugins.PluginHost
import desktop.plugins.RepoSource
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.net.URLClassLoader
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** [PluginHost] in repo mode, in a folder of its own, with a repo publishing the KissKH plugin. */
class PluginHostTest {
    private val dataDir: File = createTempDirectory().toFile()
    private val failures = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> failures.add(e) })
    private val cs3 = javaClass.classLoader.getResource("KissKH.cs3")!!.readBytes()
    private val hash = MessageDigest.getInstance("SHA-256").digest(cs3).joinToString("") { "%02x".format(it) }
    @Volatile private var published = 2
    /** Holds back downloads of version 3 until it opens. */
    private val gate = CountDownLatch(1)
    private val updateRequests = AtomicInteger()
    private val indexRequests = AtomicInteger()

    private val server = LocalServer { ex ->
        when (ex.requestURI.path) {
            "/plugins.json" -> {
                indexRequests.incrementAndGet()
                ex.respond(200, """[{"internalName":"KissKH","version":$published,"url":"v$published.cs3","fileHash":"sha256-$hash","fileSize":${cs3.size}}]""", "application/json")
            }
            "/v2.cs3", "/v4.cs3" -> ex.respond(200, cs3, "application/octet-stream")
            "/v3.cs3" -> {
                updateRequests.incrementAndGet()
                gate.await(60, TimeUnit.SECONDS)
                ex.respond(200, cs3, "application/octet-stream")
            }
            else -> ex.respond(404, "")
        }
    }
    private val repoUrl = "${server.url}/plugins.json"
    private val id = RepoSource.idOf("KissKH", repoUrl)
    private val settings = Settings(
        Database(File(dataDir, "settings.db")),
        mapOf(
            Settings.PLUGIN_SOURCE to "repo", Settings.PLUGIN_REPO_URLS to listOf(repoUrl),
            Settings.ENABLED_PLUGINS to listOf(id), Settings.AUTO_UPDATE_PLUGINS to true,
        ),
    )
    private fun pluginHost(unloadGraceMs: Long = 15 * 60_000L, updatesAfterMs: Long? = null) =
        PluginHost(settings, dataDir, JarPluginLoader(null, dev), DesktopPackage, DevSource(dev, buildOnStart = false), unloadGraceMs, updatesAfterMs)
    private val dev = File(dataDir, "dev")
    private val prefsDir = DesktopContext.dataDir

    private fun strings(key: String, vararg values: String) = settings.update(JsonObject(mapOf(key to JsonArray(values.map(::JsonPrimitive)))))

    private suspend fun until(what: String, condition: () -> Boolean) = try {
        withTimeout(30_000) { while (!condition()) delay(20) }
    } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
        throw AssertionError("Timed out waiting until $what", e)
    }

    /** Installs the published version as an earlier run of the server would have. */
    private suspend fun preinstall() = openRepo().apply { refresh(); install("KissKH") }
    private fun openRepo() = RepoSource(listOf(repoUrl), RepoSource.dirFor(File(dataDir, "repo"), listOf(repoUrl)), DesktopPackage)

    /** The registries are global, so nothing may stay loaded after a test. */
    private suspend fun unloadAll(host: PluginHost) {
        strings(Settings.ENABLED_PLUGINS)
        until("everything is unloaded") { host.plugins.all { it.loaded == null } && host.providers().isEmpty() }
    }

    private val PluginHost.repo get() = source as RepoSource
    private fun PluginHost.version() = repo.installed("KissKH")?.current?.entry?.version

    @BeforeTest
    fun keepPreferencesHere() {
        DesktopContext.dataDir = dataDir
    }

    @AfterTest
    fun close() {
        gate.countDown()
        scope.cancel()
        server.close()
        DesktopContext.dataDir = prefsDir
    }

    @Test
    fun updatesNeitherHoldUpStartupNorASwitchOfTheRepos() = runBlocking {
        preinstall()
        published = 3
        indexRequests.set(0)
        val host = pluginHost()
        withTimeout(30_000) { host.start(scope) }
        assertTrue(host.ready.isCompleted)
        assertEquals(PluginHost.Status.LOADED, host.plugin("KissKH")!!.status)
        assertEquals(2, host.version(), "the update is still downloading")
        until("the update downloads") { updateRequests.get() == 1 }
        assertEquals(1, indexRequests.get(), "the index is read once")

        // The listeners work meanwhile, and a second switch doesn't wait for the first one's update check.
        val first = host.repo
        strings(Settings.PLUGIN_REPO_URLS, repoUrl, "$repoUrl?second")
        until("the source has both repos") { host.repo.urls.size == 2 }
        assertTrue(first.retired)
        val second = host.repo
        until("the switch checks for updates") { second.available("KissKH")?.version == 3 && indexRequests.get() >= 3 }
        strings(Settings.PLUGIN_REPO_URLS, repoUrl)
        until("the source has one repo again") { host.repo.urls.size == 1 }
        assertTrue(second.retired)
        assertEquals(2, host.version())

        gate.countDown()
        until("the update is installed") { host.version() == 3 }
        // Loading follows the save, so the state file is complete by then.
        until("the update is loaded") { host.plugin("KissKH")?.let { it.loaded != null && it.info.version == 3 } == true }
        assertEquals(3, openRepo().installed("KissKH")!!.current.entry.version)
        unloadAll(host)
    }

    /** As the app does it, which Android starts many times a day. */
    @Test
    fun aHostStartedOftenReadsTheReposOnlyWhenThatIsDue() = runBlocking {
        preinstall()
        published = 3
        gate.countDown()
        indexRequests.set(0)
        val host = pluginHost(updatesAfterMs = 0)
        host.start(scope)
        assertEquals(PluginHost.Status.LOADED, host.plugin("KissKH")!!.status)
        delay(500)
        assertEquals(0, indexRequests.get(), "they were read just now")
        assertEquals(2, host.version())
        unloadAll(host)

        val state = File(dataDir, "repo").walk().single { it.name == "state.json" }
        val longAgo = System.currentTimeMillis() - 7 * 3600_000L
        state.writeText(state.readText().replace(Regex(""""checkedAt":\s*\d+"""), """"checkedAt":$longAgo"""))
        strings(Settings.ENABLED_PLUGINS, id)
        val later = pluginHost(updatesAfterMs = 1_500)
        later.start(scope)
        assertEquals(1, indexRequests.get())
        assertEquals(0, updateRequests.get(), "the update waits")
        until("the update is loaded") { later.version() == 3 && later.plugin("KissKH")!!.info.version == 3 }
        unloadAll(later)
    }

    @Test
    fun automaticUpdatesDontUndoARollback() = runBlocking {
        preinstall()
        published = 3
        gate.countDown()
        val host = pluginHost()
        host.start(scope)
        until("the update is loaded") { host.version() == 3 && !host.building && host.plugin("KissKH")!!.info.version == 3 }

        host.rollback("KissKH")
        assertEquals(2, host.version())
        suspend fun updateAutomatically() {
            val before = indexRequests.get()
            settings.update(JsonObject(mapOf(Settings.AUTO_UPDATE_PLUGINS to JsonPrimitive(true))))
            until("the index is read again") { indexRequests.get() > before }
        }
        updateAutomatically()
        delay(1000)
        until("the check ends") { !host.building }
        assertEquals(2, host.version())
        assertEquals(1, updateRequests.get(), "the version isn't downloaded again")
        assertEquals(listOf(id), host.repo.updates(), "it's still on offer")

        published = 4
        updateAutomatically()
        until("a newer version is installed") { host.version() == 4 }
        until("it is loaded") { host.plugin("KissKH")!!.info.version == 4 }
        unloadAll(host)
    }

    @Test
    fun addingARepositoryInstallsItsEnabledPlugins() = runBlocking {
        val second = "$repoUrl?second"
        val secondId = RepoSource.idOf("KissKH", second)
        strings(Settings.ENABLED_PLUGINS, id, secondId)
        val host = pluginHost()
        host.start(scope)
        assertEquals(1, indexRequests.get())

        host.addRepository(second)
        assertEquals(listOf(repoUrl, second), host.repo.urls)
        for (plugin in listOf(id, secondId)) assertEquals(PluginHost.Status.LOADED, host.plugin(plugin)!!.status, host.plugin(plugin)!!.error)
        assertEquals(2, indexRequests.get(), "only the new repo's index is read")
        unloadAll(host)
    }

    /** With repos the watcher sleeps until their next check, hours away; a developer's folder is looked at all the time. */
    @Test
    fun switchingToAFolderWakesTheWatcher() = runBlocking {
        val host = pluginHost()
        host.start(scope)
        delay(2_500) // It has had its first look, and sleeps.
        settings.update(JsonObject(mapOf(Settings.PLUGIN_SOURCE to JsonPrimitive("dev"))))
        until("the source is the folder") { host.source is DevSource }
        until("the switch is over") { host.plugins.none { it.loaded != null } }
        File(dev, "Fresh").mkdirs()
        File(dev, "Fresh/build.gradle.kts").writeText("version = 1\ncloudstream { language = \"en\" }\n")
        until("the new plugin is seen") { host.plugins.any { it.name == "Fresh" } }
        unloadAll(host)
    }

    /** As with a full disk: the switch fails, and the source in use has to go on working. */
    @Test
    fun aSwitchThatCantSaveKeepsTheOldSource() = runBlocking {
        val host = pluginHost()
        host.start(scope)
        val old = host.repo
        val blocker = File(dataDir, "repo/repos/state.json.tmp").apply { mkdirs() }
        strings(Settings.PLUGIN_REPO_URLS, "$repoUrl?second")
        until("the switch fails") { failures.isNotEmpty() }
        assertSame(old, host.source)
        assertEquals(PluginHost.Status.LOADED, host.plugin("KissKH")!!.status)
        assertNotNull(old.jar("KissKH"), "the jars of the repo being removed are still there")

        blocker.delete()
        published = 4
        host.checkUpdates()
        assertEquals(emptyMap(), host.update())
        assertEquals(4, host.version())
        strings(Settings.PLUGIN_REPO_URLS, "$repoUrl?second")
        until("the switch works again") { host.repo.urls == listOf("$repoUrl?second") }
        unloadAll(host)
    }

    @Test
    fun providersCanBeListedWhilePluginsComeAndGo() {
        val host = pluginHost()
        val apis = List(20) { object : MainAPI() { override var name = "Fake" } }
        val stop = AtomicBoolean()
        val writer = thread {
            while (!stop.get()) {
                apis.forEach(APIHolder.allProviders::add)
                apis.forEach(APIHolder.allProviders::remove)
            }
        }
        try {
            repeat(100_000) { host.providers() }
        } finally {
            stop.set(true)
            writer.join()
        }
    }

    @Test
    fun anUnloadedPluginStaysUsableForAWhile() = runBlocking {
        val leftover = File(dataDir, "plugin-cache/old.jar").apply { parentFile.mkdirs(); writeText("x") }
        val host = pluginHost(unloadGraceMs = 5000)
        assertFalse(leftover.exists(), "copies of an earlier process are cleaned up")
        host.start(scope)
        val old = assertNotNull(host.plugin("KissKH")!!.loaded, host.plugin("KissKH")!!.error)
        assertTrue(host.providers().isNotEmpty())

        strings(Settings.ENABLED_PLUGINS)
        until("it is unloaded") { host.plugin("KissKH")!!.loaded == null }
        until("its providers are gone") { host.providers().isEmpty() }
        // Long enough for a close that doesn't wait to have happened.
        delay(500)
        assertTrue(File(old.filename).exists())
        assertNotNull((old.plugin.classLoader as URLClassLoader).findResource("manifest.json"), "the loader is still open")

        strings(Settings.ENABLED_PLUGINS, id)
        until("it is loaded again") { host.plugin("KissKH")!!.loaded != null }
        val again = host.plugin("KissKH")!!.loaded!!
        assertTrue(again.filename != old.filename, "a reload gets its own copy")
        until("the old copy is deleted") { !File(old.filename).exists() }
        assertTrue(File(again.filename).exists())
        assertTrue(host.providers().isNotEmpty())
        unloadAll(host)
    }
}
