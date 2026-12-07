package com.istarvin.cloudstream.ui

import android.content.Context
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.data.PlayTargets
import com.istarvin.cloudstream.player.PlayerActivity
import desktop.api.Details
import desktop.api.PlayRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Plays [data] of [d] here, or on the device picked with the cast button, as the web UI does; [say] reports problems. */
fun playEpisode(context: Context, scope: CoroutineScope, d: Details, data: String, say: suspend (String) -> Unit) {
    val cast = context.app.cast
    val target = cast.effective()
    if (target == PlayTargets.HERE) return PlayerActivity.start(context, d, data)
    val name = cast.device(target)?.name ?: "the other device"
    scope.launch {
        try {
            context.app.api.castPlay(target, PlayRequest(d.provider, d.url, data), cast.id)
            say("Playing on $name")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            say("Couldn't play on $name: ${e.userMessage()}")
        }
    }
}
