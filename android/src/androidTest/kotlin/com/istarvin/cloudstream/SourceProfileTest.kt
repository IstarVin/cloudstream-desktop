@file:OptIn(androidx.media3.common.util.UnstableApi::class)

package com.istarvin.cloudstream

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.istarvin.cloudstream.data.ServerConfig
import com.istarvin.cloudstream.player.PlayerViewModel
import com.istarvin.cloudstream.player.Session
import com.istarvin.cloudstream.player.SourcesPanel
import com.istarvin.cloudstream.ui.AppTheme
import desktop.api.LinkDto
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Switching and editing the source profile in the player's source picker. */
class SourceProfileTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val server = MockWebServer()
    private val saved = CopyOnWriteArrayList<String>()
    @Volatile private var active = 1
    @Volatile private var profiles = """[{"id":1,"name":"Everything"},{"id":2,"name":"No Alpha","sourcePriorities":{"Alpha":-50},"hideNegativeSources":true}]"""
    @Volatile private var refuse = false
    private val app get() = compose.activity.applicationContext as App
    private var previous: ServerConfig? = null

    @Before fun open() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.url.encodedPath != "/api/settings") return json("{}")
                if (request.method == "PUT") {
                    if (refuse) return json("""{"error":"No"}""", 500)
                    val body = request.body!!.utf8()
                    saved += body
                    val sent = Json.parseToJsonElement(body).jsonObject
                    sent["source_profile"]?.let { active = it.jsonPrimitive.int }
                    sent["source_profiles"]?.let { sources ->
                        profiles = sources.toString()
                        // Like the server: a choice of a profile that is gone goes to the first one.
                        val ids = sources.jsonArray.map { it.jsonObject["id"]?.jsonPrimitive?.int ?: 1 }
                        if (active !in ids) active = ids.first()
                    }
                }
                return json("""{"source_profile":$active,"source_profiles":$profiles}""")
            }
        }
        server.start()
        previous = app.api.server
        app.api.server = ServerConfig(server.url("/").toString().trimEnd('/'), "token")
    }

    @After fun close() {
        app.api.server = previous
        server.close()
    }

    private fun openPanel(links: List<LinkDto> = listOf(link("Alpha"), link("Beta"))): PlayerViewModel {
        lateinit var vm: PlayerViewModel
        compose.runOnUiThread {
            vm = ViewModelProvider(compose.activity)[PlayerViewModel::class.java]
            @Suppress("UNCHECKED_CAST")
            (vm.session as MutableStateFlow<Session>).value = Session(status = "playing", links = links, linksDone = true)
        }
        compose.setContent {
            val session by vm.session.collectAsState()
            AppTheme { SourcesPanel(vm, session, onDismiss = {}) }
        }
        shows("Everything")
        return vm
    }

    @Test fun editingTheProfileRanksTheLinksByItOnceItIsSaved() {
        val vm = openPanel()
        press("Edit Everything")
        shows("Source priority")
        // The links' own sources can be picked without typing their names.
        toRow("Raise the priority of Beta")
        captureTvScreen("tv-source-profile-editor")
        press("Raise the priority of Beta")
        shows("1 unsaved change")
        assertEquals(6 + 1, vm.priority(link("Beta")))

        // Refused, the edits are still there to be sent again.
        refuse = true
        click("Save")
        compose.waitUntil(5_000) { !vm.profiles.saving }
        shows("1 unsaved change")
        refuse = false
        click("Save")
        gone("Source priority")
        assertEquals(6 + 2, vm.priority(link("Beta")))
        assertEquals(1, saved.size)
        assertEquals(mapOf("Beta" to 2), vm.profile.sourcePriorities)
        // The other profile is sent as it was.
        assertEquals(mapOf("Alpha" to -50), vm.profiles.settings!!.sourceProfiles[1].sourcePriorities)
    }

    @Test fun aRemoteEditsTheProfileAndIsBackOnTheButtonAfterwards() {
        val vm = openPanel()
        compose.onNodeWithContentDescription("Edit Everything").performSemanticsAction(SemanticsActions.RequestFocus)
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        shows("Source priority")
        focused(hasText("Active profile"))
        val beta = hasContentDescription("Lower the priority of Beta") or hasContentDescription("Raise the priority of Beta")
        var presses = 0
        while (compose.onAllNodes(isFocused() and beta).fetchSemanticsNodes().isEmpty()) {
            check(presses++ < 20) { "The remote doesn't get to the source" }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        key(KeyEvent.KEYCODE_DPAD_RIGHT)
        focused(hasContentDescription("Raise the priority of Beta"))
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        shows("1 unsaved change")
        key(KeyEvent.KEYCODE_BACK)
        focused(hasText("Save"))
        captureTvScreen("tv-source-profile-save")
        key(KeyEvent.KEYCODE_DPAD_CENTER)
        gone("Source priority")
        assertEquals(mapOf("Beta" to 2), vm.profile.sourcePriorities)
        focused(hasContentDescription("Edit Everything"))
    }

    @Test fun leavingTheEditorAsksWhatToDoWithTheEdits() {
        val vm = openPanel()
        press("Edit Everything")
        shows("Source priority")
        key(KeyEvent.KEYCODE_BACK)
        gone("Source priority")

        press("Edit Everything")
        shows("Source priority")
        toRow("Raise the priority of Beta")
        press("Raise the priority of Beta")
        shows("1 unsaved change")
        back("Discard your changes?")
        click("Keep editing")
        gone("Discard your changes?")
        shows("1 unsaved change")
        back("Discard your changes?")
        compose.onAllNodesWithText("Discard").onLast().performSemanticsAction(SemanticsActions.OnClick)
        gone("Source priority")
        assertNull(vm.profiles.draft)
        assertEquals(emptyList<String>(), saved.toList())
    }

    @Test fun theAutoPlayScoreIsSetForTheProfile() {
        val vm = openPanel()
        press("Edit Everything")
        shows("Source priority")
        toRow("Raise the auto-play score")
        press("Raise the auto-play score")
        press("Raise the auto-play score")
        shows("1 unsaved change")
        shows("Was 10")
        captureTvScreen("tv-source-profile-autoplay")
        click("Save")
        gone("Source priority")
        assertEquals(12, vm.profile.autoPlayPriority)
        assertEquals(10, vm.profiles.settings!!.sourceProfiles[1].autoPlayPriority)
    }

    @Test fun aProfileIsAddedFilledFromAnotherAndDeleted() {
        val vm = openPanel()
        press("Edit Everything")
        shows("Add a profile")
        click("Add a profile")
        compose.waitUntil(5_000) { vm.profile.id == 3 && saved.isNotEmpty() }
        assertEquals(listOf(1, 2, 3), vm.profiles.settings!!.sourceProfiles.map { it.id })
        // Both in one request, so it can't be left half done.
        assertEquals(setOf("source_profiles", "source_profile"), Json.parseToJsonElement(saved.single()).jsonObject.keys)

        click("Copy from another profile")
        shows("Copy from")
        captureTvScreen("tv-source-profile-copy")
        click("No Alpha")
        shows("Undo the copy")
        captureTvScreen("tv-source-profile-copied")
        click("Undo the copy")
        shows("Copy from another profile")
        assertNull(vm.profiles.draft)
        click("Copy from another profile")
        shows("Copy from")
        click("No Alpha")
        shows("Undo the copy")
        click("Save")
        gone("Source priority")
        assertEquals("Profile 3", vm.profile.name)
        assertEquals(mapOf("Alpha" to -50), vm.profile.sourcePriorities)
        shows("Show 1 hidden")

        press("Edit Profile 3")
        shows("Source priority")
        compose.onNodeWithTag("settings-content").performScrollToNode(hasAnyDescendant(hasText("Delete this profile")) or hasText("Delete this profile"))
        click("Delete this profile")
        shows("Delete Profile 3?")
        captureTvScreen("tv-source-profile-delete")
        click("Delete")
        compose.waitUntil(5_000) { vm.profile.id == 1 && saved.size == 3 }
        assertEquals(listOf(1, 2), vm.profiles.settings!!.sourceProfiles.map { it.id })
    }

    @Test fun choosingAProfileRanksTheLinksByItAndSavesIt() {
        val vm = openPanel()
        compose.onNodeWithText("mirror of Alpha").assertExists()

        choose("Everything", "No Alpha")
        shows("Show 1 hidden")
        compose.onNodeWithText("mirror of Alpha").assertDoesNotExist()
        compose.onNodeWithText("mirror of Beta").assertExists()
        compose.waitUntil(5_000) { saved.isNotEmpty() }
        assertEquals(listOf("""{"source_profile":2}"""), saved.toList())
        captureTvScreen("tv-source-profile")

        // One that the server refuses goes back.
        refuse = true
        choose("No Alpha", "Everything")
        compose.waitUntil(5_000) { vm.profile.id == 2 && compose.onAllNodesWithText("Show 1 hidden").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun aRemoteGoesFromAPickStraightToApply() {
        openPanel(List(20) { link("Source $it") })
        listOf("mirror of Source 0", "Off").forEach { row ->
            compose.onNodeWithText(row).performSemanticsAction(SemanticsActions.RequestFocus)
            focused(hasText(row))
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            focused(hasText("Apply"))
        }
        captureTvScreen("tv-sources-apply")
    }

    private fun shows(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun gone(text: String) = compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    private fun click(text: String) { compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick) }

    private fun press(description: String) { compose.onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick) }

    private fun toRow(description: String) { compose.onNodeWithTag("settings-content").performScrollToNode(hasAnyDescendant(hasContentDescription(description)) or hasContentDescription(description)) }

    private fun key(code: Int) {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code)
        compose.waitForIdle()
    }

    private fun focused(matcher: SemanticsMatcher) = compose.waitUntil(5_000) { compose.onAllNodes(isFocused() and matcher).fetchSemanticsNodes().isNotEmpty() }

    /** A remote's first Back can go to the save bar. */
    private fun back(until: String) {
        repeat(2) {
            if (compose.onAllNodesWithText(until).fetchSemanticsNodes().isEmpty()) key(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
        }
        shows(until)
    }

    private fun choose(from: String, to: String) {
        compose.onNodeWithText(from).performSemanticsAction(SemanticsActions.OnClick)
        shows(to)
        compose.onNodeWithText(to).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun link(source: String) =
        LinkDto(source, source, "$source · mirror of $source", 1080, "1080p", "M3U8", drm = false, playable = true, proxied = true, host = "")

    private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code).setHeader("Content-Type", "application/json").body(body).build()
}
