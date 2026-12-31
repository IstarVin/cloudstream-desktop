package desktop.cast

import desktop.api.CastFrame
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.api.NotFound
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import desktop.player.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The devices connected for casting, and the go-between for them: a controller's play and commands go to the target's
 * socket, and each receiver's state goes to every socket. The server's mpv is one more device, [MPV_ID], driven directly.
 */
class DeviceHub(private val scope: CoroutineScope, private val mpv: LocalPlayer?) {
    /** A player in the server process (mpv), so it needs no socket. */
    interface LocalPlayer {
        val name: String
        val available: Boolean
        val state: StateFlow<PlayerState>
        suspend fun play(req: PlayRequest)
        suspend fun command(cmd: String, body: PlayerCommand)
    }

    /** One device's socket. What the server sends it comes out of [outgoing]. */
    class Session internal constructor(@Volatile var info: DeviceInfo, internal val authKey: String? = null) {
        /**
         * The NSFW provider the last cast to this device came from, which the device may then load even with NSFW off:
         * the sender, who had NSFW on, chose to play it here. Requests made with [authKey] get it.
         */
        @Volatile internal var nsfwGrant: String? = null

        // Dropping the oldest keeps a stalled socket from holding the server up; states are resent often anyway.
        private val channel = Channel<CastFrame>(256, BufferOverflow.DROP_OLDEST)
        val outgoing: ReceiveChannel<CastFrame> get() = channel
        internal fun send(frame: CastFrame) { channel.trySend(frame) }
        internal fun close() { channel.close() }
    }

    private val log = LoggerFactory.getLogger(DeviceHub::class.java)
    private val sessions = ConcurrentHashMap<String, Session>()
    private val states = ConcurrentHashMap<String, PlayerState>()
    /** Target device id → the controller that picked it. One controller per target, and one target per controller. */
    private val claims = HashMap<String, String>()
    private val _devices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val devices: StateFlow<List<DeviceInfo>> = _devices

    init {
        refresh()
        if (mpv != null) scope.launch {
            var sent: PlayerState? = null
            var sentAt = TimeSource.Monotonic.markNow()
            // Throttled like /api/player/events: the StateFlow keeps only the latest value while this waits.
            mpv.state.collect { st ->
                states[MPV_ID] = st
                if (sent?.let { onlyPlayedOn(it, st, sentAt.elapsedNow()) } == true) {
                    delay(TICK)
                    // A newer state decides again. Without one this is where the player stopped, and it has to be told.
                    if (mpv.state.value !== st) return@collect
                }
                sent = st
                sentAt = TimeSource.Monotonic.markNow()
                broadcast(CastFrame.State(st, MPV_ID))
                delay(TICK)
            }
        }
    }

    /** Registers a device that said hello. A device reconnecting under the same id replaces its old socket. */
    /** [authKey] is the sign-in the device connected with, so its HTTP requests can be matched to its cast grant. */
    fun connect(hello: CastFrame.Hello, authKey: String? = null): Session {
        require(hello.id.isNotBlank() && hello.id != MPV_ID) { "Invalid device id" }
        val session = Session(hello.info(), authKey)
        sessions.put(hello.id, session)?.close()
        log.debug("Cast device connected: {} ({})", hello.name, hello.kind)
        session.send(CastFrame.Devices(listed()))
        states.forEach { (id, st) -> if (id != hello.id) session.send(CastFrame.State(st, id)) }
        refresh()
        return session
    }

    /** A frame from [session]'s device. */
    fun receive(session: Session, frame: CastFrame) {
        val id = session.info.id
        if (sessions[id] !== session) return // replaced by a newer socket
        when (frame) {
            is CastFrame.Hello -> if (frame.id == id) {
                session.info = frame.info()
                if (!session.info.receiver) synchronized(claims) { claims.remove(id) }
                refresh()
            }
            is CastFrame.Claim -> {
                if (!claim(id, frame.device)) session.send(CastFrame.Devices(listed())) // refused: show the truth
                refresh()
            }
            is CastFrame.State -> {
                states[id] = frame.state
                broadcast(CastFrame.State(frame.state, id), except = id)
            }
            else -> log.debug("Ignoring {} from {}", frame::class.simpleName, id)
        }
    }

    fun disconnect(session: Session) {
        val id = session.info.id
        if (!sessions.remove(id, session)) return
        session.close()
        states.remove(id)
        // Its own pick ends with it, and so does anyone's pick of it.
        synchronized(claims) { claims.entries.removeIf { it.key == id || it.value == id } }
        log.debug("Cast device disconnected: {}", session.info.name)
        refresh()
    }

    fun state(device: String): PlayerState {
        if (device == MPV_ID) return mpvOrThrow().state.value
        target(device)
        return states[device] ?: PlayerState()
    }

    /**
     * Gives [controller] the pick of [device], or releases its pick when [device] is null. A device already picked by
     * another connected controller is refused (false), and a controller holds one pick at a time.
     */
    fun claim(controller: String, device: String?): Boolean = synchronized(claims) {
        if (device == null) return@synchronized claims.values.removeAll { it == controller }.let { true }
        val free = claims[device].let { it == null || it == controller || !sessions.containsKey(it) }
        val pickable = device != controller && (device == MPV_ID && mpv?.available == true ||
            sessions[device]?.info?.receiver == true)
        if (!free || !pickable) return@synchronized false
        claims.values.removeAll { it == controller }
        claims[device] = controller
        true
    }

    /** [nsfw]: the title is NSFW and the caller may see it, so the receiving device is granted its provider. */
    suspend fun play(device: String, req: PlayRequest, from: String? = null, nsfw: Boolean = false) {
        if (from != null) synchronized(claims) {
            val holder = claims[device]
            require(holder == null || holder == from || !sessions.containsKey(holder)) { "That device is being used by another device" }
        }
        if (device == MPV_ID) return mpvOrThrow().play(req)
        val target = target(device)
        target.nsfwGrant = if (nsfw) req.provider else null
        target.send(CastFrame.Play(req, from))
    }

    /** Whether a device connected with [authKey] was cast a title from the NSFW [provider] (see [Session.nsfwGrant]). */
    fun nsfwGranted(authKey: String?, provider: String): Boolean =
        sessions.values.any { it.authKey == authKey && it.nsfwGrant == provider }

    suspend fun command(device: String, cmd: String, body: PlayerCommand) {
        if (device == MPV_ID) return mpvOrThrow().command(cmd, body)
        target(device).send(CastFrame.Command(cmd, body))
    }

    private fun target(device: String): Session {
        val s = sessions[device] ?: throw NotFound("That device isn't connected")
        require(s.info.receiver) { "${s.info.name} doesn't accept casts" }
        return s
    }

    private fun mpvOrThrow(): LocalPlayer = mpv?.takeIf { it.available } ?: throw NotFound("mpv isn't available on the server")

    private fun listed(): List<DeviceInfo> {
        val held = synchronized(claims) { claims.toMap() }.filterValues { sessions.containsKey(it) }
        val local = mpv?.takeIf { it.available }?.let { DeviceInfo(MPV_ID, it.name, DeviceKind.MPV, receiver = true, controller = held[MPV_ID]) }
        return listOfNotNull(local) + sessions.values.map { it.info.copy(controller = held[it.info.id]) }.sortedBy { it.name.lowercase() }
    }

    private fun refresh() {
        val list = listed()
        if (list == _devices.value) return
        _devices.value = list
        broadcast(CastFrame.Devices(list))
    }

    private fun broadcast(frame: CastFrame, except: String? = null) {
        sessions.forEach { (id, s) -> if (id != except) s.send(frame) }
    }

    private fun CastFrame.Hello.info() = DeviceInfo(id, name.trim().ifEmpty { "Unnamed device" }.take(60), kind, receiver)

    companion object {
        const val MPV_ID = "mpv"
        private val TICK = 250.milliseconds
        /** Just under four ticks, so the fourth is not missed by a hair. */
        private val POSITION_EVERY = 950.milliseconds

        /**
         * Whether [now] says nothing [sent] didn't, [since] ago: the video has only played on at its speed. Every state
         * carries the title, the link and all tracks to every device, so such ones go out once a second. A seek, a
         * pause and any other change still go out at the next tick.
         */
        internal fun onlyPlayedOn(sent: PlayerState, now: PlayerState, since: Duration): Boolean {
            if (since >= POSITION_EVERY || now.paused || now.copy(position = sent.position) != sent) return false
            val expected = sent.position + since.inWholeMilliseconds / 1000.0 * sent.speed
            return now.position >= sent.position && now.position <= expected + 0.5
        }
    }
}
