@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.compose.runtime.derivedStateOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.layout.onSizeChanged
import androidx.media3.common.Format
import androidx.media3.exoplayer.DecoderCounters
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import desktop.player.SkipRange
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.app.Activity
import android.content.Context
import android.graphics.Color as AndroidColor
import android.media.AudioManager
import android.provider.Settings as SystemSettings
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.ui.control
import com.istarvin.cloudstream.ui.Palette
import com.istarvin.cloudstream.ui.LocalTv
import com.istarvin.cloudstream.ui.Lucide
import com.istarvin.cloudstream.ui.tvFocusIndicator
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sign

/** How the picture fills the window, with the web player's names and icons. */
internal class PictureSize(val mode: Int, val label: String, val icon: ImageVector)

private val PICTURE_SIZES = listOf(
    PictureSize(AspectRatioFrameLayout.RESIZE_MODE_FIT, "Fit", Lucide.RectangleHorizontal),
    PictureSize(AspectRatioFrameLayout.RESIZE_MODE_FILL, "Stretch", Lucide.MoveHorizontal),
    PictureSize(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Zoom", Lucide.ZoomIn),
)

/** Which sheet is open over the video. */
enum class Sheet { Sources, Subtitles, SubtitleSync, Episodes, Speed, VideoTracks }

@Composable
fun PlayerScreen(
    vm: PlayerViewModel,
    prefs: PlayerPrefs,
    inPip: Boolean,
    onResizeMode: (Int) -> Unit,
    onBack: () -> Unit,
    onTimeLeft: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val activity = context as Activity
    val haptics = LocalHapticFeedback.current
    val player = vm.player
    val tv = LocalTv.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val remoteFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val errorFocus = remember { FocusRequester() }
    val errorSourcesFocus = remember { FocusRequester() }
    val upNextFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val sheetButtons = remember { Sheet.entries.associateWith { FocusRequester() } }
    var consumedRemoteKey by remember { mutableStateOf<Int?>(null) }
    val s by vm.session.collectAsState()

    var controls by remember { mutableStateOf(true) }
    var locked by remember { mutableStateOf(false) }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var resizeIndex by remember(prefs.resizeMode) { mutableIntStateOf(prefs.resizeMode.coerceIn(0, 2)) }
    var timeLeft by remember(prefs.showTimeLeft) { mutableStateOf(prefs.showTimeLeft) }
    var lastInteraction by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // The panel that was last open, so that closing it puts the remote back on its button.
    var returnTo by remember { mutableStateOf<Sheet?>(null) }
    fun open(panel: Sheet) {
        returnTo = panel
        sheet = panel
        lastInteraction = System.currentTimeMillis()
    }
    // A "Skip" prompt the remote's Back put away.
    var dismissedSkip by remember { mutableStateOf<SkipRange?>(null) }
    LaunchedEffect(s.skip) { if (s.skip != dismissedSkip) dismissedSkip = null }
    val upNext = s.upNext.takeUnless { inPip }
    // The ending's "Skip" would sit under "Up next", which already moves on.
    val skip = s.skip?.takeIf { it != dismissedSkip && upNext == null && !inPip }
    val skipCountdown = rememberSkipCountdown(s.skip, held = inPip)
    val skipTimeUp by remember(skipCountdown) { derivedStateOf { skipCountdown.left <= 0f } }
    // What a remote is asked about: "Up next" always, "Skip" only while the person isn't busy in the controls.
    val prompt = when {
        upNext != null -> RemotePrompt.UpNext
        skip != null && !controls && !skipTimeUp -> RemotePrompt.Skip
        else -> null
    }
    // What the remote just did while the controls were hidden, shown for a moment.
    var remoteSeek by remember { mutableStateOf(false) }
    var toggled by remember { mutableStateOf<Boolean?>(null) } // now playing?
    var toggledAt by remember { mutableLongStateOf(0L) }
    var barHeight by remember { mutableIntStateOf(0) }
    var topHeight by remember { mutableIntStateOf(0) }
    // The name that is shown whole. Held here: the controls are gone while they are hidden.
    var openTitle by remember { mutableStateOf<String?>(null) }
    var screenHeight by remember { mutableIntStateOf(0) }

    // Polled player state for the seekbar and buttons.
    var position by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffered by remember { mutableLongStateOf(0L) }
    var playing by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var speed by remember { mutableFloatStateOf(1f) }

    // Gesture feedback.
    var holding by remember { mutableStateOf(false) }
    // A held speed that was locked on: the speed to go back to, or null without a lock.
    var speedLock by remember(player) { mutableStateOf<Float?>(null) }
    var scrubTarget by remember { mutableStateOf<Long?>(null) }
    var scrubFrom by remember { mutableLongStateOf(0L) }
    // A swipe over the video, unlike a drag of the timeline: it has the controls make way, and brings its own timeline.
    var swiping by remember { mutableStateOf(false) }
    var trackHeight by remember { mutableIntStateOf(0) }
    var tapSeek by remember { mutableStateOf<TapSeek?>(null) }
    var tapSeekAt by remember { mutableLongStateOf(0L) }
    var level by remember { mutableStateOf<Pair<Boolean, Float>?>(null) } // brightness? to level
    var pinch by remember { mutableFloatStateOf(1f) }

    LaunchedEffect(player) {
        while (true) {
            position = player.currentPosition
            duration = player.duration.takeIf { it != C.TIME_UNSET } ?: 0L
            buffered = player.bufferedPosition
            playing = player.isPlaying
            paused = vm.paused
            buffering = player.playbackState == androidx.media3.common.Player.STATE_BUFFERING
            speed = player.playbackParameters.speed
            delay(200)
        }
    }
    // Controls hide themselves while playing.
    LaunchedEffect(controls, lastInteraction, playing, sheet, scrubTarget) {
        if (controls && playing && sheet == null && scrubTarget == null) {
            delay(3500)
            controls = false
        }
    }
    // Back on screen after it was hidden, which paused it: a picture that stands still needs its play button.
    LifecycleStartEffect(Unit) {
        if (!player.playWhenReady) controls = true
        onStopOrDispose { }
    }
    LaunchedEffect(tapSeekAt) {
        delay(if (remoteSeek) 1200 else 700)
        tapSeek = null
        remoteSeek = false
    }
    LaunchedEffect(toggledAt) {
        delay(800)
        toggled = null
    }
    LaunchedEffect(s.pickSource) { if (s.pickSource) sheet = Sheet.Sources }
    LaunchedEffect(prefs.subtitleScale) { vm.engine.setAssScale(prefs.subtitleScale) }
    // Where the remote goes when something appears or closes. Not keyed on buffering: the play button stays through it.
    LaunchedEffect(tv, windowFocused, controls, sheet, s.status == "error", prompt) {
        if (!tv || !windowFocused || sheet != null) return@LaunchedEffect
        // The video surface owns input while controls are hidden; revealing them starts at Play.
        withFrameNanos { }
        val opener = returnTo
        returnTo = null
        val error = s.status == "error"
        val target = when {
            error -> if (opener != null) errorSourcesFocus else errorFocus
            prompt == RemotePrompt.UpNext -> upNextFocus
            opener != null && controls -> sheetButtons.getValue(opener)
            prompt == RemotePrompt.Skip -> skipFocus
            controls -> playFocus
            else -> remoteFocus
        }
        // A panel's button can be gone by now (the new link has one quality only).
        if (runCatching { target.requestFocus() }.getOrDefault(false) != true && controls) runCatching { playFocus.requestFocus() }
    }
    fun declineUpNext() {
        vm.cancelUpNext()
        // What is left is a finished video: the controls say what can be done with it.
        if (tv) controls = true
    }
    // Later handlers win: Back first turns down "Up next", then "Skip", then hides the controls.
    BackHandler(enabled = tv && sheet == null && controls) { controls = false }
    BackHandler(enabled = tv && sheet == null && prompt == RemotePrompt.Skip) { dismissedSkip = s.skip }
    BackHandler(enabled = tv && sheet == null && upNext != null) { declineUpNext() }

    val audio = remember { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val maxVolume = remember { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC).toFloat() }

    val episode = s.item?.let { it.details.url to it.data }
    val pictureShown = rememberPictureShown(player, episode, playing = s.status == "playing")

    val waiting = s.status == "resolving" || s.status == "loading"
    val busy = waiting || buffering
    // Until an episode's first picture the title's artwork is shown instead of a spinner on black.
    val loadingScreen = !inPip && waiting && !pictureShown && s.item != null
    // The logo has the middle and the timeline's place to itself, unless it is paused: then play has to be there.
    val covered = loadingScreen && !(s.status == "loading" && paused)
    // While it does, the remote waits on "Sources", and goes on to Play unless it has been used since.
    var waitsOnSources by remember { mutableStateOf(false) }
    // Where the focus goes by itself when Play makes way is no place somebody chose.
    var remoteUsed by remember(episode) { mutableStateOf(false) }
    var hasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(tv, windowFocused, controls, sheet, covered) {
        if (!tv || !windowFocused || !controls || sheet != null) return@LaunchedEffect
        withFrameNanos { }
        withFrameNanos { }
        if (covered && (!remoteUsed || !hasFocus)) waitsOnSources = runCatching { sheetButtons.getValue(Sheet.Sources).requestFocus() }.getOrDefault(false)
        else if (!covered && (waitsOnSources || !hasFocus) && s.status != "error") {
            waitsOnSources = false
            runCatching { playFocus.requestFocus() }
        }
    }

    val scrubber = remember(player) { Scrubber(player) }
    DisposableEffect(scrubber) {
        // Leaving mid-scrub (stop, rotation) must not leave the player muted and paused.
        onDispose { scrubTarget?.let(scrubber::end) }
    }

    val handler = remember(player, prefs) {
        object : GestureHandler {
            var holdFrom = 1f
            var levelValue = 0f
            var brightness = false

            override fun onTap() {
                controls = !controls
                lastInteraction = System.currentTimeMillis()
            }

            override fun onMultiTap(side: Int, at: Offset) {
                val step = prefs.seekStep
                val prev = tapSeek?.takeIf { it.side == side }?.seconds ?: 0
                tapSeek = TapSeek(side, prev + step, at)
                tapSeekAt = System.currentTimeMillis()
                player.seekTo(remoteSeekPosition(player.currentPosition, player.duration, side * step * 1000L))
            }

            override fun onCenterDoubleTap() {
                val play = vm.paused
                if (play) vm.resume() else vm.pause()
                lastInteraction = System.currentTimeMillis()
                // With the controls up their button already says which it is now.
                if (!controls) {
                    toggled = play
                    toggledAt = lastInteraction
                }
            }

            override fun onHoldStart() {
                // A locked speed can be unlocked while the video stands still too.
                if (!player.isPlaying && speedLock == null) return
                holdFrom = speedLock ?: player.playbackParameters.speed
                player.playbackParameters = PlaybackParameters(prefs.holdSpeed)
                holding = true
                controls = false
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }

            override fun onHoldSwipe(up: Boolean) {
                if (!holding || up == (speedLock != null)) return
                speedLock = holdFrom.takeIf { up }
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            }

            override fun onHoldEnd() {
                if (!holding) return
                if (speedLock == null) player.playbackParameters = PlaybackParameters(holdFrom)
                holding = false
            }

            override fun onSeekStart() {
                if (!scrubber.begin()) return
                scrubFrom = player.currentPosition
                scrubTarget = scrubFrom
                swiping = true
                tapSeek = null
            }

            override fun onSeek(fraction: Float) {
                if (scrubTarget == null) return
                // A seek per touch event: scrubbing mode makes that cheap, and the picture follows the finger.
                val target = scrubPosition(scrubFrom, fraction, player.duration, prefs.swipeSeekSpan * 1000L)
                scrubTarget = target
                scrubber.seek(target)
            }

            override fun onSeekEnd() {
                val target = scrubTarget ?: return
                scrubber.end(target)
                scrubTarget = null
                swiping = false
            }

            override fun onVerticalStart(left: Boolean) {
                brightness = left
                levelValue = if (left) {
                    activity.window.attributes.screenBrightness.takeIf { it >= 0 }
                        ?: (SystemSettings.System.getInt(context.contentResolver, SystemSettings.System.SCREEN_BRIGHTNESS, 128) / 255f)
                } else audio.getStreamVolume(AudioManager.STREAM_MUSIC) / maxVolume
                level = left to levelValue
                // The level stands where the title does.
                controls = false
            }

            override fun onVertical(delta: Float) {
                levelValue = (levelValue + delta).coerceIn(0f, 1f)
                if (brightness) {
                    activity.window.attributes = activity.window.attributes.apply { screenBrightness = levelValue.coerceAtLeast(0.01f) }
                } else {
                    audio.setStreamVolume(AudioManager.STREAM_MUSIC, (levelValue * maxVolume).toInt(), 0)
                }
                level = brightness to levelValue
            }

            override fun onVerticalEnd() {
                level = null
            }

            override fun onPinch(scale: Float, done: Boolean) {
                if (!done) {
                    pinch = scale.coerceIn(0.7f, 2f)
                    return
                }
                pinch = 1f
                when {
                    scale > 1.12f -> resizeIndex = 2
                    scale < 0.9f -> resizeIndex = 0
                    else -> return
                }
                onResizeMode(resizeIndex)
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onSizeChanged { screenHeight = it.height }.onFocusChanged { hasFocus = it.hasFocus }
        .onPreviewKeyEvent { event ->
            if (!tv || inPip) return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyUp && consumedRemoteKey == event.nativeKeyEvent.keyCode) {
                consumedRemoteKey = null
                return@onPreviewKeyEvent true
            }
            if (event.type == KeyEventType.KeyDown) {
                lastInteraction = System.currentTimeMillis()
                waitsOnSources = false
                remoteUsed = true
            }
            val action = remoteAction(event.nativeKeyEvent.keyCode, controls, sheet != null, prompt)
                ?: return@onPreviewKeyEvent false
            if (event.type == KeyEventType.KeyDown) {
                consumedRemoteKey = event.nativeKeyEvent.keyCode
                when (action) {
                    RemoteAction.ShowControls -> controls = true
                    RemoteAction.TogglePause, RemoteAction.Play, RemoteAction.Pause -> {
                        val play = action == RemoteAction.Play || action == RemoteAction.TogglePause && vm.paused
                        if (play) vm.resume() else vm.pause()
                        if (!controls) {
                            toggled = play
                            toggledAt = System.currentTimeMillis()
                        }
                    }
                    RemoteAction.SeekBack, RemoteAction.SeekForward -> {
                        val side = if (action == RemoteAction.SeekBack) -1 else 1
                        val target = remoteSeekPosition(player.currentPosition, duration, prefs.seekStep * 1000L * side)
                        player.seekTo(target)
                        if (!controls) {
                            position = target
                            tapSeek = TapSeek(side, (tapSeek?.takeIf { it.side == side }?.seconds ?: 0) + prefs.seekStep)
                            tapSeekAt = System.currentTimeMillis()
                            remoteSeek = true
                        }
                    }
                    RemoteAction.Previous -> vm.prev()
                    RemoteAction.Next -> vm.next()
                }
            }
            true
        }
        .focusRequester(remoteFocus)
        // The bare video takes the remote only while nothing stands over it: until Android 16, Back on a focused button
        // would first move the focus out to the video around it, and only a second press would do what Back is for.
        .focusable(tv && !controls && prompt == null && s.status != "error")) {
        AndroidView(
            factory = { ctx ->
                ViewportPlayerView(ctx).apply {
                    useController = false
                    isFocusable = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    setShutterBackgroundColor(AndroidColor.BLACK)
                    setKeepContentOnPlayerReset(true)
                    this.player = player
                    subtitleView?.let { vm.engine.attach(it) }
                }
            },
            update = { view ->
                view.resizeMode = PICTURE_SIZES[resizeIndex].mode
                view.setVideoScale(pinch)
                view.subtitleView?.apply {
                    setStyle(
                        CaptionStyleCompat(
                            AndroidColor.WHITE,
                            if (prefs.subtitleBackground) AndroidColor.argb(170, 0, 0, 0) else AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT,
                            if (prefs.subtitleBackground) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                            AndroidColor.BLACK,
                            null,
                        ),
                    )
                    setFractionalTextSize(SubtitleViewDefaults.TEXT_SIZE * prefs.subtitleScale, true)
                    // Clear of the control bar, or a swipe's timeline, while it shows. Only Media3's text subtitles can be raised: libass places ASS
                    // ones by their script, and moving its overlay would take signs off the things they label.
                    val below = if (swiping) trackHeight else if (controls && !locked) barHeight else 0
                    val blank = (BlankAboveTimes.value * view.resources.displayMetrics.density).toInt()
                    val bar = if (!inPip && screenHeight > 0) ((below - blank).toFloat() / screenHeight).coerceIn(0f, 0.5f) else 0f
                    view.setSubtitleBottomPaddingFraction(maxOf(bar, prefs.subtitleBottom))
                    setApplyEmbeddedStyles(true)
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        if (!inPip && !tv) {
            Box(
                Modifier.fillMaxSize().playerGestures(handler, locked, prefs.swipeSeek) { left ->
                    if (left) prefs.brightnessGesture else prefs.volumeGesture
                },
            )
        }

        // Loading and resolving.
        val controlsShown = controls && !locked && !inPip && !swiping
        // While the controls of a paused load are up they have the words, so that only one set of them shows.
        val words = keptWhile(loadingScreen, if (covered || !controlsShown) LoadingWords(s.item?.displayLabel, s.message) else null)
        AnimatedVisibility(loadingScreen, enter = EnterTransition.None, exit = fadeOut(tween(250))) {
            s.item?.let { LoadingScreen(it.details, words) }
        }
        if (busy && !loadingScreen && scrubTarget == null) {
            Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
                // With the controls up the spinner takes the play button's place, and the message stands under the title.
                if (!controlsShown) CircularProgressIndicator(color = Palette.accent)
                if (!inPip && s.status != "playing" && !controlsShown) s.message?.let { StatusMessage(it, Modifier.padding(top = 12.dp)) }
            }
        }
        if (!inPip) {
            Feedback(
                scrubTarget, scrubFrom, duration, swiping, tapSeek, tapSeekAt, level,
                onTrackHeight = { trackHeight = it },
            )
            // The position is read in there, and only while it shows: it changes several times a second.
            if (!controls && !swiping) RemoteFeedback({ if (remoteSeek) position else null }, duration, toggled)

            AnimatedVisibility(controls && !locked && !swiping, enter = fadeIn(), exit = if (holding || level != null) ExitTransition.None else fadeOut()) {
                val resize = {
                    resizeIndex = (resizeIndex + 1) % PICTURE_SIZES.size
                    onResizeMode(resizeIndex)
                }
                val interact = { lastInteraction = System.currentTimeMillis() }
                val scrub = { target: Long, done: Boolean ->
                    if (!done) {
                        val started = scrubTarget != null || scrubber.begin().also { if (it) scrubFrom = player.currentPosition }
                        if (started) {
                            scrubTarget = target
                            scrubber.seek(target)
                        }
                    } else scrubTarget?.let {
                        scrubber.end(it)
                        scrubTarget = null
                    }
                    lastInteraction = System.currentTimeMillis()
                }
                PlayerControls(
                    vm, s,
                    busy = busy && scrubTarget == null,
                    loading = covered,
                    // Asked for rather than handed over: only what shows them follows them.
                    position = { scrubTarget ?: position }, duration = duration, buffered = { buffered }, playing = playing, speed = speed,
                    picture = PICTURE_SIZES[resizeIndex],
                    timeLeft = timeLeft,
                    onTimeLeft = { timeLeft = it; onTimeLeft(it) },
                    titleOpen = openTitle != null && openTitle == s.item?.details?.name,
                    onTitleOpen = { openTitle = s.item?.details?.name.takeIf { _ -> it } },
                    onBack = onBack,
                    onSheet = ::open,
                    sheetButtons = sheetButtons,
                    remote = RemoteControls(playFocus, prefs.seekStep),
                    onBarHeight = { barHeight = it },
                    onTopHeight = { topHeight = it },
                    onLock = { locked = true; controls = true },
                    onResize = resize,
                    onInteract = interact,
                    onScrub = scrub,
                )
            }
            StatusPills(holding, prefs.holdSpeed, speedLock != null, scrubTarget, scrubFrom, controlsShown, topHeight)
            if (locked && controls) {
                IconButton(
                    onClick = { locked = false },
                    modifier = Modifier.align(Alignment.CenterStart).safeDrawingPadding().padding(16.dp).background(Color.Black.copy(alpha = 0.5f), CircleShape),
                ) { Icon(Lucide.LockOpen, "Unlock", tint = Color.White) }
            }

            // Above the controls, so that their dark foot doesn't lie over the cards.
            if (s.status == "error") PlayerError(
                s.message ?: "Playback failed", errorSourcesFocus, errorFocus, onSources = { open(Sheet.Sources) }, onRetry = vm::retry,
                modifier = Modifier.align(Alignment.Center),
            )
            Prompts(
                s, skip.takeUnless { swiping }, skipCountdown, upNext.takeUnless { swiping }, controlsShown, barHeight, topHeight, skipFocus, upNextFocus,
                onSkip = vm::skip, onNext = vm::next, onCancel = ::declineUpNext,
            )

            when (sheet) {
                Sheet.Sources -> SourcesPanel(vm, s, onDismiss = { sheet = null; vm.dismissPicker() })
                Sheet.Subtitles -> TracksPanel(vm, s, onSync = { sheet = Sheet.SubtitleSync }, onDismiss = { sheet = null })
                Sheet.SubtitleSync -> SubtitleSyncPanel(vm, onDismiss = { sheet = null })
                Sheet.Episodes -> EpisodesPanel(vm, s, onDismiss = { sheet = null })
                // A speed that is picked takes a lock's place.
                Sheet.Speed -> SpeedPanel(player, onPick = { speedLock = null }, onDismiss = { sheet = null })
                Sheet.VideoTracks -> VideoTracksPanel(vm, onDismiss = { sheet = null })
                null -> {}
            }
        }
    }
}

/** Media3's default caption size (fraction of the view height). */
private object SubtitleViewDefaults {
    const val TEXT_SIZE = 0.0533f
}

/**
 * Where a horizontal drag of [fraction] of the screen width lands. The curve is gentle near the start, so short
 * drags move less and a full-width drag moves up to [reach] (or the whole of a short video). A [reach] of 0 is the
 * length of the video.
 */
fun scrubPosition(from: Long, fraction: Float, duration: Long, reach: Long = 180_000L): Long {
    val span = (if (reach > 0) duration.coerceAtMost(reach) else duration).coerceAtLeast(30_000L)
    val offset = sign(fraction) * abs(fraction).coerceAtMost(1.2f).pow(1.6f) * span
    return remoteSeekPosition(from, duration, offset.toLong())
}

fun formatSpeed(speed: Float) = if (speed % 1f == 0f) "%.0f".format(speed) else "%.2f".format(speed).trimEnd('0')

/** What of the video the controls say: its size and [media] details, and whether there is more than one quality to pick. */
internal data class VideoInfo(val size: VideoSize, val hasQualities: Boolean, val media: List<String>)

@Composable
internal fun rememberVideoInfo(player: ExoPlayer): VideoInfo {
    var tracks by remember(player) { mutableStateOf(player.currentTracks) }
    var videoSize by remember(player) { mutableStateOf(player.videoSize) }
    // What goes into the decoders, which for an adaptive stream says more than its list of tracks does.
    var videoFormat by remember(player) { mutableStateOf(player.videoFormat) }
    var audioFormat by remember(player) { mutableStateOf(player.audioFormat) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onTracksChanged(currentTracks: Tracks) { tracks = currentTracks }
            override fun onVideoSizeChanged(size: VideoSize) { videoSize = size }
        }
        val formats = object : AnalyticsListener {
            override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, reuse: DecoderReuseEvaluation?) { videoFormat = format }
            override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, reuse: DecoderReuseEvaluation?) { audioFormat = format }
            override fun onVideoDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) { videoFormat = null }
            override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: DecoderCounters) { audioFormat = null }
        }
        player.addListener(listener)
        player.addAnalyticsListener(formats)
        onDispose {
            player.removeListener(listener)
            player.removeAnalyticsListener(formats)
        }
    }
    val hasQualities = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        .sumOf { group -> (0 until group.length).count { group.isTrackSupported(it) } } > 1
    return VideoInfo(videoSize, hasQualities, mediaParts(videoFormat, audioFormat))
}

/** Under the title: the episode, the source and the size of the picture. */
internal fun subLine(s: Session, video: VideoSize) = listOfNotNull(
    s.item?.displayLabel,
    s.current?.let { "${it.source} ${it.qualityLabel}" },
    video.takeIf { it.width > 0 && it.height > 0 }?.let { "${it.width}×${it.height}" },
).joinToString(" · ")

/** Lock, then playback's settings. */
@Composable
internal fun ActionRow(
    item: Item?,
    speed: Float,
    hasQualities: Boolean,
    sheetButtons: Map<Sheet, FocusRequester>,
    onSheet: (Sheet) -> Unit,
    /** Null on a TV, which has no touch to lock out. */
    onLock: (() -> Unit)? = null,
    /** Where the icons at the two ends are to stand, from the sides; the buttons reach past it. Null leaves them as laid out. */
    edge: Dp? = null,
) {
    Box(Modifier.fillMaxWidth()) {
        // Match the web toolbar: native utility at the left, playback settings at the right.
        // Icons alone, except on a TV: a remote has no pointer to ask an icon its name with.
        val showLabels = LocalTv.current
        // The room between a button's side and what it shows: a 20 icon in a 48 button, or a labelled button's padding.
        val before = edge?.let { it - 14.dp } ?: 0.dp
        val after = edge?.let { it - if (showLabels) 12.dp else 14.dp } ?: 0.dp
        fun opens(panel: Sheet) = Modifier.focusRequester(sheetButtons.getValue(panel))
        Row(
            Modifier.fillMaxWidth().padding(start = before, end = after.coerceAtLeast(0.dp)),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onLock != null) {
                IconButton(onClick = onLock) {
                    Icon(Lucide.Lock, "Lock controls", tint = Color.White, modifier = Modifier.size(20.dp))
                }
            }
            Row(
                Modifier.weight(1f).offset(x = (-after).coerceAtLeast(0.dp)).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ActionButton(Lucide.Gauge, if (speed == 1f) "Speed" else "${formatSpeed(speed)}×", opens(Sheet.Speed), showLabels) { onSheet(Sheet.Speed) }
                ActionButton(Lucide.Layers, "Sources", opens(Sheet.Sources), showLabels) { onSheet(Sheet.Sources) }
                ActionButton(Lucide.Captions, "Audio & subs", showLabel = showLabels,
                    modifier = opens(Sheet.Subtitles).semantics { contentDescription = "Subtitles & audio" }) { onSheet(Sheet.Subtitles) }
                if (hasQualities) {
                    ActionButton(Lucide.Monitor, "Quality", opens(Sheet.VideoTracks), showLabels) { onSheet(Sheet.VideoTracks) }
                }
                if (item != null && item.episodes.isNotEmpty()) {
                    ActionButton(Lucide.ListVideo, "Episodes", opens(Sheet.Episodes), showLabels) { onSheet(Sheet.Episodes) }
                }
            }
        }
    }
}

@Composable
private fun ActionButton(icon: ImageVector, label: String, modifier: Modifier = Modifier, showLabel: Boolean = true, onClick: () -> Unit) {
    // Round, like the buttons beside them.
    if (!showLabel) {
        IconButton(onClick = onClick, modifier = modifier.tvFocusIndicator(CircleShape)) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        return
    }
    TextButton(
        onClick = onClick,
        modifier = modifier.heightIn(min = 48.dp).tvFocusIndicator(CircleShape),
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(20.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
