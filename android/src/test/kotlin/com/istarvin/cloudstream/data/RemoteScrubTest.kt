package com.istarvin.cloudstream.data

import desktop.api.PlayerCommand
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteScrubTest {
    private val sent = mutableListOf<PlayerCommand>()

    private fun point(seconds: Double) = PlayerCommand(seconds = seconds, type = PlayerCommand.SCRUB)

    @Test fun sendsOneRequestAtATimeForTheNewestPoint() = runBlocking {
        val answer = CompletableDeferred<Unit>()
        val drag = RemoteScrub(this) {
            sent.add(it)
            answer.await()
        }
        drag.move(10.0, 600.0)
        delay(50)
        drag.move(20.0, 600.0)
        drag.move(30.0, 600.0)
        delay(250)
        assertEquals(listOf(point(10.0)), sent.toList())
        answer.complete(Unit)
        delay(250)
        assertEquals(listOf(point(10.0), point(30.0)), sent.toList())
        drag.stop()
    }

    @Test fun endsWhereTheFingerLiftsAndSaysNoMore() = runBlocking {
        val drag = RemoteScrub(this) { sent.add(it) }
        drag.move(600.0, 600.0)
        delay(50)
        drag.end(600.0)
        delay(300)
        // Short of the end while the finger is down.
        assertEquals(listOf(point(599.0), PlayerCommand(seconds = 600.0)), sent.toList())
    }

    @Test fun repeatsARestingFingersPoint() = runBlocking {
        val drag = RemoteScrub(this) { sent.add(it) }
        drag.move(10.0, 600.0)
        delay(1500)
        drag.stop()
        assertEquals(listOf(point(10.0), point(10.0)), sent.toList())
    }
}
