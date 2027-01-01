package desktop.config

import desktop.db.Database
import desktop.player.SourceProfile
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.CopyOnWriteArrayList

/** UI-editable settings: values saved from the Settings page (SQLite) over the defaults from config.toml. */
class Settings(private val db: Database, private val defaults: Map<String, Any>) {
    private val profileJson = Json { encodeDefaults = true }
    private val listeners = CopyOnWriteArrayList<(String) -> Unit>()

    fun onChange(listener: (key: String) -> Unit) {
        listeners.add(listener)
    }

    /** The saved values as they are in the database. */
    fun saved(): Map<String, JsonElement> = buildMap {
        db.query("SELECT key, value FROM settings") { it.getString(1) to it.getString(2) }.forEach { (key, value) ->
            runCatching { Json.parseToJsonElement(value) }.onSuccess { put(key, it) }
        }
    }

    /** The saved values, loaded once. Whoever writes them other than by [update] has to call [reload]. */
    @Volatile private var cache: Map<String, JsonElement> = saved()

    /** Called by [update] in the transaction that saves something, with all saved values before and after it. */
    @Volatile var onSaving: (before: Map<String, JsonElement>, after: Map<String, JsonElement>) -> Unit = { _, _ -> }

    /** Takes over what was written to the database directly, and tells the listeners what is different. */
    @Synchronized
    fun reload() {
        val before = cache
        val now = saved()
        cache = now
        // The repos first: turning on a plugin needs the repo it is from.
        val changed = (before.keys + now.keys).filter { before[it] != now[it] }.sortedByDescending { it == PLUGIN_REPO_URLS }
        for (key in changed) listeners.forEach { it(key) }
    }

    private fun stored(key: String): JsonElement? = cache[key]

    fun bool(key: String): Boolean = (stored(key) as? JsonPrimitive)?.booleanOrNull ?: defaults[key] as Boolean
    fun long(key: String): Long = (stored(key) as? JsonPrimitive)?.longOrNull ?: (defaults[key] as Number).toLong()
    fun string(key: String): String = (stored(key) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: defaults[key].toString()

    /** As the [saved] values have it, by default the current ones. */
    @Suppress("UNCHECKED_CAST")
    fun strings(key: String, saved: Map<String, JsonElement> = cache): List<String> =
        (saved[key] as? JsonArray)?.map { (it as JsonPrimitive).content } ?: defaults[key] as List<String>

    /** The plugin repo URLs, in priority order. Falls back to a single URL saved before the setting became a list. */
    fun repoUrls(saved: Map<String, JsonElement> = cache): List<String> {
        val urls = if (saved[PLUGIN_REPO_URLS] == null) (saved[PLUGIN_REPO_URL] as? JsonPrimitive)?.takeIf { it.isString }?.let { listOf(it.content) } else null
        return (urls ?: strings(PLUGIN_REPO_URLS, saved)).distinct()
    }

    /** The repos config.toml names. They are used until a list is saved. */
    @Suppress("UNCHECKED_CAST")
    val defaultRepoUrls get() = defaults[PLUGIN_REPO_URLS] as? List<String> ?: emptyList()

    /** NSFW visibility for a client that hasn't made its own choice (older apps, or a device that never changed it). */
    val showNsfw get() = bool(SHOW_NSFW)
    val disabledPlugins get() = strings(DISABLED_PLUGINS).toSet()
    val enabledPlugins get() = strings(ENABLED_PLUGINS).toSet()

    fun sourceProfiles(): List<SourceProfile> = stored(SOURCE_PROFILES)?.let {
        Json.decodeFromString<List<SourceProfile>>(it.toString())
    } ?: SourceProfile.defaults()

    fun activeSourceProfile(): SourceProfile = chosenProfile(SOURCE_PROFILE)

    /** The profile that ranks links for downloads: Cloudstream's profile of the Download type. */
    fun downloadSourceProfile(): SourceProfile = chosenProfile(DOWNLOAD_SOURCE_PROFILE)

    private fun storedProfileId(key: String): Int = (stored(key) as? JsonPrimitive)?.longOrNull?.toInt() ?: 1

    /** The profile the setting [key] names, or the first one when there is no such profile. */
    private fun chosenProfile(key: String): SourceProfile {
        val id = storedProfileId(key)
        return sourceProfiles().let { all -> all.firstOrNull { it.id == id } ?: all.first() }
    }

    /** Every setting as JSON, for the Settings page. */
    fun all(): JsonObject = JsonObject(defaults.keys.associateWith { key ->
        when (val d = defaults[key]) {
            is Boolean -> JsonPrimitive(bool(key))
            is Number -> JsonPrimitive(long(key))
            is List<*> -> JsonArray(strings(key).map(::JsonPrimitive))
            else -> JsonPrimitive(string(key))
        }
    } + mapOf(
        SOURCE_PROFILE to JsonPrimitive(activeSourceProfile().id),
        DOWNLOAD_SOURCE_PROFILE to JsonPrimitive(downloadSourceProfile().id),
        SOURCE_PROFILES to profileJson.encodeToJsonElement(sourceProfiles()),
    ))

    /** Saves the known keys from [values], checking each against its default's type. All keys are written in one transaction. */
    @Synchronized
    fun update(values: JsonObject) {
        reload()
        // Validate the entire patch before writing: a malformed profile must not change the active selection.
        val profiles = values[SOURCE_PROFILES]?.let(::readProfiles)
        val profileIds = (profiles ?: sourceProfiles()).map { it.id }
        for ((key, v) in values) {
            if (key == SOURCE_PROFILE || key == DOWNLOAD_SOURCE_PROFILE) {
                require(v is JsonPrimitive && !v.isString && v.longOrNull in profileIds.map(Int::toLong)) { "Unknown source profile" }
                continue
            }
            if (key == SOURCE_PROFILES) continue
            check(key, v)
        }
        val saved = values.mapValues { (key, v) ->
            if (key == PLUGIN_REPO_URLS) {
                JsonArray((v as JsonArray).map { repoUrl((it as JsonPrimitive).content)!! }.distinct().map(::JsonPrimitive))
            } else v
        }.toMutableMap()
        // Without the profile it names, a choice goes to the first one. That is stored, or a profile added later could take
        // over the id and be chosen unasked.
        if (profiles != null) for (key in listOf(SOURCE_PROFILE, DOWNLOAD_SOURCE_PROFILE)) if (key !in saved) {
            val id = chosenProfile(key).id.takeIf { it in profileIds } ?: profileIds.first()
            if (id != storedProfileId(key)) saved[key] = JsonPrimitive(id)
        }
        db.transaction {
            for ((key, v) in saved) {
                db.update("INSERT INTO settings(key, value) VALUES(?, ?) ON CONFLICT(key) DO UPDATE SET value = excluded.value", key, v.toString())
            }
            onSaving(cache, cache + saved)
        }
        // Only after the commit: a failed write leaves the cache, like the database, unchanged.
        cache = cache + saved
        for (key in saved.keys) listeners.forEach { it(key) }
    }

    /** Turns one plugin on or off, leaving what somebody else may have changed about the others. */
    @Synchronized
    fun setPluginEnabled(id: String, enabled: Boolean) {
        reload()
        val selected = if (enabled) enabledPlugins + id else enabledPlugins - id
        update(JsonObject(mapOf(ENABLED_PLUGINS to JsonArray(selected.sorted().map(::JsonPrimitive)))))
    }

    /** Throws unless [value] can be what the setting [key] is set to. */
    fun check(key: String, value: JsonElement) {
        val d = defaults[key] ?: throw IllegalArgumentException("Unknown setting $key")
        val ok = when (d) {
            is Boolean -> (value as? JsonPrimitive)?.booleanOrNull != null
            is Number -> (value as? JsonPrimitive)?.longOrNull != null
            is List<*> -> value is JsonArray && value.all { it is JsonPrimitive && it.isString } &&
                (key != PLUGIN_REPO_URLS || value.all { repoUrl((it as JsonPrimitive).content) != null })
            else -> value is JsonPrimitive && value.isString && choices[key].let { it == null || value.content in it } &&
                (key != LOCAL_TMDB_LANGUAGE || value.content.matches(Regex("[a-z]{2}(-[A-Z]{2})?")))
        }
        require(ok) { "Setting $key has the wrong type or value" }
        ranges[key]?.let { range -> require((value as JsonPrimitive).longOrNull in range) { "Setting $key must be between ${range.first} and ${range.last}" } }
    }

    /** The profiles in a patch. Throws when they can't be stored. */
    fun readProfiles(value: JsonElement, json: Json = Json): List<SourceProfile> {
        val profiles = try {
            json.decodeFromString<List<SourceProfile>>(value.toString())
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid source profiles", e)
        }
        require(profiles.isNotEmpty()) { "At least one source profile is required" }
        require(profiles.size <= SourceProfile.MAX_COUNT) { "At most ${SourceProfile.MAX_COUNT} source profiles" }
        require(profiles.distinctBy { it.id }.size == profiles.size) { "Source profile ids must be unique" }
        profiles.forEach { it.validate() }
        return profiles
    }

    companion object {
        fun repoUrl(input: String): String? {
            val value = input.trim()
            return when {
                value.matches(Regex("""https?://\S+""")) -> value
                value.matches(Regex("""[A-Za-z0-9_-]+""")) -> "https://cutt.ly/$value"
                else -> null
            }
        }

        const val MPV_EXTRA_ARGS = "mpv_extra_args"
        const val SOURCE_PROFILE = "source_profile"
        const val SOURCE_PROFILES = "source_profiles"
        /** The id of the profile downloads rank links with (Cloudstream's "Download" profile type). */
        const val DOWNLOAD_SOURCE_PROFILE = "download_source_profile"
        /** How many downloads run at once. */
        const val DOWNLOAD_CONCURRENT = "download_concurrent"
        /** Connections per download: aria2c's `-x`/`-s`, yt-dlp's `-N`. */
        const val DOWNLOAD_CONNECTIONS = "download_connections"
        /** Save subtitles in the preferred language next to downloaded videos. */
        const val DOWNLOAD_SUBTITLES = "download_subtitles"
        /** Only the server in the app has this one: download over Wi-Fi (or a cable) alone. */
        const val DOWNLOAD_WIFI_ONLY = "download_wifi_only"
        /** Only the server in the app has this one: where finished downloads are moved to, as Android names a picked folder. Empty for the app's own folder. */
        const val DOWNLOAD_FOLDER = "download_folder"
        /** Whether what a person sets in plugins is shared with the other servers of a hub. It can hold logins. */
        const val SYNC_PLUGIN_SETTINGS = "sync_plugin_settings"
        /** A section on Home with what came last to any folder of the library (desktop.local). */
        const val LOCAL_RECENT = "local_recent"
        /** Look the library's titles up in TMDB. */
        const val LOCAL_TMDB = "local_tmdb"
        /** A person's own key for TMDB, empty for the one the build came with. */
        const val LOCAL_TMDB_KEY = "local_tmdb_key"
        /** The language that TMDB's texts are in, like `en-US`. */
        const val LOCAL_TMDB_LANGUAGE = "local_tmdb_language"
        const val AUTOPLAY_BEST = "autoplay_best"
        const val AUTOPLAY_NEXT = "autoplay_next"
        const val SHOW_NSFW = "show_nsfw"
        const val DISABLED_PLUGINS = "disabled_plugins"
        const val ENABLED_PLUGINS = "enabled_plugins"
        const val PROXY_ALL = "proxy_all"
        /** prompt | auto | off: what to do inside an AniSkip opening, ending or recap. */
        const val SKIP_SEGMENTS = "skip_segments"
        const val CHROMIUM_MODE = "chromium_mode"
        const val PLUGIN_SOURCE = "plugin_source"
        const val PLUGIN_REPO_URLS = "plugin_repo_urls"
        /** Install newer versions of installed plugins on their own (repo mode). */
        const val AUTO_UPDATE_PLUGINS = "auto_update_plugins"
        /** Pre-list setting; still read when [PLUGIN_REPO_URLS] was never saved. */
        const val PLUGIN_REPO_URL = "plugin_repo_url"

        /** What the library of files starts out with. */
        val localDefaults: Map<String, Any> = mapOf(LOCAL_RECENT to true, LOCAL_TMDB to true, LOCAL_TMDB_KEY to "", LOCAL_TMDB_LANGUAGE to "en-US")

        /** The allowed range of number settings that have one. */
        val ranges = mapOf(
            DOWNLOAD_CONCURRENT to 1L..5L,
            DOWNLOAD_CONNECTIONS to 1L..16L,
        )

        /** The allowed values of string settings that have a fixed set. */
        val choices = mapOf(
            CHROMIUM_MODE to setOf("headless", "xvfb", "headed"),
            PLUGIN_SOURCE to setOf("dev", "repo"),
            SKIP_SEGMENTS to setOf("prompt", "auto", "off"),
        )

        /**
         * Settings only the desktop (loopback) may change: they decide what code the server runs. mpv's command line can
         * name scripts, hooks and output files, so it's here too. (Paired devices manage the repo list.)
         */
        val desktopOnly = setOf(PLUGIN_SOURCE, PLUGIN_REPO_URL, MPV_EXTRA_ARGS)
    }
}
