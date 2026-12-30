package desktop

import com.lagradost.cloudstream3.plugins.BasePlugin
import desktop.api.PluginSettingsDto
import desktop.api.PrefEntry
import desktop.api.PrefTypes
import desktop.config.Settings
import desktop.db.Database
import desktop.plugins.DevPlugins
import desktop.plugins.ModuleInfo
import desktop.plugins.OpenPlugin
import desktop.plugins.PluginHost
import desktop.plugins.PluginLoader
import desktop.plugins.PluginPackage
import desktop.plugins.PluginPrefs
import desktop.plugins.RequestedPref
import desktop.sync.FileHubAccess
import desktop.sync.PluginSettingsPart
import desktop.sync.SyncJournal
import desktop.sync.SyncService
import desktop.sync.SyncTiming
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Declares a login in the file all plugins use. */
class DeclaringPlugin : BasePlugin() {
    companion object {
        const val SETTINGS_SCHEMA = """[{"file":"app","key":"login","type":"secret","label":"Login"},{"file":"app","key":"quality","type":"int","label":"Quality"}]"""
    }
}

/** Has a file of its own and declares nothing. */
class PlainPlugin : BasePlugin()

/** What people set in plugins, shared by [PluginSettingsPart] between hosts with stand-in plugins. */
class PluginSettingsSyncTest {
    private val hub = FakeHub()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val key = "csk_" + "a".repeat(64)

    @AfterTest
    fun close() {
        scope.cancel()
        hub.close()
    }

    private class MemoryPrefs : PluginPrefs {
        val files = HashMap<String, MutableMap<String, Any>>()
        @Synchronized override fun all(file: String): Map<String, Any?> = files[file]?.toMap().orEmpty()
        override fun requested(file: String): Map<String, RequestedPref> = emptyMap()
        @Synchronized override fun replace(file: String, values: Map<String, Any>) { files[file] = values.toMutableMap() }
        @Synchronized override fun set(file: String, key: String, value: Any?) {
            files.getOrPut(file) { HashMap() }.let { if (value == null) it.remove(key) else it[key] = value }
        }
    }

    private inner class Server(val name: String, val started: Boolean = true) {
        val dir: File = createTempDirectory(name).toFile()
        val db = Database(File(dir, "test.db"))
        val journal = SyncJournal(db)
        val settings = Settings(db, mapOf(
            Settings.PLUGIN_SOURCE to "dev", Settings.ENABLED_PLUGINS to listOf("Declaring", "Plain"), Settings.SYNC_PLUGIN_SETTINGS to true,
            Settings.PLUGIN_REPO_URLS to emptyList<String>(), Settings.AUTO_UPDATE_PLUGINS to false,
        ))
        val prefs = MemoryPrefs()
        val loads = AtomicInteger()
        private val loader = object : PluginLoader {
            override val prefs = this@Server.prefs
            override fun open(file: File, id: String, name: String): OpenPlugin {
                loads.incrementAndGet()
                return object : OpenPlugin {
                    override val instance = if (name == "Declaring") DeclaringPlugin() else PlainPlugin()
                    override val classLoader = javaClass.classLoader!!
                    override val openedPrefs = if (name == "Declaring") setOf("app") else setOf("Plain", "app")
                    override fun load() = Unit
                    override fun linkProblems() = emptyList<String>()
                    override fun close() = Unit
                }
            }
        }
        private val dev = object : DevPlugins {
            override val path = ""
            override val buildOnStart = false
            override val error = null
            override fun builtAt(id: String) = 1L
            override suspend fun build(ids: Collection<String>) = error("Nothing to build")
            override fun discover() = listOf("Declaring", "Plain").map { ModuleInfo(it, 1, null, null, emptyList(), null, 1) }
            override fun jar(id: String) = File(dir, "$id.jar").apply { if (!exists()) writeText(id) }
            override fun missingReason(id: String) = ""
        }
        private val packages = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PluginPackage::class.java)) { _, _, _ -> error("Not used") } as PluginPackage
        val host = PluginHost(settings, dir, loader, packages, dev)
        val sync = SyncService(
            scope, db, journal, listOf(PluginSettingsPart(db, settings, journal, host, scope)), FileHubAccess(File(dir, "sync.json")), name, File(dir, "backups"),
            SyncTiming(settle = 100, every = 1_000, fresh = 0, retry = 200),
        )

        init {
            if (started) runBlocking { host.start(scope) }
        }

        suspend fun connect() = apply { sync.connect(hub.url, key) }
        suspend fun exchange() = assertTrue(sync.exchange(), "exchange failed: ${sync.describe().error}")
        /** As the settings form does: everything in the file, with [changes]. */
        fun form(file: String, vararg changes: Pair<String, Any?>) = host.savePrefs(PluginSettingsDto(mapOf(file to
            (prefs.all(file) + changes).mapNotNull { (k, v) -> v?.let { PrefEntry(k, PrefTypes.typeOf(it), if (it is Set<*>) it.joinToString(",") else it.toString()) } })))
        operator fun get(file: String) = prefs.all(file)
    }

    private fun together(block: suspend () -> Unit) = runBlocking { block() }

    @Test
    fun onlyWhatIsASettingIsShared() = together {
        val a = Server("a")
        a.prefs.replace("app", mapOf("login" to "me:secret", "cf_cookies" to "caught here", "empty" to ""))
        a.prefs.replace("Plain", mapOf("servers" to setOf("x", "y, z"), "on" to true, "limit" to 5L))
        a.connect()
        val b = Server("b")
        b.prefs.replace("app", mapOf("cf_cookies" to "b's own", "quality" to 720))
        val loads = b.loads.get()
        b.connect()
        b.sync.join(merge = true)
        assertEquals(mapOf<String, Any?>("login" to "me:secret", "cf_cookies" to "b's own", "quality" to 720), b["app"])
        assertEquals(mapOf<String, Any?>("servers" to setOf("x", "y, z"), "on" to true, "limit" to 5L), b["Plain"], "with their types")
        withinSeconds { b.loads.get() > loads }
        a.exchange()
        assertEquals(720, a["app"]["quality"])
        assertEquals("caught here", a["app"]["cf_cookies"])

        // What a plugin writes by itself stays, also in the file a setting is in.
        a.prefs.set("app", "links", "a cache")
        a.form("app", "quality" to 1080, "typed" to "by hand")
        a.exchange(); b.exchange()
        assertEquals(1080, b["app"]["quality"])
        assertEquals("by hand", b["app"]["typed"], "a key somebody added in the form")
        assertFalse("links" in b["app"])
        b.form("app", "typed" to null, "login" to "me:new")
        b.exchange(); a.exchange()
        assertFalse("typed" in a["app"])
        assertEquals("me:new", a["app"]["login"])
        assertEquals("a cache", a["app"]["links"])
        assertEquals(0, a.sync.describe().pending + b.sync.describe().pending)
    }

    @Test
    fun savingTheFormWithoutAChangeSendsNothing() = together {
        val a = Server("a")
        a.prefs.replace("app", mapOf("login" to "me", "empty" to ""))
        a.connect()
        a.form("app", "empty" to null)
        assertEquals(0, a.journal.pending())
    }

    @Test
    fun aServerCanLeaveThemOut() = together {
        val a = Server("a")
        a.prefs.replace("app", mapOf("login" to "a"))
        a.connect()
        val b = Server("b")
        b.settings.update(buildJsonObject { put(Settings.SYNC_PLUGIN_SETTINGS, false) })
        b.prefs.replace("app", mapOf("login" to "b"))
        b.connect()
        b.sync.join(merge = false)
        assertEquals("b", b["app"]["login"])
        b.form("app", "login" to "still b")
        b.exchange(); a.exchange()
        assertEquals("a", a["app"]["login"])
        // Turned on, the hub's come, as when joining.
        b.settings.update(buildJsonObject { put(Settings.SYNC_PLUGIN_SETTINGS, true) })
        b.exchange()
        assertEquals("a", b["app"]["login"])
    }

    @Test
    fun usingTheHubsDataRemovesSettingsButNotCachesAndARestoreBringsThemBack() = together {
        val a = Server("a")
        a.prefs.replace("app", mapOf("login" to "a"))
        a.connect()
        val b = Server("b")
        b.prefs.replace("app", mapOf("login" to "b", "quality" to 480, "cf_cookies" to "b's own"))
        b.connect()
        b.sync.join(merge = false)
        assertEquals(mapOf<String, Any?>("login" to "a", "cf_cookies" to "b's own"), b["app"])
        b.sync.restore(b.sync.describe().backups.single().id)
        assertEquals(mapOf<String, Any?>("login" to "b", "quality" to 480, "cf_cookies" to "b's own"), b["app"])
    }

    @Test
    fun aHubIsNotFilledBeforeThePluginsHaveLoaded() = together {
        val a = Server("a", started = false)
        a.prefs.replace("app", mapOf("login" to "a"))
        val connecting = scope.async { a.connect() }
        delay(300)
        assertEquals(emptyMap(), hub.counts)
        a.host.start(scope)
        connecting.await()
        assertEquals(1, hub.counts["plugin-setting"])
    }

    private suspend fun withinSeconds(seconds: Int = 10, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + seconds * 1000
        while (!condition()) {
            assertTrue(System.currentTimeMillis() < end, "not within $seconds s")
            delay(20)
        }
    }
}
