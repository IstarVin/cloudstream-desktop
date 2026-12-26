package com.istarvin.cloudstream.data

import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SetupTest {
    private val settings = json.parseToJsonElement(
        """{"autoplay_best":false,"skip_segments":"auto","mpv_extra_args":["--x"],"chromium_mode":"headed","download_concurrent":5,
            "enabled_plugins":["Alpha@11","Beta","Gamma@22"],"plugin_repo_urls":["https://one.example/repo.json"]}""",
    ).jsonObject

    private fun source(mode: String) = PluginSourceDto(mode, "", false, listOf("https://one.example/repo.json", "file:///x"))
    private fun setup(mode: String) = Setup.of("http://desk", 1, source(mode), settings, null)
    private fun plugin(name: String, key: String, repo: String) =
        PluginDto("$name@$key", name, 1, null, "loaded", null, false, emptyList(), true, emptyList(), 0, emptyList(), repo = repo)

    @Test fun onlyWhatThisDeviceCanUseIsTaken() {
        val setup = setup("repo")
        assertEquals(setOf("autoplay_best", "skip_segments"), setup.settings.keys)
        assertEquals(listOf("https://one.example/repo.json"), setup.repos)
        assertEquals(listOf("Alpha@11", "Gamma@22"), setup.enabled)
        assertEquals(null, setup.pluginSettings)
    }

    @Test fun whatIsHereAlreadyStays() {
        val current = json.parseToJsonElement("""{"plugin_repo_urls":["https://mine.example/repo.json"],"enabled_plugins":["Mine@33","Alpha@11"],"autoplay_best":true}""").jsonObject
        val patch = setup("repo").patch(current)
        assertEquals("""["https://mine.example/repo.json","https://one.example/repo.json"]""", patch["plugin_repo_urls"].toString())
        assertEquals("""["Mine@33","Alpha@11","Gamma@22"]""", patch["enabled_plugins"].toString())
        assertEquals("false", patch["autoplay_best"].toString())
        assertEquals("[]", setup("repo").copy(enabled = emptyList()).patch(JsonObject(emptyMap()))["enabled_plugins"].toString())
    }

    /** A desktop with a local extensions repo has names only. */
    @Test fun namesAreFoundInTheRepositories() {
        val setup = setup("dev").copy(repos = listOf("a", "b"), enabled = listOf("Beta", "Lost"))
        val (ids, missing) = setup.match(listOf(plugin("Beta", "2", "b"), plugin("Beta", "1", "a"), plugin("Other", "1", "a")))
        assertEquals(listOf("Beta@1"), ids)
        assertEquals(listOf("Lost"), missing)
        assertEquals(listOf("Beta"), setup("dev").enabled)
        assertEquals(listOf("Alpha@11") to listOf("Gamma"), setup("repo").match(listOf(plugin("Alpha", "11", "a"), plugin("Gamma", "9", "a"))))
        assertEquals("Copied 2 repositories and 1 plugin. Not in those repositories: Lost.", Setups.summary(setup, missing))
        assertEquals("Copied 1 repository, but couldn't read it yet. Its plugins follow once it can be read.", Setups.summary(setup("repo"), null))
        assertEquals("Copied 2 repositories, but couldn't read all of them yet. The other plugins follow once they can be read.", Setups.summary(setup, null))
    }
}
