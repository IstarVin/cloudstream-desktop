package com.istarvin.cloudstream.data

import desktop.api.CastFrame
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** The player screen while it's open: plays what other devices cast here, obeys their commands, and reports back. */
interface CastReceiver {
    /** Whether it can play now. One that is off the screen and may not play on there has to be brought back first. */
    val castReady: Boolean
    fun castState(): PlayerState
    fun castPlay(req: PlayRequest)
    fun castCommand(cmd: String, body: PlayerCommand)
}

/**
 * A drag along the remote's progress bar, so the other player follows the finger. One request at a time, always for the
 * newest point, so a slow network skips points instead of falling behind. [send] returns once the player has been told.
 */
class RemoteScrub(private val scope: CoroutineScope, private val send: suspend (PlayerCommand) -> Unit) {
    private var target: Double? = null
    private var pump: Job? = null

    fun move(to: Double, duration: Double) {
        // Short of the very end, which would start the next episode under the finger.
        target = to.coerceIn(0.0, (duration - 1).coerceAtLeast(0.0))
        if (pump?.isActive == true) return
        pump = scope.launch {
            var sent: Double? = null
            var rested = 0L
            while (true) {
                val point = target ?: break
                // A resting finger says so now and then: see [PlayerCommand].
                if (point != sent || rested >= KEEPALIVE_MS) {
                    send(PlayerCommand(seconds = point, type = PlayerCommand.SCRUB))
                    sent = point
                    rested = 0
                }
                delay(STEP_MS)
                rested += STEP_MS
            }
        }
    }

    /** The finger lifted at [to]. */
    fun end(to: Double) {
        stop()
        scope.launch { send(PlayerCommand(seconds = to)) }
    }

    /** Lets go without saying where; the player carries on by itself. */
    fun stop() {
        target = null
    }

    private companion object {
        const val STEP_MS = 100L
        const val KEEPALIVE_MS = 1000L
    }
}

/** Where this device plays: here, or another device on the casting socket ("mpv" is the desktop's). Pure, for tests. */
object PlayTargets {
    const val HERE = "here"

    data class Option(val id: String, val label: String, val kind: DeviceKind?, val busy: Boolean)

    /** Whether a device other than [self] has picked [id] as its player. */
    fun takenByOther(devices: List<DeviceInfo>, self: String, id: String): Boolean {
        val c = devices.firstOrNull { it.id == id }?.controller
        return c != null && c != self
    }

    /** The player the next play uses: here when the picked device is away, refuses casts, or another device has it. */
    fun effective(saved: String?, devices: List<DeviceInfo>, self: String): String {
        val t = saved ?: HERE
        if (t == HERE) return HERE
        val d = devices.firstOrNull { it.id == t } ?: return HERE
        return if (d.id == self || !d.receiver || takenByOther(devices, self, t)) HERE else t
    }

    /** Here first, then the devices that take casts (the server lists mpv first). A busy one can't be picked. */
    fun options(devices: List<DeviceInfo>, self: String, hereLabel: String): List<Option> =
        listOf(Option(HERE, hereLabel, null, busy = false)) +
            devices.filter { it.id != self && it.receiver }.map { Option(it.id, it.name, it.kind, takenByOther(devices, self, it.id)) }

    /** The device whose player this one controls: the one the server lists as picked by [self]. */
    fun controlled(devices: List<DeviceInfo>, self: String): DeviceInfo? = devices.firstOrNull { it.id != self && it.controller == self }

    /** A player state worth showing in the now-playing bar. */
    fun active(state: PlayerState?): Boolean = state != null && (state.status != "idle" || state.title != null)

    /** Nothing plays any more, though the last title is still named: mpv after a film's end. */
    fun over(state: PlayerState): Boolean = state.status == "idle"
}

/**
 * This device on the desktop's casting socket (`/api/cast`), as the web UI does it: it lists the other devices and their
 * players, takes casts to play here (when allowed), reports this player's state, and keeps the server's claim in step
 * with the device picked to play on. Connected only while the app is on screen, since Android won't open the player
 * from the background.
 */
class Cast(
    private val api: Api,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    val kind: DeviceKind,
    initial: Prefs.CastPrefs,
    private val defaultName: String,
    private val timing: Timing = Timing(),
) {
    /** How long things take, shorter in tests. */
    data class Timing(
        /** Between tries to reach the server, from the first to the longest. */
        val retry: ClosedRange<Duration> = 1.5.seconds..15.seconds,
        /** A connection that lasted this long starts [retry] over. */
        val steady: Duration = 10.seconds,
        /** Without the server for this long, the other devices count as gone. */
        val gone: Duration = 60.seconds,
        /** Between positions of this player while no device controls it. */
        val unwatched: Duration = 5.seconds,
    )

    val id: String = initial.id

    private val _name = MutableStateFlow(initial.name ?: defaultName)
    val name: StateFlow<String> = _name
    private val _receiver = MutableStateFlow(initial.receiver)
    /** Whether other devices may play here. */
    val receiver: StateFlow<Boolean> = _receiver
    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected
    private val _devices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val devices: StateFlow<List<DeviceInfo>> = _devices
    private val _states = MutableStateFlow<Map<String, PlayerState>>(emptyMap())
    /** The latest state of every other device's player, by device id. */
    val states: StateFlow<Map<String, PlayerState>> = _states
    private val _saved = MutableStateFlow(initial.playTarget)
    /** The picked player; null until one is picked, which means here. */
    val saved: StateFlow<String?> = _saved

    /** The open player screen, if any. */
    var receiverPlayer: CastReceiver? = null
    /** Opens the player screen, or brings it back, for a cast that arrived while there is none to play it. */
    var onPlay: ((PlayRequest) -> Unit)? = null
    /** The player other devices see and control. */
    private val shownPlayer get() = receiverPlayer?.takeIf { it.castReady }

    private var socket: WebSocket? = null
    private var running = false
    private var retry: Job? = null
    private var reporter: Job? = null
    private var lastSent: PlayerState? = null
    private var sentAt = TimeSource.Monotonic.markNow()
    /** The wait before the next try to connect. */
    private var wait = timing.retry.start
    private var openedAt: TimeSource.Monotonic.ValueTimeMark? = null
    /** Lets go of the other devices once the server has been away too long. */
    private var letGo: Job? = null

    val hereLabel: String get() = if (kind == DeviceKind.TV) "This TV" else "This device"

    /** The player the next play uses ([PlayTargets.HERE] or a device id). */
    fun effective(): String = PlayTargets.effective(_saved.value, _devices.value, id)

    fun device(id: String?): DeviceInfo? = id?.let { d -> _devices.value.firstOrNull { it.id == d } }

    fun start() {
        if (running) {
            // Up all along for a remote session, but without the server: somebody is looking again, so don't sit out the wait.
            if (retry?.isActive == true) {
                retry?.cancel()
                wait = timing.retry.start
                connect()
            }
            return
        }
        running = true
        wait = timing.retry.start
        connect()
        reporter = scope.launch {
            while (isActive) {
                report()
                delay(500)
            }
        }
    }

    fun stop() {
        running = false
        retry?.cancel()
        letGo?.cancel()
        reporter?.cancel()
        socket?.close(1000, null)
        socket = null
        openedAt = null
        _connected.value = false
        _devices.value = emptyList()
        _states.value = emptyMap()
    }

    /** After pairing with a (different) desktop. */
    fun reconnect() {
        stop()
        start()
    }

    fun rename(name: String) {
        val trimmed = name.trim().take(60)
        _name.value = trimmed.ifEmpty { defaultName }
        scope.launch { prefs.setCastName(trimmed.ifEmpty { null }) }
        send(hello())
    }

    fun setReceiver(on: Boolean) {
        _receiver.value = on
        scope.launch { prefs.setCastReceiver(on) }
        send(hello())
        lastSent = null
    }

    /** Picks where to play; claims that device on the server so no other device can pick it too. */
    fun select(target: String) {
        if (target != PlayTargets.HERE && PlayTargets.takenByOther(_devices.value, id, target)) return
        _saved.value = target
        send(CastFrame.Claim(target.takeUnless { it == PlayTargets.HERE }))
        scope.launch { prefs.setPlayTarget(target) }
    }

    private fun hello() = CastFrame.Hello(id, _name.value, kind, _receiver.value)

    private fun send(frame: CastFrame) {
        socket?.send(json.encodeToString<CastFrame>(frame))
    }

    private fun connect() {
        if (!running || api.server == null || api.onDevice) return
        val ws = runCatching { api.castSocket(Listener()) }.getOrElse { dropped(); return }
        socket = ws
        // Queued until the socket opens; the server wants hello first.
        send(hello())
    }

    /**
     * The socket closed; tries again, less and less often, unless the desktop refused the token (the app asks to pair
     * again). A short break leaves the other devices as they were. After a long one they are gone, which also ends a
     * remote session, and with it the tries while the app is hidden.
     */
    private fun dropped(again: Boolean = true) {
        socket = null
        _connected.value = false
        // As for the downloads' stream: one that drops right after opening doesn't start the waits over.
        if (openedAt?.let { it.elapsedNow() >= timing.steady } == true) wait = timing.retry.start
        openedAt = null
        if (letGo?.isActive != true) letGo = scope.launch {
            delay(timing.gone)
            _devices.value = emptyList()
            _states.value = emptyMap()
        }
        retry?.cancel()
        if (running && again) {
            val pause = wait
            wait = (wait * 2).coerceAtMost(timing.retry.endInclusive)
            retry = scope.launch {
                delay(pause)
                if (running && socket == null) connect()
            }
        }
    }

    private inner class Listener : WebSocketListener() {
        /** Socket callbacks run on OkHttp's threads; state changes on the main one, for the socket still current. */
        private fun main(ws: WebSocket, block: () -> Unit) {
            scope.launch { if (ws === socket) block() }
        }

        override fun onOpen(webSocket: WebSocket, response: Response) = main(webSocket) {
            _connected.value = true
            openedAt = TimeSource.Monotonic.markNow()
            letGo?.cancel()
            // The server forgets a device's state when it drops; send it again.
            lastSent = null
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { json.decodeFromString<CastFrame>(text) }.getOrNull() ?: return
            main(webSocket) { onFrame(frame) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = main(webSocket) { dropped() }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = main(webSocket) { dropped(again = response?.code != 401) }
    }

    private fun onFrame(f: CastFrame) {
        when (f) {
            is CastFrame.Devices -> {
                _devices.value = f.devices
                val ids = f.devices.mapTo(HashSet()) { it.id }
                _states.update { s -> s.filterKeys { it in ids } }
                reconcile()
                // A device that just picked this one gets the position now, not at the next slow turn.
                if (watched) report()
            }
            is CastFrame.State -> {
                val from = f.device
                if (from != null && from != id) _states.update { it + (from to f.state) }
            }
            is CastFrame.Play -> if (_receiver.value) {
                val player = shownPlayer
                if (player != null) player.castPlay(f.request) else onPlay?.invoke(f.request)
            }
            is CastFrame.Command -> if (_receiver.value) shownPlayer?.castCommand(f.cmd, f.body)
            else -> {}
        }
    }

    /**
     * Keeps the pick and the server's claim in step whenever the device list changes: claims the picked device when
     * it's free, and goes back to playing here when it has gone or another device has it.
     */
    private fun reconcile() {
        val t = _saved.value
        val devices = _devices.value
        if (t == null || t == PlayTargets.HERE) {
            if (devices.any { it.controller == id }) send(CastFrame.Claim(null))
            return
        }
        val d = devices.firstOrNull { it.id == t }
        if (d == null || !d.receiver || (d.controller != null && d.controller != id)) select(PlayTargets.HERE)
        else if (d.controller == null) send(CastFrame.Claim(t))
    }

    /** Whether another device controls this player. The others show nothing of it until they pick it. */
    private val watched get() = device(id)?.controller != null

    /**
     * Sends this player's state when it changed. While playing, the position alone changes it about twice a second; that
     * goes out only now and then unless somebody watches, so it doesn't keep the radio of every device here awake.
     */
    private fun report() {
        if (!_receiver.value || socket == null) return
        val state = shownPlayer?.castState() ?: PlayerState(paused = true)
        val last = lastSent
        if (state == last) return
        if (last != null && !watched && sentAt.elapsedNow() < timing.unwatched && state.copy(position = last.position) == last) return
        lastSent = state
        sentAt = TimeSource.Monotonic.markNow()
        send(CastFrame.State(state))
    }
}
