package com.istarvin.cloudstream

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.ui.AppTheme
import com.istarvin.cloudstream.ui.BrowserChecks
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** The desktop is asked for browser checks only while somebody could see them. */
class BrowserChecksIdleTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    /** The test's own clock runs the waits, and it stands still during a plain sleep. */
    private fun pass(seconds: Int) = repeat(seconds) {
        compose.mainClock.advanceTimeBy(1_000)
        Thread.sleep(50)
    }

    @Test fun aHiddenAppNoLongerAsksForChecks() {
        val app = compose.activity.app
        val previous = app.api.server
        val asked = AtomicInteger()
        try {
            MockWebServer().use { web ->
                web.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (request.url.encodedPath == "/api/browser") asked.incrementAndGet()
                        return MockResponse.Builder().code(404).build()
                    }
                }
                web.start()
                app.api.server = ServerConfig.parse(web.url("/").toString(), "token")
                compose.setContent { AppTheme { BrowserChecks() } }
                // It asks every 5 seconds.
                compose.waitUntil(15_000) { asked.get() >= 2 }
                compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
                pass(1)
                val before = asked.get()
                pass(20)
                assertEquals("hidden", before, asked.get())
                compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
                compose.waitUntil(5_000) { asked.get() > before }
            }
        } finally {
            app.api.server = previous
        }
    }
}
