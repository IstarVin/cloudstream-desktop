@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.Color
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.session.MediaSession
import desktop.api.Details
import desktop.api.PlayRequest
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.ErrorBox
import com.istarvin.cloudstream.ui.userMessage
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** Full-screen ExoPlayer for one title; finishing it returns to the title page. */
class PlayerActivity : ComponentActivity() {
    private val vm: PlayerViewModel by viewModels()
    private var session: MediaSession? = null
    private val inPip = mutableStateOf(false)
    private var prefs = PlayerPrefs()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        hideSystemBars()

        session = runCatching { app.media.openLocal(vm.sessionPlayer) }.getOrNull()
        vm.player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) = updatePip()
            override fun onVideoSizeChanged(videoSize: VideoSize) = updatePip()
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) = updateScreenOn()
        })
        lifecycleScope.launch { merge(vm.session, vm.loadError, app.cast.devices).collect { updateScreenOn() } }

        // A recreated activity keeps what is running or loading.
        if (!vm.requested) openIntent()
        lifecycleScope.launch { app.prefs.player.collect { prefs = it } }
        // A device controlling this one sent Stop.
        lifecycleScope.launch { vm.closed.collect { if (it) finish() } }

        setContent {
            AppTheme {
                val p by app.prefs.player.collectAsState(prefs)
                val error by vm.loadError.collectAsState()
                if (error != null) {
                    Surface(Modifier.fillMaxSize(), color = Color.Black) { ErrorBox(error!!.userMessage(), onRetry = vm::retryRequest) }
                } else {
                    PlayerScreen(
                        vm, p, inPip.value,
                        onResizeMode = { mode -> lifecycleScope.launch { app.prefs.updatePlayer { it.copy(resizeMode = mode) } } },
                        onBack = { finish() },
                        onTimeLeft = { left -> lifecycleScope.launch { app.prefs.updatePlayer { it.copy(showTimeLeft = left) } } },
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // The notification's intent names no title; it only brings the player back.
        if (!intent.hasExtra(EXTRA_PROVIDER)) return
        setIntent(intent)
        openIntent()
    }

    /** Plays the title the intent names. */
    private fun openIntent() {
        val request = PlayRequest(
            intent.getStringExtra(EXTRA_PROVIDER)!!,
            intent.getStringExtra(EXTRA_URL)!!,
            intent.getStringExtra(EXTRA_DATA)!!,
            startAt = intent.getDoubleExtra(EXTRA_START_AT, Double.NaN).takeUnless { it.isNaN() },
            linkId = intent.getStringExtra(EXTRA_LINK),
            subtitleIds = intent.getStringArrayListExtra(EXTRA_SUBS).orEmpty(),
        )
        vm.request(request, handoff)
        handoff = null
    }

    private fun updateScreenOn() {
        val s = vm.session.value
        if (vm.loadError.value == null && keepScreenOn(s.status, s.upNext != null, vm.player.playWhenReady, vm.waits(s))) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun pipParams(): PictureInPictureParams {
        val size = vm.player.videoSize
        val ratio = if (size.width > 0 && size.height > 0) {
            Rational(size.width, size.height).let { r ->
                // Android refuses ratios outside 1:2.39 .. 2.39:1.
                when {
                    r.toFloat() > 2.39f -> Rational(239, 100)
                    r.toFloat() < 1 / 2.39f -> Rational(100, 239)
                    else -> r
                }
            }
        } else Rational(16, 9)
        return PictureInPictureParams.Builder().setAspectRatio(ratio).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setAutoEnterEnabled(prefs.pictureInPicture && vm.player.isPlaying)
                setSeamlessResizeEnabled(true)
            }
        }.build()
    }

    private fun updatePip() {
        if (packageManager.hasSystemFeature("android.software.picture_in_picture")) runCatching { setPictureInPictureParams(pipParams()) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Before Android 12 there's no auto-enter; go into PiP by hand when the user leaves mid-play.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && prefs.pictureInPicture && vm.player.isPlaying) {
            runCatching { enterPictureInPictureMode(pipParams()) }
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }

    override fun onStart() {
        super.onStart()
        vm.onStart()
    }

    override fun onStop() {
        super.onStop()
        // A PiP window that shows doesn't stop the activity, so nothing is on screen now (when the window is dismissed
        // this still says PiP). Only background playback goes on, run from the notification; leaving for good stops it.
        vm.onStop(hide = !prefs.backgroundPlay || isFinishing)
    }

    override fun onDestroy() {
        session?.let { app.media.closeLocal(it) }
        session = null
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_PROVIDER = "provider"
        private const val EXTRA_URL = "url"
        private const val EXTRA_DATA = "data"
        private const val EXTRA_START_AT = "start_at"
        private const val EXTRA_LINK = "link"
        private const val EXTRA_SUBS = "subtitles"

        /** Details of the title being opened; too big for an Intent with long episode lists, so passed in memory. */
        private var handoff: Details? = null

        fun start(context: Context, details: Details, data: String) {
            handoff = details
            context.startActivity(intent(context, PlayRequest(details.provider, details.url, data)))
        }

        /** Plays a request from another device, or one moved here from another device's player. */
        fun startCast(context: Context, req: PlayRequest) {
            context.startActivity(intent(context, req).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }

        /** Opens the player with [req]. */
        fun intent(context: Context, req: PlayRequest) = Intent(context, PlayerActivity::class.java)
            .putExtra(EXTRA_PROVIDER, req.provider)
            .putExtra(EXTRA_URL, req.url)
            .putExtra(EXTRA_DATA, req.data)
            .apply {
                req.startAt?.let { putExtra(EXTRA_START_AT, it) }
                req.linkId?.let { putExtra(EXTRA_LINK, it) }
                if (req.subtitleIds.isNotEmpty()) putStringArrayListExtra(EXTRA_SUBS, ArrayList(req.subtitleIds))
            }
    }
}

/**
 * Whether the screen stays awake: while the video plays or is about to. It may sleep when paused, ended or failed, and when
 * the player [waits] for the viewer or the server, which can take all night.
 */
internal fun keepScreenOn(status: String, countingDown: Boolean, playWhenReady: Boolean, waits: Boolean): Boolean = when (status) {
    "resolving", "loading" -> !waits
    "playing" -> playWhenReady
    "ended" -> countingDown
    else -> false
}
