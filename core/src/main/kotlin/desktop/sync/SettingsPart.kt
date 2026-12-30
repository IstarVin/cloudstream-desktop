package desktop.sync

import desktop.config.Settings
import desktop.db.Database
import desktop.player.SourceProfile
import desktop.plugins.RepoSource
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.net.InetAddress
import java.net.URI

/**
 * What servers share of the [settings]: the plugin repos, which plugins are on, the source profiles and how to play. Which
 * profile is chosen stays each server's own, like every setting that isn't in [SHARED].
 */
class SettingsPart(
    private val db: Database,
    private val settings: Settings,
    private val journal: SyncJournal,
    /** Plugins come from a folder of the developer's, not from repos: there is nothing about them to share. */
    private val devMode: () -> Boolean,
) : SyncPart {
    /** Where a repo is in the list. The earliest repo's provider keeps its bare name, so all servers need the same order. */
    @Serializable
    private data class Repo(val place: Long)

    init {
        settings.onSaving = ::noteSaved
    }

    override val kinds
        get() = if (devMode()) setOf(SyncKind.PROFILES, SyncKind.SETTING) else setOf(SyncKind.REPO, SyncKind.PLUGIN, SyncKind.PROFILES, SyncKind.SETTING)

    override fun all(): List<LocalItem> {
        val saved = settings.saved()
        fun items(kind: String, values: Map<String, String>) = values.map { (key, value) -> LocalItem(kind, key, value, changed = null) }
        return items(SyncKind.SETTING, SHARED.mapNotNull { key -> saved[key]?.let { key to it.toString() } }.toMap()) +
            items(SyncKind.PROFILES, profiles(saved)?.let { mapOf(PROFILES to it.toString()) }.orEmpty()) +
            if (devMode()) emptyList() else {
                items(SyncKind.REPO, places(sharedRepos(saved), knownPlaces()).mapValues { syncJson.encodeToString(Repo(it.value)) }) +
                    items(SyncKind.PLUGIN, sharedPlugins(saved).associateWith { ON })
            }
    }

    override fun value(kind: String, key: String): String? {
        val saved = settings.saved()
        return when (kind) {
            SyncKind.SETTING -> saved[key]?.toString()
            SyncKind.PROFILES -> saved[Settings.SOURCE_PROFILES]?.toString()
            SyncKind.REPO -> places(sharedRepos(saved), knownPlaces())[key]?.let { syncJson.encodeToString(Repo(it)) }
            else -> ON.takeIf { key in settings.strings(Settings.ENABLED_PLUGINS, saved) }
        }
    }

    /** Notes what somebody changed on this server. What [apply] writes doesn't come by here. */
    private fun noteSaved(before: Map<String, JsonElement>, after: Map<String, JsonElement>) {
        if (!journal.active) return
        for (key in SHARED) if (before[key] != after[key]) journal.mark(SyncKind.SETTING, key)
        if (before[Settings.SOURCE_PROFILES] != after[Settings.SOURCE_PROFILES]) journal.mark(SyncKind.PROFILES, PROFILES)
        if (devMode()) return

        val known = knownPlaces()
        val placesBefore = places(sharedRepos(before), known)
        val places = places(sharedRepos(after), known)
        for ((url, place) in places) if (placesBefore[url] != place || !isShared(SyncKind.REPO, url)) journal.mark(SyncKind.REPO, url)
        for (url in settings.repoUrls(before) - settings.repoUrls(after).toSet()) if (isShared(SyncKind.REPO, url)) journal.mark(SyncKind.REPO, url, deleted = true)
        if (places != known) keepPlaces(places)

        for (id in sharedPlugins(after)) if (!isShared(SyncKind.PLUGIN, id)) journal.mark(SyncKind.PLUGIN, id)
        for (id in settings.strings(Settings.ENABLED_PLUGINS, before) - settings.strings(Settings.ENABLED_PLUGINS, after).toSet())
            if (isShared(SyncKind.PLUGIN, id)) journal.mark(SyncKind.PLUGIN, id, deleted = true)
    }

    private fun isShared(kind: String, key: String) = journal.entry(kind, key)?.deleted == false

    override fun apply(change: Change, journal: SyncJournal) {
        val value = change.value?.let(Json::parseToJsonElement)
        when (change.kind) {
            SyncKind.SETTING -> {
                require(change.key in SHARED) { "Not a shared setting" }
                if (value != null) settings.check(change.key, value)
                save(change.key, value)
            }
            SyncKind.PROFILES -> {
                val profiles = value?.let { settings.readProfiles(it, syncJson) }
                save(Settings.SOURCE_PROFILES, profiles?.let { Json.encodeToJsonElement(kotlinx.serialization.serializer<List<SourceProfile>>(), it) })
                keepChoices(profiles ?: SourceProfile.defaults())
            }
            SyncKind.REPO -> {
                val url = change.key
                require(Settings.repoUrl(url) == url && !isLocal(url)) { "Not a repo to share" }
                val saved = settings.saved()
                val places = places(sharedRepos(saved), knownPlaces()).toMutableMap()
                if (value == null) places -= url else places[url] = syncJson.decodeFromString<Repo>(change.value).place
                arrange(settings.repoUrls(saved).filter { it != url || value != null }, places)
            }
            SyncKind.PLUGIN -> {
                val enabled = settings.strings(Settings.ENABLED_PLUGINS, settings.saved()).toSet()
                save(Settings.ENABLED_PLUGINS, strings((if (value != null) enabled + change.key else enabled - change.key).sorted()))
            }
        }
    }

    /** Ours go after the hub's, or a provider could change its name on every other server. */
    override fun merging(theirs: List<Change>) {
        val hub = theirs.filter { it.kind == SyncKind.REPO }.mapNotNull { c -> c.value?.let { v -> c.key to runCatching { syncJson.decodeFromString<Repo>(v).place }.getOrDefault(0) } }.toMap()
        if (hub.isEmpty()) return
        val saved = settings.saved()
        val shared = sharedRepos(saved)
        var next = hub.values.max()
        arrange(settings.repoUrls(saved), shared.associateWith { hub[it] ?: ++next })
    }

    override fun clear(coming: List<Change>) {
        val saved = settings.saved()
        for (key in SHARED) save(key, null)
        save(Settings.SOURCE_PROFILES, null)
        if (coming.none { it.kind == SyncKind.PROFILES && it.value != null }) keepChoices(SourceProfile.defaults())
        if (devMode()) return
        val repos = sharedRepos(saved).toSet()
        val plugins = sharedPlugins(saved).toSet()
        if (repos.isNotEmpty()) save(Settings.PLUGIN_REPO_URLS, strings(settings.repoUrls(saved) - repos))
        if (plugins.isNotEmpty()) save(Settings.ENABLED_PLUGINS, strings(settings.strings(Settings.ENABLED_PLUGINS, saved) - plugins))
        keepPlaces(emptyMap())
    }

    override fun applied(kinds: Set<String>) = settings.reload()

    // ---- repos and plugins ---------------------------------------------------------------------------------------

    /**
     * The repos others get, in order. Not one that only this network has, nor one from config.toml that no plugin is on from:
     * every container comes with that, and nobody asked for it elsewhere.
     */
    private fun sharedRepos(saved: Map<String, JsonElement>): List<String> {
        val defaults = settings.defaultRepoUrls.toSet()
        val used by lazy { settings.strings(Settings.ENABLED_PLUGINS, saved).mapTo(HashSet()) { it.substringAfterLast('@', "") } }
        return settings.repoUrls(saved).filter { url ->
            Settings.repoUrl(url) == url && !isLocal(url) && (url !in defaults || RepoSource.repoKey(url) in used || isShared(SyncKind.REPO, url))
        }
    }

    /** The plugins that are on and from a shared repo. */
    private fun sharedPlugins(saved: Map<String, JsonElement>): List<String> {
        val repos = sharedRepos(saved).mapTo(HashSet(), RepoSource::repoKey)
        return settings.strings(Settings.ENABLED_PLUGINS, saved).filter { it.substringAfterLast('@', "") in repos }
    }

    /**
     * The place of each of [repos], which are in order: the one it has in [known], and for a new one the next. When they were
     * put in another order, all are counted anew.
     */
    private fun places(repos: List<String>, known: Map<String, Long>): Map<String, Long> {
        val places = LinkedHashMap<String, Long>()
        var last: Pair<Long, String>? = null
        for (url in repos) {
            val at = (known[url] ?: ((last?.first ?: -1) + 1)) to url
            if (last != null && ORDER.compare(at, last) <= 0) return repos.withIndex().associate { (i, u) -> u to i.toLong() }
            places[url] = at.first
            last = at
        }
        return places
    }

    /** Saves the repos in [urls] and [places]: those with a place in that order, the others where they are. */
    private fun arrange(urls: List<String>, places: Map<String, Long>) {
        val list = places.map { it.value to it.key }.sortedWith(ORDER).mapTo(ArrayList()) { it.second }
        urls.forEachIndexed { i, url -> if (url !in places) list.add(minOf(i, list.size), url) }
        save(Settings.PLUGIN_REPO_URLS, strings(list))
        keepPlaces(places)
    }

    private fun knownPlaces(): Map<String, Long> = journal.state(PLACES)?.let { syncJson.decodeFromString<Map<String, Long>>(it) }.orEmpty()
    private fun keepPlaces(places: Map<String, Long>) = journal.setState(PLACES, syncJson.encodeToString(places))

    // ---- profiles and values -------------------------------------------------------------------------------------

    /** The saved profiles, unless they are still as they were in the beginning. */
    private fun profiles(saved: Map<String, JsonElement>): JsonElement? =
        saved[Settings.SOURCE_PROFILES]?.takeIf { value -> runCatching { settings.readProfiles(value) }.getOrNull().let { it != null && it != SourceProfile.defaults() } }

    /** A chosen profile that is gone gives way to the first, as in [Settings.update]. */
    private fun keepChoices(profiles: List<SourceProfile>) {
        val saved = settings.saved()
        for (key in listOf(Settings.SOURCE_PROFILE, Settings.DOWNLOAD_SOURCE_PROFILE)) {
            val id = (saved[key] as? JsonPrimitive)?.longOrNull ?: 1
            if (profiles.none { it.id.toLong() == id }) save(key, JsonPrimitive(profiles.first().id))
        }
    }

    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))

    private fun save(key: String, value: JsonElement?) {
        if (value == null) db.update("DELETE FROM settings WHERE key = ?", key)
        else db.update("INSERT OR REPLACE INTO settings(key, value) VALUES(?, ?)", key, value.toString())
    }

    companion object {
        /** How to play and whether plugins update themselves: the same for every server, unlike paths, limits and browsers. */
        private val SHARED = listOf(Settings.AUTOPLAY_BEST, Settings.AUTOPLAY_NEXT, Settings.SKIP_SEGMENTS, Settings.AUTO_UPDATE_PLUGINS)
        /** The key of the only item with profiles: their ids are plain numbers, which two servers can give to different ones. */
        private const val PROFILES = "all"
        private const val ON = """{"on":true}"""
        private const val PLACES = "repo-places"
        private val ORDER = compareBy<Pair<Long, String>>({ it.first }, { it.second })

        /** Whether [url] is on this computer or its network, where other servers may not be. */
        internal fun isLocal(url: String): Boolean {
            val host = runCatching { URI(url).host }.getOrNull()?.lowercase()?.removeSurrounding("[", "]") ?: return true
            if (host.matches(Regex("[0-9.]+")) || ':' in host) {
                // Only digits, so this looks nothing up.
                val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return true
                val first = address.address[0].toInt() and 0xff
                val second = address.address[1].toInt() and 0xff
                return address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress || address.isAnyLocalAddress ||
                    // Unique local addresses, and what Tailscale and providers hand out.
                    if (address.address.size == 16) first and 0xfe == 0xfc else first == 100 && second in 64..127
            }
            return '.' !in host || LOCAL_NAMES.any(host::endsWith)
        }

        private val LOCAL_NAMES = listOf(".local", ".localhost", ".lan", ".home", ".internal", ".home.arpa")
    }
}
