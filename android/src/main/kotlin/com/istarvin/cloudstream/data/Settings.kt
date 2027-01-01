package com.istarvin.cloudstream.data

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import desktop.player.SourceProfile
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The server's settings the app reads (`/api/settings`); the desktop-only ones are ignored. */
@Serializable
data class ServerSettings(
    @SerialName("source_profile") val sourceProfile: Int = 1,
    @SerialName("source_profiles") val sourceProfiles: List<SourceProfile> = SourceProfile.defaults(),
    @SerialName("autoplay_best") val autoplayBest: Boolean = true,
    @SerialName("autoplay_next") val autoplayNext: Boolean = true,
    /** NSFW visibility for a device that hasn't chosen its own (see [Api.showNsfw]). */
    @SerialName("show_nsfw") val showNsfw: Boolean = false,
    @SerialName("proxy_all") val proxyAll: Boolean = false,
    /** prompt | auto | off */
    @SerialName("skip_segments") val skipSegments: String = "prompt",
    @SerialName("mpv_extra_args") val mpvExtraArgs: List<String> = emptyList(),
    /** headless | xvfb | headed */
    @SerialName("chromium_mode") val chromiumMode: String = "headless",
    /** The source profile that ranks links for downloads. */
    @SerialName("download_source_profile") val downloadSourceProfile: Int = 1,
    @SerialName("download_concurrent") val downloadConcurrent: Int = 3,
    @SerialName("download_connections") val downloadConnections: Int = 4,
    @SerialName("download_subtitles") val downloadSubtitles: Boolean = true,
    /** Null on a desktop, which has no such setting. */
    @SerialName("download_wifi_only") val downloadWifiOnly: Boolean? = null,
    /** The folder finished downloads are moved to, empty for the app's own. Null on a desktop. */
    @SerialName("download_folder") val downloadFolder: String? = null,
    /** Install newer versions of installed plugins on their own (repo mode). */
    @SerialName("auto_update_plugins") val autoUpdatePlugins: Boolean = true,
    /** Whether what people set in plugins is shared through the hub. Null on a server from before sync. */
    @SerialName("sync_plugin_settings") val syncPluginSettings: Boolean? = null,
    /** Whether the source "Local" starts its Home with what is new in any folder. */
    @SerialName("local_recent") val localRecent: Boolean = true,
    /** Whether the titles of local files are looked up in TMDB, in which language, and with whose key (empty for the server's own). */
    @SerialName("local_tmdb") val localTmdb: Boolean = true,
    @SerialName("local_tmdb_language") val localTmdbLanguage: String = "en-US",
    @SerialName("local_tmdb_key") val localTmdbKey: String = "",
    /** Ids of the plugins that are turned on. */
    @SerialName("enabled_plugins") val enabledPlugins: List<String> = emptyList(),
) {
    val activeProfile: SourceProfile get() = sourceProfiles.firstOrNull { it.id == sourceProfile } ?: SourceProfile(sourceProfile)

    /** What ranks links for downloads. */
    val downloadProfile: SourceProfile get() = sourceProfiles.firstOrNull { it.id == downloadSourceProfile } ?: SourceProfile(downloadSourceProfile)

    /** Without the source profile [id], as the server would have it: what it was chosen for goes on with the first one left. */
    fun withoutProfile(id: Int): ServerSettings {
        val left = sourceProfiles.filter { it.id != id }
        val first = left.firstOrNull()?.id ?: return this
        return copy(
            sourceProfiles = left, sourceProfile = if (sourceProfile == id) first else sourceProfile,
            downloadSourceProfile = if (downloadSourceProfile == id) first else downloadSourceProfile,
        )
    }
}

/** How the phone's player behaves; kept on the phone, not the server. */
data class PlayerPrefs(
    /** Seconds a double tap seeks. */
    val seekStep: Int = 10,
    /** Speed while the screen is held. */
    val holdSpeed: Float = 2f,
    /** Subtitle text size, relative to the default. */
    val subtitleScale: Float = 1f,
    /** Draw SRT/VTT subtitles on a dark box instead of with an outline. */
    val subtitleBackground: Boolean = false,
    /** Lift subtitles off the bottom edge, as a fraction of the height. */
    val subtitleBottom: Float = 0.06f,
    val brightnessGesture: Boolean = true,
    val volumeGesture: Boolean = true,
    val swipeSeek: Boolean = true,
    /** Seconds a swipe across the whole width seeks; 0 for the length of the video. */
    val swipeSeekSpan: Int = 180,
    /** Play link URLs directly instead of through the desktop's proxy when nothing needs it. */
    val directLinks: Boolean = false,
    /** 0 fit, 1 fill, 2 zoom. */
    val resizeMode: Int = 0,
    val pictureInPicture: Boolean = true,
    /** Keep the audio going when the player is hidden (screen off, app left without PiP); the notification controls it. */
    val backgroundPlay: Boolean = false,
    /** The player's time counts down to the end instead of naming the length. */
    val showTimeLeft: Boolean = false,
)

private val Context.store by preferencesDataStore("prefs")

class Prefs(private val context: Context) : SetupChoices {
    private object K {
        val server = stringPreferencesKey("server")
        val servers = stringPreferencesKey("servers")
        val awayFrom = stringPreferencesKey("away_from")
        val copyPluginSettings = stringSetPreferencesKey("copy_plugin_settings_of")
        val setupApplied = booleanPreferencesKey("setup_applied")
        val homeProvider = stringPreferencesKey("home_provider")
        val homeType = stringPreferencesKey("home_type")
        val homeCategories = stringSetPreferencesKey("home_categories")
        val seekStep = intPreferencesKey("seek_step")
        val holdSpeed = floatPreferencesKey("hold_speed")
        val subtitleScale = floatPreferencesKey("subtitle_scale")
        val subtitleBackground = booleanPreferencesKey("subtitle_background")
        val subtitleBottom = floatPreferencesKey("subtitle_bottom")
        val brightnessGesture = booleanPreferencesKey("brightness_gesture")
        val volumeGesture = booleanPreferencesKey("volume_gesture")
        val swipeSeek = booleanPreferencesKey("swipe_seek")
        val swipeSeekSpan = intPreferencesKey("swipe_seek_span")
        val directLinks = booleanPreferencesKey("direct_links")
        val resizeMode = intPreferencesKey("resize_mode")
        val pip = booleanPreferencesKey("pip")
        val backgroundPlay = booleanPreferencesKey("background_play")
        val showTimeLeft = booleanPreferencesKey("show_time_left")
        val recentSearches = stringPreferencesKey("recent_searches")
        val castId = stringPreferencesKey("cast_id")
        val castName = stringPreferencesKey("cast_name")
        val castReceiver = booleanPreferencesKey("cast_receiver")
        val playTarget = stringPreferencesKey("play_target")
        val showNsfw = booleanPreferencesKey("show_nsfw")
        val updatesCheckedAt = longPreferencesKey("updates_checked_at")
    }

    /** This device on the casting socket: its id (made once), its name if the user set one, and whether it takes casts. */
    data class CastPrefs(val id: String, val name: String?, val receiver: Boolean, val playTarget: String?)

    suspend fun cast(): CastPrefs {
        var id: String? = null
        context.store.edit { p -> id = p[K.castId] ?: java.util.UUID.randomUUID().toString().also { p[K.castId] = it } }
        val p = context.store.data.first()
        return CastPrefs(id!!, p[K.castName], p[K.castReceiver] ?: true, p[K.playTarget])
    }

    suspend fun setCastName(name: String?) = context.store.edit { if (name == null) it.remove(K.castName) else it[K.castName] = name }
    suspend fun setCastReceiver(on: Boolean) = context.store.edit { it[K.castReceiver] = on }
    suspend fun setPlayTarget(target: String?) = context.store.edit { if (target == null) it.remove(K.playTarget) else it[K.playTarget] = target }

    /** Whether this device shows NSFW content, or null to follow the server's default. See [Api.showNsfw]. */
    suspend fun showNsfw(): Boolean? = context.store.data.first()[K.showNsfw]
    suspend fun setShowNsfw(on: Boolean) = context.store.edit { it[K.showNsfw] = on }

    /** When a check for app updates last got an answer, or null before the first one. */
    suspend fun updatesCheckedAt(): Long? = context.store.data.first()[K.updatesCheckedAt]
    suspend fun setUpdatesCheckedAt(time: Long) = context.store.edit { it[K.updatesCheckedAt] = time }

    suspend fun server(): ServerConfig? =
        context.store.data.first()[K.server]?.let {
            runCatching { json.decodeFromString<ServerConfig>(it).let { config -> if (config.onDevice) config else config.copy(token = SessionVault.open(config.token)) } }.getOrNull()
        }

    /** Every server signed in to, the one in use included (versions before the list only stored that one). */
    suspend fun servers(): List<SavedServer> {
        val saved = context.store.data.first()[K.servers]
            ?.let { runCatching { json.decodeFromString<List<SavedServer>>(it) }.getOrNull() }.orEmpty()
            .map { it.copy(token = runCatching { SessionVault.open(it.token) }.getOrDefault("")) }
        return server()?.let { saved.with(it) } ?: saved
    }

    /** Saves the server in use together with the whole list, so the two can't disagree. */
    suspend fun setServers(active: ServerConfig?, all: List<SavedServer>) {
        context.store.edit { p ->
            if (active == null) p.remove(K.server) else p[K.server] = json.encodeToString(if (active.onDevice) active else active.copy(token = SessionVault.seal(active.token)))
            p[K.servers] = json.encodeToString(all.filterNot { it.onDevice }.map { it.copy(token = SessionVault.seal(it.token)) })
        }
    }

    /** The desktop that was left for "This device" because it couldn't be reached, by address. */
    suspend fun awayFrom(): String? = context.store.data.first()[K.awayFrom]
    suspend fun setAwayFrom(server: String?) = context.store.edit { p -> if (server == null) p.remove(K.awayFrom) else p[K.awayFrom] = server }

    fun pluginSettingsCopied(server: String): Flow<Boolean> = context.store.data.map { server in it[K.copyPluginSettings].orEmpty() }
    override suspend fun copiesPluginSettings(server: String): Boolean = pluginSettingsCopied(server).first()
    override suspend fun setCopiesPluginSettings(server: String, on: Boolean) {
        context.store.edit { all -> all[K.copyPluginSettings].orEmpty().let { all[K.copyPluginSettings] = if (on) it + server else it - server } }
    }

    override suspend fun setupApplied(): Boolean = context.store.data.first()[K.setupApplied] ?: false
    override suspend fun setSetupApplied() { context.store.edit { it[K.setupApplied] = true } }

    /** The source Home opens with on [server]. Each server has its own plugins; the shared key predates that. */
    suspend fun homeProvider(server: String): String? =
        context.store.data.first().let { it[stringPreferencesKey("home_provider@$server")] ?: it[K.homeProvider] }
    suspend fun setHomeProvider(server: String, name: String) = context.store.edit { it[stringPreferencesKey("home_provider@$server")] = name }

    /** The sources on [server] whose titles had no picture, for which Home holds no room for its hero. "home_without_hero" also had those with posters. */
    suspend fun homeWithoutHero(server: String): Set<String> =
        context.store.data.first()[stringSetPreferencesKey("home_without_pictures@$server")].orEmpty()
    suspend fun setHomeWithoutHero(server: String, source: String, without: Boolean) = context.store.edit {
        val key = stringSetPreferencesKey("home_without_pictures@$server")
        it[key] = if (without) it[key].orEmpty() + source else it[key].orEmpty() - source
    }

    // Preserve the old single-category preference until the user changes their selection.
    val homeCategories: Flow<Set<String>> = context.store.data.map {
        it[K.homeCategories] ?: setOfNotNull(it[K.homeType]?.takeUnless { id -> id == "all" })
    }
    suspend fun setHomeCategories(ids: Set<String>) = context.store.edit {
        it[K.homeCategories] = ids
        it.remove(K.homeType)
    }

    /** The last few searches, newest first. */
    val recentSearches: Flow<List<String>> = context.store.data.map { RecentSearches.decode(it[K.recentSearches]) }
    suspend fun addRecentSearch(query: String) = context.store.edit {
        it[K.recentSearches] = RecentSearches.encode(RecentSearches.add(RecentSearches.decode(it[K.recentSearches]), query))
    }
    suspend fun removeRecentSearch(query: String) = context.store.edit {
        it[K.recentSearches] = RecentSearches.encode(RecentSearches.decode(it[K.recentSearches]) - query)
    }
    suspend fun clearRecentSearches() = context.store.edit { it.remove(K.recentSearches) }

    val player: Flow<PlayerPrefs> = context.store.data.map { p -> p.toPlayerPrefs() }

    private fun Preferences.toPlayerPrefs(): PlayerPrefs {
        val d = PlayerPrefs()
        return PlayerPrefs(
            seekStep = this[K.seekStep] ?: d.seekStep,
            holdSpeed = this[K.holdSpeed] ?: d.holdSpeed,
            subtitleScale = this[K.subtitleScale] ?: d.subtitleScale,
            subtitleBackground = this[K.subtitleBackground] ?: d.subtitleBackground,
            subtitleBottom = this[K.subtitleBottom] ?: d.subtitleBottom,
            brightnessGesture = this[K.brightnessGesture] ?: d.brightnessGesture,
            volumeGesture = this[K.volumeGesture] ?: d.volumeGesture,
            swipeSeek = this[K.swipeSeek] ?: d.swipeSeek,
            swipeSeekSpan = this[K.swipeSeekSpan] ?: d.swipeSeekSpan,
            directLinks = this[K.directLinks] ?: d.directLinks,
            resizeMode = this[K.resizeMode] ?: d.resizeMode,
            pictureInPicture = this[K.pip] ?: d.pictureInPicture,
            backgroundPlay = this[K.backgroundPlay] ?: d.backgroundPlay,
            showTimeLeft = this[K.showTimeLeft] ?: d.showTimeLeft,
        )
    }

    suspend fun updatePlayer(change: (PlayerPrefs) -> PlayerPrefs) {
        context.store.edit { p ->
            val n = change(p.toPlayerPrefs())
            p[K.seekStep] = n.seekStep
            p[K.holdSpeed] = n.holdSpeed
            p[K.subtitleScale] = n.subtitleScale
            p[K.subtitleBackground] = n.subtitleBackground
            p[K.subtitleBottom] = n.subtitleBottom
            p[K.brightnessGesture] = n.brightnessGesture
            p[K.volumeGesture] = n.volumeGesture
            p[K.swipeSeek] = n.swipeSeek
            p[K.swipeSeekSpan] = n.swipeSeekSpan
            p[K.directLinks] = n.directLinks
            p[K.resizeMode] = n.resizeMode
            p[K.pip] = n.pictureInPicture
            p[K.backgroundPlay] = n.backgroundPlay
            p[K.showTimeLeft] = n.showTimeLeft
        }
    }
}

/** Recent searches, kept newest first without repeats (ignoring case) and capped. */
object RecentSearches {
    const val MAX = 8

    fun add(list: List<String>, query: String): List<String> {
        val q = query.trim()
        if (q.isEmpty()) return list
        return (listOf(q) + list.filterNot { it.equals(q, ignoreCase = true) }).take(MAX)
    }

    fun encode(list: List<String>): String = list.joinToString("\n")
    fun decode(raw: String?): List<String> = raw?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
}
