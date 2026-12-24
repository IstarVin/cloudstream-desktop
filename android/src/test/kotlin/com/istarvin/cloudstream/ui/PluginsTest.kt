package com.istarvin.cloudstream.ui

import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.RepoDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same rules as the web UI's lib/plugins.ts (plugins.test.ts). */
class PluginsTest {
    private fun plugin(
        id: String, name: String = id, version: Int? = 1, available: Int? = null, status: String = "loaded", error: String? = null, enabled: Boolean = true,
        providers: List<String> = emptyList(), description: String? = null, linkage: List<String> = emptyList(), runtimeLinkage: String? = null, repo: String? = null,
    ) = PluginDto(
        id, name, version, description, status, error, false, emptyList(), enabled, providers, 0, emptyList(),
        linkage = linkage, runtimeLinkage = runtimeLinkage, available = available, repo = repo,
    )

    private fun source(repoUrls: List<String>, repos: List<RepoDto> = emptyList()) = PluginSourceDto("repo", "", false, repoUrls, repos = repos)

    @Test fun theRuntimeLinkageErrorComesBeforeTheOnesFoundAtLoad() {
        assertNull(plugin("P").linkWarning())
        assertEquals("1 call into the runtime won't link, e.g. a.B.c()", plugin("P", linkage = listOf("a.B.c()")).linkWarning())
        assertTrue(plugin("P", linkage = listOf("x", "y")).linkWarning()!!.startsWith("2 calls"))
        assertEquals("boom", plugin("P", linkage = listOf("x"), runtimeLinkage = "boom").linkWarning())
    }

    @Test fun anUpdateIsANewerVersionOfAnInstalledPlugin() {
        assertTrue(plugin("P", available = 2).hasUpdate())
        assertFalse(plugin("P", available = 1).hasUpdate())
        assertFalse(plugin("P", version = null, available = 2).hasUpdate())
        assertFalse(plugin("P", available = 2, status = "missing").hasUpdate())
    }

    @Test fun failedMissingAndPartlyLinkingPluginsNeedAttention() {
        assertFalse(plugin("P").needsAttention())
        assertTrue(plugin("P", status = "error").needsAttention())
        assertTrue(plugin("P", status = "missing").needsAttention())
        assertTrue(plugin("P", linkage = listOf("x")).needsAttention())
        assertFalse(plugin("P", status = "disabled", linkage = listOf("x")).needsAttention())
    }

    private val list = listOf(
        plugin("c", "Gamma", status = "error"),
        plugin("a", "Alpha", providers = listOf("AlphaTV")),
        plugin("b", "Beta", description = "Korean dramas", enabled = false, status = "disabled"),
    )

    private fun ids(query: String, filter: PluginFilter, changing: (String) -> Boolean = { false }) = filterPlugins(list, query, filter, changing).map { it.id }

    @Test fun findsPluginsByNameDescriptionOrProviderAndSortsThem() {
        assertEquals(listOf("a"), ids("  alphatv ", PluginFilter.All))
        assertEquals(listOf("b"), ids("KOREAN", PluginFilter.All))
        assertEquals(listOf("a", "b", "c"), ids("", PluginFilter.All))
    }

    @Test fun filtersByStateButKeepsAPluginMidChangeVisible() {
        assertEquals(listOf("a", "c"), ids("", PluginFilter.On))
        assertEquals(listOf("b"), ids("", PluginFilter.Off))
        assertEquals(listOf("c"), ids("", PluginFilter.Attention))
        assertEquals(listOf("a", "b"), ids("", PluginFilter.Off) { it == "a" })
    }

    @Test fun listsEveryRepositoryInPriorityOrderAndTheRestAtTheEnd() {
        val (two, empty, one) = listOf("https://two.test/repo.json", "https://empty.test/repo.json", "https://one.test/repo.json")
        val a = plugin("a", repo = one)
        val b = plugin("b", repo = two)
        val orphan = plugin("c", repo = "https://gone.test/repo.json")
        assertEquals(
            listOf(
                Repository(two, "Two", plugins = listOf(b)),
                Repository(empty, "empty.test", error = "Not found"),
                Repository(one, "one.test", plugins = listOf(a)),
                Repository(OTHER_REPOSITORY, "Other plugins", plugins = listOf(orphan)),
            ),
            repositories(source(listOf(two, empty, one), listOf(RepoDto(two, "Two"), RepoDto(empty, error = "Not found"))), listOf(a, b, orphan)),
        )
        assertEquals("shortcode", hostOf("shortcode"))
    }

    @Test fun countsThePluginsThatAreOn() {
        val off = plugin("off", enabled = false)
        assertEquals("No plugins", pluginCount(emptyList()))
        assertEquals("1 plugin on", pluginCount(listOf(plugin("P"))))
        assertEquals("1 of 2 plugins on", pluginCount(listOf(plugin("P"), off)))
        assertEquals("All 2 plugins on", pluginCount(listOf(plugin("P"), plugin("Q"))))
    }

    @Test fun namesProvidersOnlyWhenTheySayMoreThanThePlugin() {
        assertEquals(emptyList<String>(), plugin("k", "KissKH", providers = listOf("Kisskh")).otherProviders())
        assertEquals(listOf("One", "Two"), plugin("p", "Pack", providers = listOf("One", "Two")).otherProviders())
    }

    @Test fun aSwitchWaitsUntilThePluginHasLoadedOrUnloaded() {
        val off = plugin("P", enabled = false, status = "disabled")
        assertNull(switchOutcome(off, on = true, building = false))
        assertNull(switchOutcome(plugin("P", status = "missing"), on = true, building = true))
        assertNull(switchOutcome(plugin("P", enabled = false), on = false, building = false))
        assertEquals(true, switchOutcome(plugin("P"), on = true, building = false))
        assertEquals(true, switchOutcome(off, on = false, building = false))
    }

    @Test fun aSwitchHasFailedWhenThePluginCannotLoadOrIsGone() {
        assertEquals(false, switchOutcome(plugin("P", status = "error", error = "Bad jar"), on = true, building = false))
        assertEquals(false, switchOutcome(plugin("P", status = "missing"), on = true, building = false))
        assertEquals(false, switchOutcome(null, on = true, building = false))
    }
}
