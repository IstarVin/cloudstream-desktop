package com.istarvin.cloudstream.ui

import android.app.Application
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.json
import desktop.api.AuthStatus
import desktop.api.BrowserStatusDto
import desktop.api.PluginDto
import desktop.api.StatusDto
import desktop.player.SourceProfile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement

/** What the settings pages share. It lives as long as the server is in use, so edits survive moving between pages. */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application.app
    private val api = app.api
    private val saver = SettingsSaver(api::updateSettings)

    /** One-line results, for the snackbar of whichever page is on screen. */
    private val messageQueue = Channel<String>(Channel.BUFFERED)
    val messages = messageQueue.receiveAsFlow()

    val plugins = PluginsController(api, viewModelScope, ::tell)
    val status: StatusDto? get() = plugins.status

    /** Why the server's settings couldn't be read the last time; null while they could. */
    var problem by mutableStateOf<String?>(null)
        private set
    /** Asking again after a [problem], which stays until a try works. */
    var retrying by mutableStateOf(false)
        private set
    val settings: Load<ServerSettings>
        get() = saver.shown?.let { Load.Ok(it) } ?: problem?.let { Load.Failed(it) } ?: Load.Loading

    var browser by mutableStateOf<Load<BrowserStatusDto>>(Load.Loading)
        private set
    /** Chromium is being stopped, or a saved check is being forgotten. */
    var browserBusy by mutableStateOf(false)
        private set
    var auth by mutableStateOf<AuthStatus?>(null)
        private set

    private val edits = ProfileDraft()
    /** The source profile with the edits that aren't saved yet; null when there are none. */
    val draft: SourceProfile? get() = edits.profile
    val savingProfile: Boolean get() = edits.saving
    /** Source names added by hand. They are listed first, and aren't a change until their priority is one. */
    var addedSources by mutableStateOf(emptySet<String>())
        private set

    fun tell(message: String) { messageQueue.trySend(message) }

    /** This device's own player settings; null until they are read. */
    val player: StateFlow<PlayerPrefs?> = app.prefs.player.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private var refreshed: Long? = null

    /** For a page coming on screen: moving between pages shouldn't ask for the same things each time. */
    fun refreshIfStale() {
        val last = refreshed
        if (last == null || problem != null || SystemClock.elapsedRealtime() - last > 15_000) refresh()
    }

    /** Reads everything again, keeping what is on screen until the answers are in. */
    fun refresh() {
        refreshed = SystemClock.elapsedRealtime()
        plugins.refresh()
        viewModelScope.launch { loadSettings() }
        viewModelScope.launch { loadBrowser() }
        viewModelScope.launch { attempt { api.server?.let { api.authStatus(it) } }?.let { auth = it } }
    }

    /** Everything again, not only what the pressed "Try again" is about: a server that was away failed all of it. */
    fun retry() {
        retrying = true
        plugins.retrying = true
        refresh()
    }

    private suspend fun loadSettings() {
        problem = try {
            saver.load(api::settings)
            edits.rebase(storedProfiles)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.userMessage()
        }
        retrying = false
    }

    private suspend fun loadBrowser() {
        browser = try {
            Load.Ok(api.browser())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            browser as? Load.Ok ?: Load.Failed(e.userMessage())
        }
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    fun save(key: String, value: JsonElement, change: (ServerSettings) -> ServerSettings) {
        viewModelScope.launch { trySave { saver.save(key, value, change) } }
    }

    fun save(key: String, value: Boolean, change: (ServerSettings) -> ServerSettings) = save(key, JsonPrimitive(value), change)
    fun save(key: String, value: Int, change: (ServerSettings) -> ServerSettings) = save(key, JsonPrimitive(value), change)

    private suspend fun trySave(save: suspend () -> Unit): Boolean = try {
        save()
        // The answer carries every setting, so it is as good as a refresh.
        problem = null
        edits.rebase(storedProfiles)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        tell("Couldn't save the change. ${e.userMessage()}")
        false
    }

    fun updatePlayer(change: (PlayerPrefs) -> PlayerPrefs) { viewModelScope.launch { app.prefs.updatePlayer(change) } }

    /** Which providers and plugins this device lists; the lists on screen follow. */
    fun setShowNsfw(on: Boolean) {
        api.showNsfw = on
        viewModelScope.launch {
            app.prefs.setShowNsfw(on)
            plugins.refresh()
        }
    }

    /** The server stops a running browser when its mode changes, so the next request starts it the new way. */
    internal fun setBrowserMode(mode: BrowserMode) {
        viewModelScope.launch {
            if (trySave { saver.save("chromium_mode", JsonPrimitive(mode.id)) { it.copy(chromiumMode = mode.id) } }) loadBrowser()
        }
    }

    fun stopBrowser() = changeBrowser { api.stopBrowser() }
    fun forgetClearance(host: String) = changeBrowser { api.forgetClearance(host) }

    private fun changeBrowser(change: suspend () -> BrowserStatusDto) {
        if (browserBusy) return
        browserBusy = true
        viewModelScope.launch {
            try {
                browser = Load.Ok(change())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                tell(e.userMessage())
            } finally {
                browserBusy = false
            }
        }
    }

    /** The profiles as the server has them, so edits stay a draft until their save has succeeded. */
    private val storedProfiles get() = saver.stored?.sourceProfiles.orEmpty()

    fun editProfile(change: (SourceProfile) -> SourceProfile) {
        edits.edit(saver.shown?.activeProfile ?: return, change)
    }

    fun addSource(name: String) {
        addedSources = addedSources + name
    }

    val canUndoReset: Boolean get() = edits.canUndoReset
    fun resetProfile() { edits.reset(saver.shown?.activeProfile ?: return) }
    fun undoReset() { edits.undoReset(saver.shown?.activeProfile ?: return) }

    fun discardProfile() {
        if (savingProfile) return
        edits.discard()
        addedSources = emptySet()
    }

    private val pluginPrefs = mutableMapOf<String, PluginPrefs>()
    /** The settings of plugin [p]. Every visit to its page gets the same, so a change still being saved isn't lost. */
    internal fun pluginPrefs(p: PluginDto) = pluginPrefs.getOrPut(p.id) { PluginPrefs(p, api, viewModelScope, ::tell) }

    fun saveProfile() {
        val apply = edits.send() ?: return
        val name = draft?.name
        viewModelScope.launch {
            val saved = trySave {
                saver.savePart("source_profiles", api::settings, { json.encodeToJsonElement(it.sourceProfiles) }) {
                    it.copy(sourceProfiles = apply(it.sourceProfiles))
                }
            }
            edits.finish(saved, storedProfiles)
            if (saved) {
                addedSources = emptySet()
                tell("$name saved")
            }
        }
    }
}
