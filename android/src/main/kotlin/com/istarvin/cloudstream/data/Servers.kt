package com.istarvin.cloudstream.data

import desktop.api.PlayerCommand
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** A server this device has signed in to. The [token] is blank when it could not be read back; it then needs a new sign-in. */
@Serializable
data class SavedServer(val baseUrl: String, val token: String, val name: String = "") {
    val config: ServerConfig get() = ServerConfig(baseUrl, token)
    val onDevice: Boolean get() = config.onDevice
    /** Keeps `https://`, so a server's LAN and public addresses stay easy to tell apart. */
    val address: String get() = if (onDevice) "Runs in this app" else baseUrl.removePrefix("http://")
    val label: String get() = if (onDevice) "This device" else name.ifBlank { address }
}

/** The list always ends with the server in the app, which needs no sign-in and can't be removed. */
internal fun List<SavedServer>.withThisDevice(): List<SavedServer> = filterNot { it.onDevice } + SavedServer(ServerConfig.THIS_DEVICE, "")

/** Adds [config], or renews the session of the entry with the same address, keeping its place and name. */
fun List<SavedServer>.with(config: ServerConfig): List<SavedServer> =
    if (any { it.baseUrl == config.baseUrl }) map { if (it.baseUrl == config.baseUrl) it.copy(token = config.token) else it }
    else this + SavedServer(config.baseUrl, config.token)

enum class ServerState { Online, SignedOut, Unreachable }

/** The servers this device can use, the one in the app last, and moving the app between them. One is in use at a time: [Api.server]. */
class Servers(
    private val api: Api,
    private val prefs: Prefs,
    private val cast: Cast,
    private val downloads: Downloads,
    private val scope: CoroutineScope,
    initial: List<SavedServer>,
    private val thisDevice: ThisDevice? = null,
    awayFrom: String? = null,
    private val setups: Setups? = null,
) {
    private val _list = MutableStateFlow(initial.withThisDevice())
    val list: StateFlow<List<SavedServer>> = _list

    private val _awayFrom = MutableStateFlow(awayFrom)
    /** The desktop the app left for "This device" because it couldn't be reached. Its return is worth telling; that of one left on purpose isn't. */
    val awayFrom: StateFlow<String?> = _awayFrom

    /** Uses [config]'s server from now on, saving it if it is new. */
    fun use(config: ServerConfig) {
        val left = api.server
        if (config.baseUrl != left?.baseUrl) closePlayer()
        // First, so that the requests that follow find it starting.
        thisDevice?.use(config.onDevice)
        api.server = config
        if (!config.onDevice) stayAway()
        else if (left != null && !left.onDevice) scope.launch {
            if (check(SavedServer(left.baseUrl, left.token)) == ServerState.Unreachable && api.onDevice) setAwayFrom(left.baseUrl)
        }
        _list.update { it.with(config).withThisDevice() }
        save()
        // Both hold a connection to the server that was in use.
        downloads.retry()
        cast.reconnect()
        setups?.check()
        // Learns the server's name, for the lists it shows in.
        _list.value.firstOrNull { it.baseUrl == config.baseUrl }?.let { scope.launch { check(it) } }
    }

    /** Signs out of [config]'s server and drops it from the list. Signing out is best effort: it may be gone for good. */
    fun forget(config: ServerConfig) {
        if (config.onDevice) return
        if (config.token.isNotEmpty()) scope.launch { runCatching { Api(config).logout() } }
        _list.update { all -> all.filterNot { it.baseUrl == config.baseUrl } }
        if (api.server?.baseUrl == config.baseUrl) {
            closePlayer()
            api.server = null
            cast.stop()
        }
        if (_awayFrom.value == config.baseUrl) stayAway()
        setups?.forget(config.baseUrl)
        save()
    }

    /** Waits for the desktop in [awayFrom] to answer again, and still know this device. */
    suspend fun awaitReturn(): SavedServer? {
        while (true) {
            val server = _list.value.firstOrNull { it.baseUrl == _awayFrom.value } ?: return null
            if (check(server) == ServerState.Online) return server
            delay(RETURN_CHECK_MS)
        }
    }

    /** Stops looking out for the desktop in [awayFrom]. */
    fun stayAway() { if (_awayFrom.value != null) setAwayFrom(null) }

    private fun setAwayFrom(server: String?) {
        _awayFrom.value = server
        scope.launch { prefs.setAwayFrom(server) }
    }

    /** Asks a server whether it's up and still knows this device; also learns the name it goes by. */
    suspend fun check(server: SavedServer): ServerState = if (server.onDevice) ServerState.Online else try {
        val status = api.authStatus(server.config)
        if (status.serverName.isNotBlank() && status.serverName != server.name) {
            _list.update { all -> all.map { if (it.baseUrl == server.baseUrl) it.copy(name = status.serverName) else it } }
            save()
        }
        if (status.authed) ServerState.Online else ServerState.SignedOut
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        ServerState.Unreachable
    }

    /** A video still open (in picture-in-picture, say) streams from the server being left. */
    private fun closePlayer() { cast.receiverPlayer?.castCommand("stop", PlayerCommand()) }

    private fun save() {
        val active = api.server
        val all = _list.value
        scope.launch { prefs.setServers(active, all) }
    }

    private companion object {
        const val RETURN_CHECK_MS = 60_000L
    }
}
