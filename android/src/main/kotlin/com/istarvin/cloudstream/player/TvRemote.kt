package com.istarvin.cloudstream.player

import android.view.KeyEvent

internal enum class RemoteAction { ShowControls, TogglePause, Play, Pause, SeekBack, SeekForward, Previous, Next }

/** A question over the video that has the remote's focus. */
internal enum class RemotePrompt { UpNext, Skip }

/**
 * Visible controls keep normal spatial D-pad navigation; hidden controls provide playback shortcuts. A [prompt] takes
 * OK, and "Up next", which has two buttons, Left and Right as well.
 */
internal fun remoteAction(keyCode: Int, controlsVisible: Boolean, panelOpen: Boolean, prompt: RemotePrompt? = null): RemoteAction? {
    if (panelOpen) return null
    return when (keyCode) {
        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> RemoteAction.TogglePause
        KeyEvent.KEYCODE_MEDIA_PLAY -> RemoteAction.Play
        KeyEvent.KEYCODE_MEDIA_PAUSE -> RemoteAction.Pause
        KeyEvent.KEYCODE_MEDIA_REWIND -> RemoteAction.SeekBack
        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> RemoteAction.SeekForward
        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> RemoteAction.Previous
        KeyEvent.KEYCODE_MEDIA_NEXT -> RemoteAction.Next
        KeyEvent.KEYCODE_DPAD_LEFT -> if (!controlsVisible && prompt != RemotePrompt.UpNext) RemoteAction.SeekBack else null
        KeyEvent.KEYCODE_DPAD_RIGHT -> if (!controlsVisible && prompt != RemotePrompt.UpNext) RemoteAction.SeekForward else null
        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> if (!controlsVisible) RemoteAction.ShowControls else null
        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> if (!controlsVisible && prompt == null) RemoteAction.ShowControls else null
        else -> null
    }
}

internal fun remoteSeekPosition(position: Long, duration: Long, offset: Long): Long =
    (position + offset).coerceIn(0L, duration.takeIf { it > 0 } ?: Long.MAX_VALUE)
