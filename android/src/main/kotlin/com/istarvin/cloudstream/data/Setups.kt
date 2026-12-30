package com.istarvin.cloudstream.data

import android.util.Log
import desktop.api.PluginDto
import desktop.api.PluginSettingsDto
import desktop.api.PluginSourceDto
import desktop.api.PrefEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** What "This device" takes over from a desktop, as it was [at] some time. */
@Serializable
data class Setup(
    val server: String,
    val at: Long,
    val repos: List<String>,
    /** The plugins that were on, by id. A desktop with a local extensions repo knows its plugins by name only. */
    val enabled: List<String>,
    /** The settings in [KEYS] the desktop has. */
    val settings: JsonObject,
    /** What the plugins keep, by preference file. It can hold logins, so it's null unless the person asked for it. */
    val pluginSettings: PluginSettingsDto? = null,
    /** The plugins whose settings were asked for but didn't come. */
    val unread: List<String> = emptyList(),
) {
    /** What to change in [current], this device's settings. It only adds repositories and plugins to those there are. */
    fun patch(current: JsonObject): JsonObject = JsonObject(
        settings + mapOf(
            REPOS to jsonStrings(current.strings(REPOS) + repos),
            ENABLED to jsonStrings(current.strings(ENABLED) + enabled.filter { '@' in it }),
        ),
    )

    /** What the plugins that were on are among [plugins]: ids to turn on, and the names of those that aren't there. */
    fun match(plugins: List<PluginDto>): Pair<List<String>, List<String>> {
        // By name alone, the copy from the earliest repository is meant.
        val byName = plugins.sortedBy { p -> repos.indexOf(p.repo).let { if (it < 0) Int.MAX_VALUE else it } }.groupBy { it.name }
        val ids = plugins.mapTo(HashSet()) { it.id }
        val found = enabled.associateWith { if ('@' in it) it.takeIf(ids::contains) else byName[it]?.first()?.id }
        return found.values.filterNotNull() to found.filterValues { it == null }.keys.map { it.substringBefore('@') }
    }

    companion object {
        const val REPOS = "plugin_repo_urls"
        const val ENABLED = "enabled_plugins"
        private val KEYS = setOf("source_profile", "source_profiles", "autoplay_best", "autoplay_next", "skip_segments", "auto_update_plugins")

        fun of(server: String, at: Long, source: PluginSourceDto, settings: JsonObject, pluginSettings: PluginSettingsDto?) = Setup(
            server, at,
            repos = source.repoUrls.filter { it.startsWith("http") },
            // The desktop keeps the choices for both kinds of source in one list.
            enabled = settings.strings(ENABLED).filter { ('@' in it) == (source.mode == "repo") },
            settings = JsonObject(settings.filterKeys { it in KEYS }),
            pluginSettings = pluginSettings,
        )
    }
}

private fun JsonObject.strings(key: String): List<String> = (this[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content }
private fun jsonStrings(values: List<String>) = JsonArray(values.distinct().map(::JsonPrimitive))

/** What [Setups] keep in the app's preferences. */
interface SetupChoices {
    /** Whether the copy of [server]'s setup has the plugins' settings too, which can hold logins. */
    suspend fun copiesPluginSettings(server: String): Boolean
    suspend fun setCopiesPluginSettings(server: String, on: Boolean)

    /** "This device" was set up like a desktop once; it isn't done again unasked. */
    suspend fun setupApplied(): Boolean
    suspend fun setSetupApplied()
}

/** How setting up went. A [problem] is worth more than a passing message. */
data class SetupNews(val text: String, val problem: Boolean)

/**
 * Copies of the desktops' setups, so that "This device" is ready before a desktop goes away. One is taken at most once a day while
 * its desktop is in use, and used the first time the app runs on its own server; after that only when asked for.
 *
 * The app can move to another server at any moment, so every request here goes through an [Api] of its own from [bind], never the app's.
 */
class Setups(
    private val file: File,
    private val choices: SetupChoices,
    private val api: Api,
    private val scope: CoroutineScope,
    private val bind: (ServerConfig) -> Api,
    private val replacePluginSettings: suspend (PluginSettingsDto) -> Unit,
    private val seal: (String) -> String = SessionVault::seal,
    private val open: (String) -> String = SessionVault::open,
    private val startMs: Long = 5_000,
) {
    private val device by lazy { bind(ServerConfig(ServerConfig.THIS_DEVICE, "")) }

    /** By server address, and under [PENDING] the plugins still to be turned on here. Null until read. */
    private val _all = MutableStateFlow<Map<String, Setup>?>(null)
    val all: StateFlow<Map<String, Setup>?> = _all

    private val _busy = MutableStateFlow(false)
    /** A setup is being put in place. */
    val busy: StateFlow<Boolean> = _busy

    private val _news = MutableStateFlow<SetupNews?>(null)
    /** How that went, until [said]. */
    val news: StateFlow<SetupNews?> = _news

    private val turn = Mutex()
    private var refreshing: Job? = null
    /** Forgotten since they were last in use: a copy still on its way is dropped. */
    private val forgotten = ConcurrentHashMap.newKeySet<String>()

    private suspend fun copies(): Map<String, Setup> = _all.value ?: turn.withLock { _all.value ?: load().also { _all.value = it } }

    private suspend fun load(): Map<String, Setup> = withContext(Dispatchers.IO) {
        for (again in 1..3) {
            if (!file.exists()) break
            // The keystore can fail for a moment, and what isn't read here is lost with the next copy.
            runCatching { json.decodeFromString<Map<String, Setup>>(open(file.readText())) }.onSuccess { return@withContext it }
            delay(200)
        }
        // A copy that can't be read back, say one that was damaged, is taken again soon.
        emptyMap()
    }

    private suspend fun change(edit: suspend (Map<String, Setup>) -> Map<String, Setup>) {
        copies()
        turn.withLock {
            val before = _all.value.orEmpty()
            val next = edit(before)
            if (next != before) withContext(NonCancellable + Dispatchers.IO) {
                val whole = File(file.path + ".tmp")
                whole.writeText(seal(json.encodeToString(next)))
                check(whole.renameTo(file)) { "Couldn't save the copy" }
                _all.value = next
            }
        }
    }

    /** Like [change], for taking out what may not stay: if that can't be saved, the whole file goes. */
    private suspend fun remove(edit: suspend (Map<String, Setup>) -> Map<String, Setup>) {
        try {
            change(edit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Setups", "Couldn't save the copies, so they are deleted", e)
            turn.withLock {
                withContext(NonCancellable + Dispatchers.IO) { if (!file.delete() && file.exists()) file.writeText("") }
                _all.value = runCatching { edit(_all.value.orEmpty()) }.getOrDefault(emptyMap())
            }
        }
    }

    /** Plugin settings don't stay without a yes, also when taking them out was interrupted. */
    private suspend fun dropUnwanted() = remove { all ->
        all.mapValues { (server, setup) -> if (setup.pluginSettings == null || choices.copiesPluginSettings(server)) setup else setup.copy(pluginSettings = null, unread = emptyList()) }
    }

    fun said() { _news.value = null }

    /** The app came on screen or moved to another server. */
    fun check() {
        refreshing?.cancel()
        val server = api.server ?: return
        if (server.onDevice) {
            scope.launch {
                attempt("tidy the copies") { dropUnwanted() }
                attempt("set up this device") { firstUse() }
                attempt("turn on the remaining plugins") { finish() }
            }
            return
        }
        forgotten -= server.baseUrl
        refreshing = scope.launch {
            // The screen that opens goes first.
            delay(startMs)
            attempt("tidy the copies") { dropUnwanted() }
            attempt("copy the setup") {
                val copy = copies()[server.baseUrl]
                val old = System.currentTimeMillis() - (copy?.at ?: 0) !in 0..if (copy?.unread.isNullOrEmpty()) DAY_MS else HOUR_MS
                if (old || copy?.pluginSettings == null && choices.copiesPluginSettings(server.baseUrl)) refresh(server)
            }
        }
    }

    private suspend fun refresh(server: ServerConfig) {
        val setup = read(server, choices.copiesPluginSettings(server.baseUrl))
        change { all ->
            // Signed out, forgotten or left meanwhile, or the plugins' settings aren't wanted any more.
            if (api.server?.baseUrl != server.baseUrl || server.baseUrl in forgotten) all
            else all + (server.baseUrl to if (choices.copiesPluginSettings(server.baseUrl)) setup else setup.copy(pluginSettings = null, unread = emptyList()))
        }
    }

    private suspend fun read(server: ServerConfig, withPluginSettings: Boolean): Setup {
        val desktop = bind(server)
        val before = copies()[server.baseUrl]?.pluginSettings?.files.orEmpty()
        val plugins = if (withPluginSettings) desktop.plugins().filter { it.enabled && it.settingsFiles.isNotEmpty() } else emptyList()
        val files = mutableMapOf<String, List<PrefEntry>>()
        val unread = mutableListOf<String>()
        for (p in plugins) try {
            for ((name, entries) in desktop.pluginSettings(p.id).files) {
                entries.filter { it.key.isNotBlank() && it.value != null }.takeIf { it.isNotEmpty() }?.let { files[name] = it }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("Setups", "Couldn't read the settings of ${p.name}", e)
            unread += p.name
            // What it had the last time is better than nothing.
            p.settingsFiles.forEach { name -> before[name]?.let { files.putIfAbsent(name, it) } }
        }
        return Setup.of(
            server.baseUrl, System.currentTimeMillis(), desktop.pluginSource(), desktop.settingsJson(),
            PluginSettingsDto(files).takeIf { withPluginSettings },
        ).copy(unread = unread)
    }

    /** Whether the copy of [server] holds the plugins' settings from now on. Turning it off also takes them out. */
    suspend fun includePluginSettings(server: ServerConfig, on: Boolean) = attempt("change what is copied") {
        choices.setCopiesPluginSettings(server.baseUrl, on)
        if (!on) dropUnwanted() else if (api.server?.baseUrl == server.baseUrl) refresh(server)
    }

    fun forget(server: String) {
        forgotten += server
        scope.launch {
            attempt("forget a choice") { choices.setCopiesPluginSettings(server, false) }
            attempt("drop a copy") { remove { it - server } }
        }
    }

    /** Sets this device up like the desktop used last, unless that was done before or something is set up here already. */
    private suspend fun firstUse() {
        if (choices.setupApplied()) return
        val setup = copies().filterKeys { it != PENDING }.values.filter { it.repos.isNotEmpty() }.maxByOrNull { it.at } ?: return
        whileBusy {
            if (device.settingsJson().let { it.strings(Setup.REPOS) + it.strings(Setup.ENABLED) }.isEmpty()) {
                apply(if (choices.copiesPluginSettings(setup.server)) setup else setup.copy(pluginSettings = null))
            } else choices.setSetupApplied()
        }
    }

    /**
     * Sets this device up like [server]: as it is now if it can be reached, else from the copy. [withPluginSettings] takes the plugins'
     * settings along, in place of those here.
     */
    suspend fun copyFrom(server: SavedServer, withPluginSettings: Boolean) = whileBusy {
        try {
            val now = withTimeoutOrNull(READ_MS) {
                try {
                    read(server.config, withPluginSettings)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            val setup = now ?: copies()[server.baseUrl]
            if (setup == null) _news.value = SetupNews("${server.label} can't be reached, and there is no copy of its setup yet.", problem = true)
            else apply(
                if (withPluginSettings) setup else setup.copy(pluginSettings = null, unread = emptyList()),
                listOfNotNull(
                    "${server.label} can't be reached, so its last copy was used.".takeIf { now == null },
                    "That copy has no plugin settings.".takeIf { withPluginSettings && setup.pluginSettings == null },
                ),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _news.value = SetupNews("Couldn't copy the setup. ${e.message.orEmpty()}".trim(), problem = true)
        }
    }

    /** One setup at a time; another one asked for meanwhile is dropped. */
    private suspend fun whileBusy(block: suspend () -> Unit) {
        if (!_busy.compareAndSet(expect = false, update = true)) return
        try {
            block()
        } finally {
            _busy.value = false
        }
    }

    private suspend fun apply(setup: Setup, remarks: List<String> = emptyList()) {
        check(api.onDevice) { "The app has moved to another server." }
        // First, as plugins read some of it while they load.
        setup.pluginSettings?.takeIf { it.files.isNotEmpty() }?.let { replacePluginSettings(it) }
        val before = device.settingsJson()
        val started = System.currentTimeMillis()
        val names = setup.enabled.filterNot { '@' in it }
        // Names only mean something once the repositories have been read. The app may be closed before that.
        if (names.isNotEmpty()) attempt("remember the plugins") {
            change { all ->
                val earlier = all[PENDING]
                all + (PENDING to Setup(PENDING, started, (setup.repos + earlier?.repos.orEmpty()).distinct(), (names + earlier?.enabled.orEmpty()).distinct(), JsonObject(emptyMap())))
            }
        }
        device.updateSettings(setup.patch(before))
        choices.setSetupApplied()
        // Repositories that were here already aren't read again.
        val read = awaitRepos(setup.repos, if (before.strings(Setup.REPOS).containsAll(setup.repos)) 1 else started)
        val found = if (read != null) turnOn(setup) else null
        val missing = found.takeIf { read == true }
        if (found != null) attempt("forget the plugins") { settle(names, missing = if (read == true) emptyList() else found) }
        if (!api.onDevice) return
        val unread = "Couldn't read the settings of ${setup.unread.joinToString(", ")}.".takeIf { setup.unread.isNotEmpty() }
        _news.value = SetupNews((remarks + summary(setup, missing) + listOfNotNull(unread)).joinToString(" "), remarks.isNotEmpty() || unread != null || missing != emptyList<String>())
    }

    /** Turns on what an earlier setup couldn't, once the repositories can be read. */
    private suspend fun finish() {
        val rest = copies()[PENDING] ?: return
        // This device reads its repositories only every few hours, also when it starts.
        if (device.pluginSource().checkedAt < rest.at) try {
            device.checkPluginUpdates()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // What it could read shows below.
        }
        val read = awaitRepos(rest.repos, rest.at) ?: return
        val missing = turnOn(rest)
        settle(rest.enabled, missing = if (read) emptyList() else missing)
    }

    /** Of [names], only the [missing] still wait. The others were turned on, and it's up to the person now whether they stay on. */
    private suspend fun settle(names: List<String>, missing: List<String>) = change { all ->
        val rest = all[PENDING] ?: return@change all
        val waiting = rest.enabled.filter { it !in names || it in missing }
        if (waiting.isEmpty()) all - PENDING else all + (PENDING to rest.copy(enabled = waiting))
    }

    /**
     * Whether [repos] could all be read, once this device has read its repositories since [since]; null if it couldn't read any.
     * Gives up when the app moves to another server.
     */
    private suspend fun awaitRepos(repos: List<String>, since: Long): Boolean? = withTimeoutOrNull(INDEX_MS) {
        // The server moves to changed repositories a moment after they are saved; until then it tells about those before.
        fun PluginSourceDto.moved() = this.repos.map { it.url } == repoUrls
        var source = device.pluginSource()
        while ((!source.moved() || source.checkedAt < since && source.error == null) && api.onDevice) {
            delay(500)
            source = device.pluginSource()
        }
        if (!source.moved() || source.checkedAt < since) return@withTimeoutOrNull null
        // After a restart, a repository that couldn't be read has no error until the next try, but no name or plugins either.
        val known = device.plugins().mapNotNullTo(HashSet()) { it.repo }
        source.repos.none { it.url in repos && (it.error != null || it.name == null && it.url !in known) }
    }

    /** Turns on the plugins known by name, which takes the repositories' lists. Returns the names that none of them has. */
    private suspend fun turnOn(setup: Setup): List<String> {
        var (ids, missing) = setup.match(device.plugins())
        // The list follows the repositories a moment later.
        for (again in 1..5) {
            if (missing.isEmpty()) break
            delay(500)
            setup.match(device.plugins()).let { ids = it.first; missing = it.second }
        }
        val on = device.settingsJson().strings(Setup.ENABLED)
        if (!on.containsAll(ids)) device.updateSettings(JsonObject(mapOf(Setup.ENABLED to jsonStrings(on + ids))))
        return missing
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Tried again the next time the app opens.
            Log.w("Setups", "Couldn't $what", e)
        }
    }

    internal companion object {
        const val PENDING = ""
        const val HOUR_MS = 60 * 60 * 1000L
        const val DAY_MS = 24 * HOUR_MS
        const val READ_MS = 20_000L
        const val INDEX_MS = 60_000L

        /** [missing] are the plugins that no repository has, or null if the repositories couldn't be read. */
        fun summary(setup: Setup, missing: List<String>?): String {
            fun count(n: Int, one: String, many: String) = "$n ${if (n == 1) one else many}"
            val repos = count(setup.repos.size, "repository", "repositories")
            if (missing == null) return "Copied $repos, but couldn't read " + if (setup.repos.size == 1) "it yet. Its plugins follow once it can be read." else "all of them yet. The other plugins follow once they can be read."
            val done = "Copied $repos and ${count(setup.enabled.size - missing.size, "plugin", "plugins")}."
            return if (missing.isEmpty()) done else "$done Not in those repositories: ${missing.joinToString(", ")}."
        }
    }
}
