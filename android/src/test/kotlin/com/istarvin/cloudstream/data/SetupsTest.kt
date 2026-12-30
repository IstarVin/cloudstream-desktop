package com.istarvin.cloudstream.data

import desktop.api.PluginDto
import desktop.api.PluginSettingsDto
import desktop.api.PluginSourceDto
import desktop.api.RepoDto
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Copying setups between two desktops and this device, all three played by small servers. */
class SetupsTest {
    @get:Rule val folder = TemporaryFolder()

    private val one = "https://one.example/repo.json"
    private val two = "https://two.example/repo.json"
    private fun id(name: String, repo: String) = "$name@${if (repo == one) 1 else 2}"

    private inner class Fake(val label: String, repos: List<String>, enabled: List<String>, val mode: String = "repo") {
        val settings = ConcurrentHashMap<String, JsonElement>(
            mapOf("plugin_repo_urls" to list(repos), "enabled_plugins" to list(enabled), "autoplay_best" to JsonPrimitive(label == "B")),
        )
        val changes = CopyOnWriteArrayList<String>()
        val brokenSettings: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())
        /** Whether the repositories can be read at all, and those that can't be on their own. */
        @Volatile var online = true
        @Volatile var dead = emptySet<String>()
        @Volatile var checkedAt = 1L
        /** How long after a change the old repositories are still the ones in use. */
        @Volatile var switchMs = 0L
        @Volatile private var before: Pair<Long, List<String>> = 0L to emptyList()
        private fun inUse() = before.let { (at, repos) -> if (System.currentTimeMillis() - at < switchMs) repos else strings("plugin_repo_urls") }
        private val site = MockWebServer().apply {
            dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answer(request) }
            start()
        }
        val config = ServerConfig(site.url("/").toString().removeSuffix("/"), "token-$label")

        private fun list(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
        fun strings(key: String) = (settings[key] as JsonArray).map { it.jsonPrimitive.content }
        fun close() = site.close()

        private fun answer(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            if (path == "/api/plugins/check-updates" && online) checkedAt = System.currentTimeMillis()
            val body = when {
                path == "/api/settings" -> {
                    if (request.method == "PUT") {
                        val text = request.body!!.utf8()
                        changes += text
                        val change = Json.parseToJsonElement(text).jsonObject
                        if ("plugin_repo_urls" in change) before = System.currentTimeMillis() to strings("plugin_repo_urls")
                        settings.putAll(change)
                        if ("plugin_repo_urls" in change && online) checkedAt = System.currentTimeMillis() + switchMs
                    }
                    JsonObject(settings).toString()
                }
                path == "/api/plugins/source" || path == "/api/plugins/check-updates" && online ->
                    json.encodeToString(PluginSourceDto(
                        mode, "", false, strings("plugin_repo_urls"), checkedAt = checkedAt.takeIf { it <= System.currentTimeMillis() } ?: 1,
                        error = if (!online) "No network" else dead.firstOrNull { it in inUse() }?.let { "$it: 404" },
                        repos = inUse().map { RepoDto(it, error = if (!online || it in dead) "404" else null) },
                    ))
                path == "/api/plugins" -> json.encodeToString(
                    listOf("Alpha" to one, "Beta" to one, "Gamma" to two).filter { online && it.second !in dead && it.second in inUse() }.map { (name, repo) ->
                        val id = if (mode == "dev") name else id(name, repo)
                        PluginDto(id, name, 1, null, "loaded", null, false, emptyList(), id in strings("enabled_plugins"), emptyList(), 0, listOf(name), repo = repo)
                    },
                )
                path.endsWith("/settings") -> {
                    val name = request.url.pathSegments[2].substringBefore('@')
                    if (name in brokenSettings) return MockResponse.Builder().code(500).body("""{"error":"broken"}""").build()
                    """{"files":{"$name":[{"key":"token","type":"string","value":"secret-$label-$name"}]}}"""
                }
                else -> return MockResponse.Builder().code(404).body("{}").build()
            }
            return MockResponse.Builder().body(body).build()
        }
    }

    private class Choices : SetupChoices {
        val copied: MutableSet<String> = ConcurrentHashMap.newKeySet()
        @Volatile var applied = false
        @Volatile var slowness = 0L
        override suspend fun copiesPluginSettings(server: String) = server in copied
        override suspend fun setCopiesPluginSettings(server: String, on: Boolean) { if (on) copied += server else copied -= server }
        override suspend fun setupApplied() = applied.also { delay(slowness) }
        override suspend fun setSetupApplied() { applied = true }
    }

    private val a = Fake("A", listOf(one), listOf(id("Alpha", one), id("Beta", one)))
    private val b = Fake("B", listOf(two), listOf(id("Gamma", two)))
    private val dev = Fake("Dev", listOf(one), listOf("Alpha", "Beta"), mode = "dev")
    private val phone = Fake("Phone", emptyList(), emptyList())
    private val here = ServerConfig(ServerConfig.THIS_DEVICE, "")

    private val choices = Choices()
    private val api = Api(a.config)
    private val crashes = CopyOnWriteArrayList<Throwable>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> crashes += e })
    private val file by lazy { folder.root.resolve("setups") }
    private val replaced = CopyOnWriteArrayList<PluginSettingsDto>()
    @Volatile private var replacing: suspend () -> Unit = {}
    @Volatile private var vault: (String) -> String = { it }

    private fun setups() = Setups(
        file, choices, api, scope,
        bind = { Api(it) { DeviceAddress(phone.config.baseUrl, "t") } },
        replacePluginSettings = { replacing(); replaced += it },
        seal = { vault(it) }, open = { vault(it) }, startMs = 0,
    )

    @After fun close() {
        scope.cancel()
        listOf(a, b, dev, phone).forEach { it.close() }
        assertEquals("Nothing may reach the app's scope, which would end the app", emptyList<Throwable>(), crashes)
    }

    private suspend fun until(what: String, done: suspend () -> Boolean) = try {
        withTimeout(10_000) { while (!done()) delay(20) }
    } catch (_: Exception) {
        throw AssertionError("Not in time: $what")
    }

    private suspend fun Setups.copy(of: Fake) {
        api.server = of.config
        check()
        until("a copy of ${of.label}") { all.value?.get(of.config.baseUrl) != null }
    }

    private suspend fun Setups.useThisDevice() { api.server = here; check() }

    @Test fun theFirstUseSetsTheDeviceUp() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(a)
        assertFalse("not asked for", "secret" in file.readText())
        setups.useThisDevice()
        until("news") { setups.news.value != null }
        assertEquals(SetupNews("Copied 1 repository and 2 plugins.", problem = false), setups.news.value)
        assertEquals(listOf(one), phone.strings("plugin_repo_urls"))
        assertEquals(listOf(id("Alpha", one), id("Beta", one)), phone.strings("enabled_plugins"))
        assertTrue(choices.applied)
        assertEquals(emptyList<PluginSettingsDto>(), replaced)
        assertEquals("the desktop is only read", emptyList<String>(), a.changes)
    }

    @Test fun movingToAnotherServerMeanwhileChangesNothingThere() = runBlocking<Unit> {
        val setups = setups()
        choices.copied += a.config.baseUrl
        setups.copy(a)
        val waiting = CompletableDeferred<Unit>()
        val moved = CompletableDeferred<Unit>()
        replacing = { waiting.complete(Unit); moved.await() }
        setups.useThisDevice()
        withTimeout(10_000) { waiting.await() }
        api.server = b.config
        moved.complete(Unit)
        until("the end") { !setups.busy.value }
        assertEquals(emptyList<String>(), b.changes)
        assertEquals(listOf(one), phone.strings("plugin_repo_urls"))
    }

    @Test fun anotherServersSettingsDontCountAsThisDevices() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(a)
        choices.slowness = 200
        setups.useThisDevice()
        delay(50)
        api.server = b.config
        delay(500)
        choices.slowness = 0
        setups.useThisDevice()
        until("the repository here") { phone.strings("plugin_repo_urls") == listOf(one) }
        assertEquals(emptyList<String>(), b.changes)
    }

    @Test fun pluginSettingsAreCopiedPerServerAndOnlyWhenAskedFor() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(a)
        setups.includePluginSettings(a.config, true)
        assertTrue("secret-A-Alpha" in file.readText())
        setups.copy(b)
        assertFalse("a yes for A isn't one for B", "secret-B" in file.readText())
        setups.includePluginSettings(a.config, false)
        assertFalse("secret" in file.readText())
        assertEquals("the rest of the copies stays", setOf(a.config.baseUrl, b.config.baseUrl), setups.all.value?.keys)
    }

    @Test fun aNoHoldsWhenItCantBeSaved() = runBlocking<Unit> {
        val setups = setups()
        choices.copied += a.config.baseUrl
        setups.copy(a)
        vault = { throw IOException("The keystore is broken") }
        setups.includePluginSettings(a.config, false)
        assertFalse(file.exists() && "secret" in file.readText())
        assertEquals(null, setups.all.value?.get(a.config.baseUrl)?.pluginSettings)
    }

    @Test fun aNoThatWasInterruptedIsCarriedOutLater() = runBlocking<Unit> {
        choices.copied += a.config.baseUrl
        setups().copy(a)
        choices.copied.clear()
        setups().useThisDevice()
        until("the device is set up") { choices.applied }
        assertFalse("secret" in file.readText())
        assertEquals(emptyList<PluginSettingsDto>(), replaced)
    }

    @Test fun onePluginThatFailsDoesntStopTheCopy() = runBlocking<Unit> {
        choices.copied += a.config.baseUrl
        a.brokenSettings += "Alpha"
        val setups = setups()
        setups.copy(a)
        assertEquals(setOf("Beta"), setups.all.value!!.getValue(a.config.baseUrl).pluginSettings!!.files.keys)
        setups.useThisDevice()
        until("news") { setups.news.value != null }
        assertEquals(SetupNews("Copied 1 repository and 2 plugins. Couldn't read the settings of Alpha.", problem = true), setups.news.value)
    }

    @Test fun pluginsKnownByNameAreTurnedOnOnceTheRepositoriesCanBeRead() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(dev)
        phone.online = false
        setups.useThisDevice()
        until("news") { setups.news.value != null }
        assertTrue("${setups.news.value}", setups.news.value!!.problem)
        assertEquals(emptyList<String>(), phone.strings("enabled_plugins"))
        phone.online = true
        phone.checkedAt = System.currentTimeMillis()
        // The app opens again.
        val later = setups()
        later.check()
        until("the plugins") { phone.strings("enabled_plugins") == listOf(id("Alpha", one), id("Beta", one)) }
        until("nothing left to do") { later.all.value?.keys == setOf(dev.config.baseUrl) }
    }

    @Test fun repositoriesReadBeforeTheSetupAreReadAgain() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(dev)
        phone.online = false
        setups.useThisDevice()
        until("news") { setups.news.value != null }
        // The app opens again, and this device last read its repositories before the setup, too recently to do so by itself.
        phone.online = true
        phone.checkedAt = 1
        setups().check()
        until("the plugins") { phone.strings("enabled_plugins") == listOf(id("Alpha", one), id("Beta", one)) }
    }

    @Test fun aPluginTurnedOffLaterStaysOff() = runBlocking<Unit> {
        val both = Fake("Both", listOf(one, two), listOf("Alpha", "Gamma"), mode = "dev")
        phone.dead = setOf(two)
        val setups = setups()
        setups.copy(both)
        setups.useThisDevice()
        until("news") { setups.news.value != null }
        both.close()
        assertEquals(listOf(id("Alpha", one)), phone.strings("enabled_plugins"))
        phone.settings["enabled_plugins"] = JsonArray(emptyList())
        val later = setups()
        later.check()
        delay(4_000)
        assertEquals("turned off by hand", emptyList<String>(), phone.strings("enabled_plugins"))
        phone.dead = emptySet()
        setups().check()
        until("the plugin that was still missing") { phone.strings("enabled_plugins") == listOf(id("Gamma", two)) }
    }

    @Test fun anotherRepositoryThatCantBeReadIsNoProblem() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(dev)
        phone.settings["plugin_repo_urls"] = JsonArray(listOf(JsonPrimitive(two)))
        phone.dead = setOf(two)
        phone.switchMs = 700
        api.server = here
        setups.copyFrom(SavedServer(dev.config.baseUrl, "", "Office PC"), withPluginSettings = false)
        assertEquals(SetupNews("Copied 1 repository and 2 plugins.", problem = false), setups.news.value)
        assertEquals(setOf(dev.config.baseUrl), setups.all.value?.keys)
    }

    @Test fun aNoDuringASaveHoldsToo() = runBlocking<Unit> {
        choices.copied += a.config.baseUrl
        val saving = CompletableDeferred<Unit>()
        vault = { if (it.startsWith("{") && "secret" in it) { saving.complete(Unit); Thread.sleep(300) }; it }
        val setups = setups()
        api.server = a.config
        setups.check()
        withTimeout(10_000) { saving.await() }
        setups.includePluginSettings(a.config, false)
        assertTrue(file.exists())
        assertFalse("secret" in file.readText())
    }

    @Test fun settingsThatCantBeReadAgainStayInTheCopy() = runBlocking<Unit> {
        choices.copied += a.config.baseUrl
        val setups = setups()
        setups.copy(a)
        a.brokenSettings += "Alpha"
        setups.includePluginSettings(a.config, true)
        val copy = setups.all.value!!.getValue(a.config.baseUrl)
        assertEquals(setOf("Alpha", "Beta"), copy.pluginSettings!!.files.keys)
        assertEquals(listOf("Alpha"), copy.unread)
    }

    @Test fun aServerForgottenDuringItsFirstCopyLeavesNothing() = runBlocking<Unit> {
        choices.copied += a.config.baseUrl
        vault = { Thread.sleep(300); it }
        val setups = setups()
        setups.check()
        delay(250)
        api.server = null
        setups.forget(a.config.baseUrl)
        delay(1_500)
        assertEquals(emptyMap<String, Setup>(), setups.all.value)
        assertFalse(file.exists() && "secret" in file.readText())
        assertEquals(emptySet<String>(), choices.copied.toSet())
    }

    @Test fun aKeystoreThatFailsOnceLosesNothing() = runBlocking<Unit> {
        setups().copy(b)
        var failures = 1
        vault = { if (failures-- > 0) throw IOException("The keystore is busy") else it }
        val setups = setups()
        setups.copy(a)
        assertEquals(setOf(a.config.baseUrl, b.config.baseUrl), setups.all.value?.keys)
    }

    @Test fun copyingByHandSaysWhatItCouldNotDo() = runBlocking<Unit> {
        val setups = setups()
        setups.copy(a)
        api.server = here
        a.close()
        setups.copyFrom(SavedServer(a.config.baseUrl, "", "Office PC"), withPluginSettings = true)
        assertEquals(
            SetupNews("Office PC can't be reached, so its last copy was used. That copy has no plugin settings. Copied 1 repository and 2 plugins.", problem = true),
            setups.news.value,
        )
        setups.copyFrom(SavedServer("http://127.0.0.1:1", "", "Attic"), withPluginSettings = false)
        assertEquals("Attic can't be reached, and there is no copy of its setup yet.", setups.news.value?.text)
    }
}
