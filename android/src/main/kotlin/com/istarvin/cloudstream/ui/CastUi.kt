package com.istarvin.cloudstream.ui

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import coil3.compose.AsyncImage
import desktop.api.DeviceInfo
import desktop.api.DeviceKind
import desktop.api.PlayRequest
import desktop.api.PlayerCommand
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayTargets
import com.istarvin.cloudstream.data.RemoteScrub
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.error
import com.istarvin.cloudstream.data.link
import com.istarvin.cloudstream.data.subtitle
import com.istarvin.cloudstream.player.HeldSpeed
import com.istarvin.cloudstream.player.PlayerActivity
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.capFontScale
import com.istarvin.cloudstream.player.holdGesture
import com.istarvin.cloudstream.player.recordText
import com.istarvin.cloudstream.player.trackName
import desktop.links.LinkRanking
import desktop.player.PlayerState
import desktop.player.Track
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The icon for a kind of player; null is this device. */
fun deviceIcon(kind: DeviceKind?, self: DeviceKind): ImageVector = when (kind ?: self) {
    DeviceKind.MPV -> Lucide.MonitorPlay
    DeviceKind.WEB -> Lucide.Monitor
    DeviceKind.TV -> Lucide.Tv
    DeviceKind.PHONE -> Lucide.Smartphone
}

/**
 * Where Play plays, like the web UI's cast button: this device until another is picked, and it stays picked. Shown only
 * when another device takes casts; not on TV, which is a player rather than a remote, nor on the app's own server.
 */
@Composable
fun CastButton(modifier: Modifier = Modifier, overImage: Boolean = false) {
    if (LocalTv.current || LocalOnDevice.current) return
    val cast = LocalContext.current.app.cast
    val devices by cast.devices.collectAsState()
    val saved by cast.saved.collectAsState()
    val connected by cast.connected.collectAsState()
    val options = PlayTargets.options(devices, cast.id, cast.hereLabel)
    if (options.size < 2) return
    val effective = PlayTargets.effective(saved, devices, cast.id)
    val label = options.firstOrNull { it.id == effective }?.label ?: cast.hereLabel
    val remote = effective != PlayTargets.HERE
    var open by rememberSaveable { mutableStateOf(false) }
    val icon = if (remote) Lucide.Cast else Lucide.Cast
    if (overImage) FilledTonalIconButton(
        onClick = { open = true },
        modifier = modifier.padding(8.dp),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = if (remote) Palette.accent else Palette.scrim, contentColor = if (remote) Palette.accentInk else Palette.onImage),
    ) { Icon(icon, "Play on: $label") }
    // Filled while another device plays: a white icon alone looks the same as one at rest.
    else IconButton(
        onClick = { open = true }, modifier = modifier.tvFocusIndicator(),
        colors = if (remote) IconButtonDefaults.iconButtonColors(containerColor = Palette.accent, contentColor = Palette.accentInk) else IconButtonDefaults.iconButtonColors(),
    ) { Icon(icon, "Play on: $label") }
    if (open) PlayOnSheet(options, effective, connected, cast.kind, onPick = { cast.select(it); open = false }, onDismiss = { open = false })
}

@Composable
fun PlayOnSheet(
    options: List<PlayTargets.Option>,
    selected: String,
    connected: Boolean,
    self: DeviceKind,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit,
    title: String = "Play on",
) {
    AdaptiveSheet(onDismiss) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        options.forEach { o ->
            val on = o.id == selected
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp).clip(SheetRowShape).tvFocusIndicator(SheetRowShape)
                    .background(if (on) ChosenFill else Color.Transparent)
                    .selectable(on, enabled = !o.busy, role = Role.RadioButton) { onPick(o.id) }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val color = when { on -> Palette.accent; o.busy -> Palette.muted; else -> Palette.text }
                Icon(deviceIcon(o.kind, self), null, tint = color)
                Text(o.label, Modifier.weight(1f), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (o.busy) Text("In use", style = MaterialTheme.typography.labelSmall, color = Palette.muted)
                if (on) Icon(Lucide.Check, null, Modifier.size(20.dp), tint = Palette.accent)
            }
        }
        val note = when {
            !connected -> "Reconnecting to your other devices…"
            options.size < 2 -> "Other devices show up here once they're open and allow casting."
            options.any { it.busy } -> "Devices in use are playing for another device."
            else -> null
        }
        note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
        Spacer(Modifier.navigationBarsPadding().height(16.dp))
    }
}

/** In the player: moves the episode, at its link, subtitles and position, to another device, then closes. */
@Composable
fun MoveToDeviceButton(vm: PlayerViewModel, onMoved: () -> Unit, onInteract: () -> Unit) {
    // The player is an activity of its own, so the server is asked and not LocalOnDevice.
    if (LocalTv.current || LocalContext.current.app.api.onDevice) return
    val context = LocalContext.current
    val cast = context.app.cast
    val devices by cast.devices.collectAsState()
    val connected by cast.connected.collectAsState()
    val options = PlayTargets.options(devices, cast.id, cast.hereLabel)
    if (options.size < 2) return
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { onInteract(); open = true }, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.Cast, "Play on another device", tint = Color.White) }
    if (open) PlayOnSheet(options, PlayTargets.HERE, connected, cast.kind, title = "Continue on", onDismiss = { open = false }, onPick = { target ->
        open = false
        if (target == PlayTargets.HERE) return@PlayOnSheet
        val req = vm.handoff() ?: return@PlayOnSheet
        scope.launch {
            try {
                context.app.api.castPlay(target, req, cast.id)
                cast.select(target)
                vm.pause()
                onMoved()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(context, "Couldn't play on ${cast.device(target)?.name ?: "that device"}: ${e.userMessage()}", Toast.LENGTH_LONG).show()
            }
        }
    })
}

private fun skipLabel(s: PlayerState): String? = s.skip?.let { "Skip " + when (it.type) { "op" -> "opening"; "ed" -> "ending"; "recap" -> "recap"; else -> it.type } }

/** The bar above the tabs while this device controls another's player; tapping it opens the remote. */
@Composable
fun NowPlayingBar(modifier: Modifier = Modifier, onTitle: (String, String) -> Unit) {
    if (LocalOnDevice.current) return
    val context = LocalContext.current
    val cast = context.app.cast
    val devices by cast.devices.collectAsState()
    val states by cast.states.collectAsState()
    val device = PlayTargets.controlled(devices, cast.id) ?: return
    val s = states[device.id]?.takeIf(PlayTargets::active) ?: return
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    // One after another: a speed's release must not overtake its hold.
    val ordered = remember { Mutex() }
    val send: suspend (String, PlayerCommand) -> Unit = { cmd, body ->
        try {
            ordered.withLock { context.app.api.castCommand(device.id, cmd, body) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not for each point of a drag: the seek that ends it says so.
            if (body.type != PlayerCommand.SCRUB) Toast.makeText(context, "Couldn't reach ${device.name}: ${e.userMessage()}", Toast.LENGTH_SHORT).show()
        }
    }
    val command: (String, PlayerCommand) -> Unit = { cmd, body -> scope.launch { send(cmd, body) } }
    val remoteScrub = remember(device.id) { RemoteScrub(scope) { send("seek", it) } }
    val busy = s.status == "resolving"
    Surface(
        onClick = { expanded = true },
        color = Palette.surface2,
        contentColor = Palette.text,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp).tvFocusIndicator(RoundedCornerShape(14.dp)),
    ) {
        Box {
            Row(Modifier.heightIn(min = 64.dp).padding(start = 8.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (s.poster != null) AsyncImage(imageRequest(s.poster), null, Modifier.size(40.dp, 52.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(s.title.orEmpty(), fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val sub = if (busy || s.status == "error") s.message ?: "Loading…"
                    else listOfNotNull(device.name.takeIf { device.kind != DeviceKind.MPV }, s.episodeLabel, "${formatTime(s.position)} / ${formatTime(s.duration)}").joinToString(" · ")
                    Text(sub, style = MaterialTheme.typography.bodySmall, color = if (s.status == "error") Palette.danger else Palette.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                skipLabel(s)?.let { TextButton(onClick = { command("skip", PlayerCommand()) }) { Text(it) } }
                IconButton(onClick = { command("toggle", PlayerCommand()) }, enabled = !busy) {
                    Icon(if (s.paused) Lucide.PlayFilled else Lucide.PauseFilled, if (s.paused) "Play" else "Pause")
                }
                if (s.hasNext) IconButton(onClick = { command("next", PlayerCommand()) }) { Icon(Lucide.SkipForward, "Next episode") }
            }
            LinearProgressIndicator(
                progress = { if (s.duration > 0) (s.position / s.duration).toFloat().coerceIn(0f, 1f) else 0f },
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(3.dp),
                drawStopIndicator = {},
            )
        }
    }
    if (expanded) RemoteSheet(device, s, command, remoteScrub, onTitle = { p, u -> expanded = false; onTitle(p, u) }, onDismiss = { expanded = false })
}

/** The full remote for the device this one plays on: what the web UI's now-playing remote offers. */
@Composable
private fun RemoteSheet(device: DeviceInfo, s: PlayerState, command: (String, PlayerCommand) -> Unit, remoteScrub: RemoteScrub, onTitle: (String, String) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val cast = context.app.cast
    val isMpv = device.kind == DeviceKind.MPV
    val busy = s.status == "resolving"
    var sources by remember { mutableStateOf(false) }

    // Holding the poster holds the other player's speed, as holding the video does where it plays.
    val haptics = LocalHapticFeedback.current
    val holdSpeed = context.app.prefs.player.collectAsState(PlayerPrefs()).value.holdSpeed
    var holding by remember { mutableStateOf(false) }
    // A swipe's lock, until the other device's state says so too.
    var wanted by remember { mutableStateOf<Boolean?>(null) }
    val locked = wanted ?: s.speedLocked
    LaunchedEffect(holding, wanted) {
        if (!holding && wanted != null) {
            delay(1500)
            wanted = null
        }
    }
    val speedHold = Modifier.holdGesture(
        onStart = {
            if (!busy && (!s.paused || locked)) {
                holding = true
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                command("speed", PlayerCommand(type = "hold", value = holdSpeed.toDouble()))
            }
        },
        onSwipe = { up ->
            if (holding && up != (wanted ?: s.speedLocked)) {
                wanted = up
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                command("speed", PlayerCommand(type = if (up) "lock" else "unlock"))
            }
        },
        onEnd = {
            if (holding) {
                holding = false
                command("speed", PlayerCommand(type = "release"))
            }
        },
    )

    AdaptiveSheet(onDismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = if (LocalTv.current) 20.dp else 4.dp, bottom = 16.dp).navigationBarsPadding(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // The held speed takes the status line's place, above the finger that holds it.
            Box(Modifier.fillMaxWidth().heightIn(min = 40.dp), contentAlignment = Alignment.CenterStart) {
                if (holding || locked) Box(Modifier.align(Alignment.Center)) {
                    HeldSpeed(if (locked && s.speedLocked) s.speed.toFloat() else holdSpeed, locked, holding)
                } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val online = if (isMpv) s.mpvRunning else true
                    Box(Modifier.size(8.dp).background(if (online) Palette.accent else Palette.muted, CircleShape))
                    Text(if (isMpv) (if (s.mpvRunning) "Playing in mpv" else "mpv is closed") else "Playing on ${device.name}", style = MaterialTheme.typography.labelLarge, color = Palette.muted)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (s.poster != null) AsyncImage(imageRequest(s.poster), null, Modifier.size(72.dp, 100.dp).clip(RoundedCornerShape(8.dp)).then(speedHold), contentScale = ContentScale.Crop)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val p = s.provider
                    val u = s.url
                    Text(
                        s.title ?: "Nothing playing", style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = if (p != null && u != null) Modifier.clickable(role = Role.Button, onClickLabel = "Open title") { onTitle(p, u) } else Modifier,
                    )
                    s.episodeLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    s.link?.let { Text("${it.source} · ${it.qualityLabel}${if (it.proxied) " · proxied" else ""}", style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
                    s.message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (s.status == "error") Palette.danger else Palette.muted) }
                    s.next?.let { n ->
                        val label = n.label ?: "next episode"
                        when (n.status) {
                            "resolving" -> "Next: $label · finding links…"
                            "ready" -> "Next: $label · ${n.links} ready"
                            "failed" -> "Next: $label · no links found"
                            else -> null
                        }
                    }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Palette.muted) }
                }
            }

            var scrub by remember { mutableStateOf<Float?>(null) }
            val position = scrub ?: s.position.toFloat()
            // A bar that goes, or can't be dragged any more, ends no drag itself.
            DisposableEffect(remoteScrub, s.duration > 0) {
                onDispose {
                    remoteScrub.stop()
                    scrub = null
                }
            }
            Column {
                Slider(
                    value = position.coerceIn(0f, s.duration.toFloat().coerceAtLeast(1f)),
                    onValueChange = { scrub = it; remoteScrub.move(it.toDouble(), s.duration) },
                    onValueChangeFinished = { scrub?.let { remoteScrub.end(it.toDouble()) }; scrub = null },
                    valueRange = 0f..s.duration.toFloat().coerceAtLeast(1f),
                    enabled = s.duration > 0,
                    thumb = { Box(Modifier.size(16.dp).background(if (s.duration > 0) Palette.accent else Palette.muted, CircleShape)) },
                    track = { state -> SliderDefaults.Track(state, modifier = Modifier.height(4.dp), enabled = s.duration > 0, thumbTrackGapSize = 0.dp, drawStopIndicator = null) },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" }.tvSliderNavigation().tvFocusIndicator(),
                )
                Row {
                    Text(formatTime(position.toDouble()), style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = Palette.muted, modifier = Modifier.weight(1f))
                    Text("-" + formatTime((s.duration - position).coerceAtLeast(0.0)), style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), color = Palette.muted)
                }
            }

            skipLabel(s)?.let { label ->
                OutlinedButton(shape = MaterialTheme.shapes.control, onClick = { command("skip", PlayerCommand()) }, modifier = Modifier.fillMaxWidth().tvFocusIndicator()) {
                    Icon(Lucide.FastForward, null, Modifier.size(18.dp))
                    Text(label, Modifier.padding(start = 8.dp))
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { command("prev", PlayerCommand()) }, enabled = s.hasPrev, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.SkipBack, "Previous episode") }
                IconButton(onClick = { command("seek", PlayerCommand(seconds = -10.0, relative = true)) }, modifier = Modifier.tvFocusIndicator()) { SeekIcon(Lucide.RotateCcw, "Back 10 seconds") }
                FilledIconButton(onClick = { command("toggle", PlayerCommand()) }, enabled = !busy, modifier = Modifier.size(64.dp).tvFocusIndicator()) {
                    if (busy) CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 2.dp, color = LocalContentColor.current)
                    else Icon(if (s.paused) Lucide.PlayFilled else Lucide.PauseFilled, if (s.paused) "Play" else "Pause", Modifier.size(34.dp))
                }
                IconButton(onClick = { command("seek", PlayerCommand(seconds = 10.0, relative = true)) }, modifier = Modifier.tvFocusIndicator()) { SeekIcon(Lucide.RotateCw, "Forward 10 seconds") }
                IconButton(onClick = { command("next", PlayerCommand()) }, enabled = s.hasNext, modifier = Modifier.tvFocusIndicator()) { Icon(Lucide.SkipForward, "Next episode") }
            }

            Surface(color = SheetFill, shape = RoundedCornerShape(16.dp)) {
                Column {
                    TrackMenu("Audio", "Audio", Lucide.Volume2, s.audioTracks, offLabel = null) { command("track", PlayerCommand(type = "audio", id = it)) }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
                    TrackMenu("Subtitles", "Subtitle", Lucide.Captions, s.subTracks, offLabel = "Subtitles off") { command("track", PlayerCommand(type = "sub", id = it)) }
                }
            }

            var volume by remember { mutableStateOf<Float?>(null) }
            val maxVolume = if (isMpv) 130f else 100f
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Lucide.Volume1, null, tint = Palette.muted)
                Slider(
                    value = (volume ?: s.volume.toFloat()).coerceIn(0f, maxVolume),
                    onValueChange = { volume = it },
                    onValueChangeFinished = { volume?.let { command("volume", PlayerCommand(value = it.toDouble())) }; volume = null },
                    valueRange = 0f..maxVolume,
                    thumb = { Box(Modifier.size(16.dp).background(Palette.accent, CircleShape)) },
                    track = { state -> SliderDefaults.Track(state, modifier = Modifier.height(4.dp), thumbTrackGapSize = 0.dp, drawStopIndicator = null) },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "Volume" }.tvSliderNavigation().tvFocusIndicator(),
                )
                Text("${(volume ?: s.volume.toFloat()).toInt()}", style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), modifier = Modifier.width(32.dp))
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(shape = MaterialTheme.shapes.control, onClick = { sources = true }, enabled = s.provider != null && s.data != null, modifier = Modifier.weight(1f).tvFocusIndicator(), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp)) {
                    RemoteActionLabel(Lucide.Layers, "Sources")
                }
                val p = s.provider
                val u = s.url
                val d = s.data
                if (p != null && u != null && d != null) OutlinedButton(shape = MaterialTheme.shapes.control, onClick = {
                    // Carries on here from the same point and link, and plays here from now on.
                    command("stop", PlayerCommand())
                    cast.select(PlayTargets.HERE)
                    PlayerActivity.startCast(context, PlayRequest(p, u, d, linkId = s.link?.id, startAt = s.position.takeIf { it > 5 }))
                    onDismiss()
                }, modifier = Modifier.weight(1f).tvFocusIndicator(), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp)) {
                    RemoteActionLabel(deviceIcon(null, cast.kind), "Play here")
                }
                OutlinedButton(shape = MaterialTheme.shapes.control, onClick = { command("stop", PlayerCommand()) }, modifier = Modifier.weight(1f).tvFocusIndicator(), contentPadding = PaddingValues(horizontal = 4.dp, vertical = 12.dp)) {
                    RemoteActionLabel(Lucide.Square, "Stop")
                }
            }
        }
    }
    if (sources) {
        val p = s.provider
        val d = s.data
        if (p != null && d != null) RemoteSourcesSheet(device, p, d, s, command, onDismiss = { sources = false })
    }
}

/** The arrow with how far it goes under it, both within the button at any font size. */
@Composable
private fun SeekIcon(icon: ImageVector, description: String) {
    CompositionLocalProvider(LocalDensity provides LocalDensity.current.capFontScale(1.15f)) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, description, Modifier.size(22.dp))
            Text("10s", Modifier.clearAndSetSemantics { }, style = MaterialTheme.typography.labelSmall.copy(lineHeight = 14.sp))
        }
    }
}

@Composable
private fun RemoteActionLabel(icon: ImageVector, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, null, Modifier.size(20.dp))
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** mpv gives languages as the file has them, such as "jpn" or "fre". */
@androidx.annotation.OptIn(UnstableApi::class)
private fun trackLabel(t: Track, number: Int, kind: String): String = trackName(t.title, t.lang?.let(Util::normalizeLanguageCode), number, kind)

/** [kind] names one of the tracks where the file doesn't, as in "Subtitle 2". */
@Composable
private fun TrackMenu(label: String, kind: String, icon: ImageVector, tracks: List<Track>, offLabel: String?, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val names = tracks.mapIndexed { i, t -> trackLabel(t, i + 1, kind) }
    val current = names.getOrNull(tracks.indexOfFirst { it.selected }) ?: offLabel ?: "None"
    Box {
        Surface(
            onClick = { open = true }, enabled = tracks.isNotEmpty() || offLabel != null,
            color = Color.Transparent,
            modifier = Modifier.fillMaxWidth().tvFocusIndicator(),
        ) {
            Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(icon, null, Modifier.size(18.dp), tint = Palette.muted)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(label, style = MaterialTheme.typography.labelMedium, color = Palette.muted)
                    Text(current, style = MaterialTheme.typography.bodyMedium, color = Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Icon(Lucide.ChevronDown, null, Modifier.size(18.dp), tint = Palette.muted)
            }
        }
        AppMenu(open, onDismissRequest = { open = false }) {
            if (offLabel != null) AppMenuItem(offLabel, onClick = { open = false; onPick("no") })
            tracks.forEachIndexed { i, t ->
                AppMenuItem(names[i], onClick = { open = false; onPick(t.id.toString()) }, selected = true.takeIf { t.selected })
            }
        }
    }
}

/** The episode's links and subtitles, streamed as the desktop finds them; picking one switches the remote player to it. */
@Composable
private fun RemoteSourcesSheet(device: DeviceInfo, provider: String, data: String, s: PlayerState, command: (String, PlayerCommand) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val api = context.app.api
    val found = rememberLinkList(provider, data)
    val links = found.links
    val subtitles = found.subtitles
    val done = found.done
    val error = found.error
    val scope = rememberCoroutineScope()
    val saver = remember { SettingsSaver(api::updateSettings) }
    val profiles = remember { ProfileEditor(saver, api::settings, scope, { Toast.makeText(context, it, Toast.LENGTH_LONG).show() }) }
    LaunchedEffect(provider, data) { runCatching { saver.load(api::settings) }; profiles.rebase() }
    val profile = (saver.shown ?: ServerSettings()).activeProfile
    val ranked = links.filter { it.playable }.sortedWith(LinkRanking.comparator(profile))
    AdaptiveSheet(onDismiss) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = if (LocalTv.current) 16.dp else 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Sources", style = MaterialTheme.typography.titleLarge)
                Text(
                    listOfNotNull(s.episodeLabel ?: s.title, "on ${device.name}").joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = Palette.muted,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                )
            }
            IconButton(onClick = found::reload, enabled = done, modifier = Modifier.tvFocusIndicator()) {
                Icon(Lucide.RefreshCw, "Reload links")
            }
            IconButton(onClick = onDismiss, modifier = Modifier.tvFocusIndicator()) {
                Icon(Lucide.X, "Close sources")
            }
        }
        ProfilePicker(profiles, links.map { it.source }, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp))
        if (!done) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        else HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        LazyColumn(
            Modifier.weight(1f, fill = false).heightIn(max = 560.dp),
            contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (!done && ranked.isEmpty()) item {
                Text("Finding sources…", style = MaterialTheme.typography.bodyMedium, color = Palette.muted, modifier = Modifier.padding(12.dp))
            }
            if (done && error != null && ranked.isNotEmpty()) item {
                Text(error.orEmpty(), style = MaterialTheme.typography.bodySmall, color = Palette.danger, modifier = Modifier.padding(12.dp))
            }
            if (done && ranked.isEmpty()) item {
                Text(error ?: "No playable links", color = if (error != null) Palette.danger else Palette.muted, modifier = Modifier.padding(12.dp))
            }
            items(ranked, key = { "l-" + it.id }) { l ->
                val failed = l.id in s.failedLinks
                SourceRow(
                    l.source,
                    listOfNotNull(l.name.takeIf { it != l.source }, recordText(l.successes, l.failures), "priority ${profile.priority(l)}", "failed".takeIf { failed }).joinToString(" · "),
                    selected = l.id == s.link?.id, dim = failed, quality = l.qualityLabel,
                ) { command("source", PlayerCommand(linkId = l.id)); onDismiss() }
            }
            if (subtitles.isNotEmpty()) {
                item { HorizontalDivider(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant) }
                item { Text("Add subtitles", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) }
                items(subtitles, key = { "s-" + it.id }) { sub ->
                    SourceRow(sub.lang, null, selected = false, dim = false) { command("sub-add", PlayerCommand(id = sub.id)) }
                }
            }
            item { Spacer(Modifier.navigationBarsPadding().height(16.dp)) }
        }
    }
}

/** A link or a subtitle in a sheet. One with a [quality] is among those that one is playing of, unless pressing it is an [action], whose icon it has. */
@Composable
internal fun SourceRow(
    title: String, detail: String?, selected: Boolean, dim: Boolean, quality: String? = null, action: (@Composable () -> Unit)? = null,
    badge: String? = null, detailLines: Int = 2, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).tvFocusIndicator(shape)
            .background(if (selected) ChosenFill else Color.Transparent)
            .then(if (quality != null && action == null) Modifier.selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                else Modifier.clickable(role = Role.Button, onClick = onClick))
            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = if (dim) Palette.muted else Palette.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (badge != null) Surface(color = Palette.accentSoft, contentColor = Palette.accent, shape = CircleShape) {
                    Text(badge, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
                if (quality != null) Surface(
                    color = if (selected) Palette.accent else SheetFill,
                    contentColor = if (selected) Palette.accentInk else Palette.muted,
                    shape = RoundedCornerShape(4.dp),
                ) {
                    Text(quality, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
                if (quality != null) Box(Modifier.size(20.dp), contentAlignment = Alignment.Center) {
                    if (action != null) action()
                    else if (selected) Icon(Lucide.Check, null, Modifier.size(20.dp), tint = Palette.accent)
                }
            }
            if (!detail.isNullOrBlank()) Text(detail, style = MaterialTheme.typography.bodySmall, color = if (selected) Palette.text.copy(alpha = 0.8f) else Palette.muted, maxLines = detailLines, overflow = TextOverflow.Ellipsis)
        }
    }
}
