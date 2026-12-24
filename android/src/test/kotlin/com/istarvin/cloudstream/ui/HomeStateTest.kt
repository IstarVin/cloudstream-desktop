package com.istarvin.cloudstream.ui

import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.StatusDto
import org.junit.Assert.assertEquals
import org.junit.Test

/** The cases of `homeEmptyState` in web/src/lib/home.test.ts. */
class HomeStateTest {
    private val idle = StatusDto(building = false, plugins = 0, loaded = 0, providers = 0, mpvRunning = false, authed = true, loopback = false)
    private val repos = PluginSourceDto("repo", "", false, listOf("https://example.com/repo.json"))

    private fun plugin(enabled: Boolean, status: String, error: String? = null) =
        PluginDto("a", "a", 1, null, status, error, false, emptyList(), enabled, emptyList(), 0, emptyList())

    @Test fun waitsForEverythingItNeeds() {
        assertEquals(HomeEmpty.Loading, homeEmptyState(null, emptyList(), repos))
        assertEquals(HomeEmpty.Loading, homeEmptyState(idle, null, repos))
        assertEquals(HomeEmpty.Loading, homeEmptyState(idle.copy(building = true), emptyList(), repos))
        assertEquals(HomeEmpty.Loading, homeEmptyState(idle, listOf(plugin(true, "missing")), repos))
    }

    @Test fun saysWhatIsMissingFirst() {
        assertEquals(HomeEmpty.NoRepos, homeEmptyState(idle, emptyList(), repos.copy(repoUrls = emptyList())))
        assertEquals(HomeEmpty.NoPlugins, homeEmptyState(idle, emptyList(), repos))
        assertEquals(HomeEmpty.NoPlugins, homeEmptyState(idle, emptyList(), repos.copy(mode = "dev", repoUrls = emptyList())))
        assertEquals(HomeEmpty.NoneEnabled, homeEmptyState(idle, listOf(plugin(false, "disabled")), repos))
    }

    @Test fun tellsPluginsThatFailedFromOnesWithoutAHomePage() {
        assertEquals(HomeEmpty.Failed, homeEmptyState(idle, listOf(plugin(true, "error", "boom")), repos))
        assertEquals(HomeEmpty.Failed, homeEmptyState(idle, listOf(plugin(true, "missing", "Not downloaded yet")), repos))
        assertEquals(HomeEmpty.NoHome, homeEmptyState(idle, listOf(plugin(true, "loaded")), repos))
    }
}
