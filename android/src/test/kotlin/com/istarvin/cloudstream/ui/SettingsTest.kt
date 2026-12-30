package com.istarvin.cloudstream.ui

import com.istarvin.cloudstream.data.PlayerPrefs
import com.istarvin.cloudstream.data.ServerSettings
import com.istarvin.cloudstream.data.json
import desktop.api.BrowserStatusDto
import desktop.api.DownloadToolsDto
import desktop.api.PluginDto
import desktop.api.PluginSourceDto
import desktop.api.Quality
import desktop.api.StatusDto
import desktop.api.SyncStatusDto
import desktop.player.SourceProfile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** What the settings say and how they save; the web UI's lib/settings follows the same rules. */
class SettingsTest {
    private fun plugin(enabled: Boolean, status: String) = PluginDto(status, status, 1, null, status, null, false, emptyList(), enabled, emptyList(), 0, emptyList())
    private fun source(repoUrls: List<String> = listOf("https://example.org/repo.json"), updates: List<String> = emptyList()) =
        PluginSourceDto("repo", "", false, repoUrls, updates = updates)

    @Test fun theListSaysWhatThisDeviceIsSetTo() {
        assertEquals("Pixel", generalSummary("Pixel", castHere = true).text)
        assertEquals("Pixel · Casting off", generalSummary("Pixel", castHere = false).text)
        assertEquals("115% · Dark box", subtitleSummary(PlayerPrefs(subtitleScale = 1.15f, subtitleBackground = true)).text)
        assertEquals("Seek 10 s · Hold for 1.5×", playerSummary(PlayerPrefs(holdSpeed = 1.5f), tv = false).text)
        assertEquals("Seek 10 s", playerSummary(PlayerPrefs(), tv = true).text)
    }

    @Test fun theListCountsPluginsUpdatesAndFailures() {
        val plugins = listOf(plugin(true, "loaded"), plugin(true, "error"), plugin(false, "disabled"))
        assertEquals(Summary("2 of 3 on · 1 update · 1 failed"), pluginsSummary(plugins, source(updates = listOf("loaded"))))
        assertEquals(Summary("None of 1 turned on", Tone.Warning), pluginsSummary(listOf(plugin(false, "disabled")), source()))
        assertEquals(Tone.Warning, pluginsSummary(emptyList(), source(repoUrls = emptyList())).tone)
    }

    @Test fun theListSaysWhatTheServerIsSetTo() {
        val s = ServerSettings(sourceProfile = 2, sourceProfiles = listOf(SourceProfile(2, "Anime")), downloadConcurrent = 2)
        assertEquals("Auto-play on · Offers to skip intros", autoplaySummary(s).text)
        assertEquals("Plays the best link", autoplaySummary(s.copy(autoplayNext = false, skipSegments = "off")).text)
        assertEquals("Auto-play off · Offers to skip intros", autoplaySummary(s.copy(autoplayBest = false, autoplayNext = false)).text)
        assertEquals(Summary("Anime"), prioritySummary(s, unsaved = false))
        assertEquals(Tone.Warning, prioritySummary(s, unsaved = true).tone)
        assertEquals("2 at once · With subtitles", downloadsSummary(s, null).text)
    }

    @Test fun theListWarnsAboutWhatTheServerCannotDo() {
        val s = ServerSettings()
        assertEquals(Summary("Needs yt-dlp and aria2c", Tone.Danger), downloadsSummary(s, DownloadToolsDto(enabled = true)))
        assertEquals("Wi-Fi only · 3 at once · With subtitles", downloadsSummary(s.copy(downloadWifiOnly = true), DownloadToolsDto(enabled = true, builtIn = true)).text)
        assertEquals("Turned off on the server", downloadsSummary(s, DownloadToolsDto()).text)
        val headless = StatusDto(building = false, plugins = 0, loaded = 0, providers = 0, mpvRunning = false, authed = true, loopback = false)
        assertEquals("Not available on this server", desktopPlayerSummary(s, headless).text)
        val chromium = BrowserStatusDto(true, "headless", "headless", "/usr/bin/chromium", null, null, emptyList(), listOf("a.example", "b.example"))
        assertEquals("Headless · Running · 2 saved checks", browserSummary(chromium).text)
        assertEquals(Tone.Danger, browserSummary(chromium.copy(executable = null)).tone)
        assertEquals(Summary("Can't reach Den", Tone.Danger), serversSummary("Den", 1, problem = true))
        assertEquals("Den · 2 servers saved", serversSummary("Den", 2, problem = false).text)
    }

    @Test fun theListSaysHowSyncIsDoing() {
        val joined = SyncStatusDto("joined", "https://hub.example")
        assertEquals("In step", syncSummary(joined).text)
        assertEquals("1 change to send", syncSummary(joined.copy(pending = 1)).text)
        assertEquals(Tone.Warning, syncSummary(joined.copy(error = "No answer")).tone)
        assertEquals("Connecting…", syncSummary(joined.copy(state = "choose")).text)
        assertEquals(Summary("Choose how to join", Tone.Warning), syncSummary(joined.copy(state = "choose", hub = emptyMap())))
        assertEquals("Not connected", syncSummary(SyncStatusDto("off")).text)
        assertEquals("Not available on this server", syncSummary(null).text)
        assertEquals("nothing yet", syncCounts(mapOf("position" to 3)))
        assertEquals(
            "1 title in the history, 4 watched episodes, 2 plugins turned on, source profiles",
            syncCounts(mapOf("history" to 1, "watched" to 4, "bookmark" to 0, "plugin" to 2, "profiles" to 1)),
        )
    }

    @Test fun theServerInTheAppListsOnlyThePagesItHas() {
        assertEquals(SettingsPage.entries, SettingsPage.entries.filter { it.listed(onDevice = false) })
        assertEquals(
            SettingsPage.entries - listOf(SettingsPage.DesktopPlayer, SettingsPage.Browser),
            SettingsPage.entries.filter { it.listed(onDevice = true) },
        )
        assertEquals("Servers", SettingsPage.Servers.titleFor(onDevice = true))
        assertEquals("Servers and sign-in", SettingsPage.Servers.titleFor(onDevice = false))
        assertEquals("Plugins", SettingsPage.Plugins.titleFor(onDevice = true))
    }

    @Test fun theListSpeaksOfNoCastingOrServerElsewhereOnTheServerInTheApp() {
        assertEquals("NSFW providers hidden", onDeviceGeneralSummary(showNsfw = false).text)
        assertEquals("NSFW providers shown", onDeviceGeneralSummary(showNsfw = true).text)
        assertEquals(Summary("This device"), serversSummary("This device", 0, problem = false, onDevice = true))
        assertEquals(Summary(DEVICE_NOT_ANSWERING, Tone.Danger), serversSummary("This device", 1, problem = true, onDevice = true))
    }

    @Test fun backLeavesAPluginThenItsRepositoryThenThePage() {
        val plugin = SettingsPlace(SettingsPage.Plugins, "https://a.test/repo.json", "Dulo@a")
        assertEquals(SettingsPlace(SettingsPage.Plugins, "https://a.test/repo.json"), plugin.parent)
        assertEquals(SettingsPlace(SettingsPage.Plugins), plugin.parent?.parent)
        assertNull(plugin.parent?.parent?.parent)
        // A plugin of the local extensions repo has no repository page in between.
        assertEquals(SettingsPlace(SettingsPage.Plugins), SettingsPlace(SettingsPage.Plugins, plugin = "Dulo").parent)
        assertEquals(plugin, SettingsPlace.of(SettingsRoute("plugins", "https://a.test/repo.json", "Dulo@a")))
        assertNull(SettingsPlace.of(SettingsRoute()))
        assertNull(SettingsPlace.of(SettingsRoute("gone")))
    }

    private val profile = SourceProfile(1, "Default", sourcePriorities = mapOf("Vidstream" to 3))

    @Test fun profileChangesCountEachValueOnce() {
        assertEquals(0, profileChanges(profile, listOf(profile)))
        val edited = profile.copy(
            name = "Anime", sourcePriorities = mapOf("Vidstream" to 4, "Doodstream" to 1), keywordPriorities = mapOf("x265" to 5), hideFailedSources = true,
        )
        assertEquals(5, profileChanges(edited, listOf(profile)))
        assertEquals(0, profileChanges(edited, emptyList()))
    }

    @Test fun theAutoPlayScoreIsAnEditLikeAnyOther() {
        val edited = profile.copy(autoPlayPriority = 15)
        assertEquals(1, profileChanges(edited, listOf(profile)))
        assertFalse(SourceProfile(autoPlayPriority = 15).isUsual)
        assertEquals(15, rebaseProfile(edited, profile, profile.copy(name = "Renamed")).autoPlayPriority)
        assertEquals(8, rebaseProfile(profile.copy(name = "Renamed"), profile, profile.copy(autoPlayPriority = 8)).autoPlayPriority)
        // Older servers refuse a profile with a field they don't know, so the usual score isn't sent.
        assertFalse("autoPlayPriority" in json.encodeToString(profile))
    }

    @Test fun aQualityPutBackToItsUsualPriorityIsNoChange() {
        val hd = Quality.entries.first { it.value == 1080 }
        assertEquals(1, profileChanges(profile.copy(qualityPriorities = mapOf(1080 to hd.defaultPriority + 1)), listOf(profile)))
        assertEquals(0, profileChanges(profile.copy(qualityPriorities = mapOf(1080 to hd.defaultPriority)), listOf(profile)))
    }

    @Test fun editsKeepTheirPlaceWhenTheProfileChangesElsewhere() {
        val saved = profile.copy(
            name = "Renamed elsewhere", sourcePriorities = mapOf("Vidstream" to 9, "Doodstream" to 2), qualityPriorities = mapOf(1080 to 77), hideNegativeSources = true,
        )
        assertEquals(saved, rebaseProfile(profile, profile, saved))
        val edited = profile.copy(sourcePriorities = profile.sourcePriorities + ("Mixdrop" to 5), hideFailedSources = true)
        val rebased = rebaseProfile(edited, profile, saved)
        assertEquals(saved.copy(sourcePriorities = saved.sourcePriorities + ("Mixdrop" to 5), hideFailedSources = true), rebased)
        assertEquals(2, profileChanges(rebased, listOf(saved)))
        // A source put back to normal stays out of the profile.
        assertEquals(mapOf("Doodstream" to 2), rebaseProfile(profile.copy(sourcePriorities = emptyMap()), profile, saved).sourcePriorities)
    }

    private fun ProfileDraft.vidstream(n: Int) = edit(this@SettingsTest.profile) { it.copy(sourcePriorities = it.sourcePriorities + ("Vidstream" to n)) }
    private val SourceProfile?.vidstream get() = this?.sourcePriorities?.get("Vidstream")

    @Test fun aDraftIsOnlyKeptWhileItDiffers() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        assertEquals(9, draft.profile.vidstream)
        draft.vidstream(3)
        assertNull(draft.profile)
        assertNull(draft.send())
    }

    @Test fun aSaveSendsTheEditsOnTopOfWhatIsStored() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        draft.edit(profile) { it.copy(name = "  ") }
        val other = SourceProfile(2, "Changed elsewhere", sourcePriorities = mapOf("Mixdrop" to 4))
        val stored = draft.send()!!(listOf(profile.copy(hideNegativeSources = true), other))
        assertEquals(listOf(profile.copy(name = "Profile 1", sourcePriorities = mapOf("Vidstream" to 9), hideNegativeSources = true), other), stored)
        assertTrue(draft.saving)
        assertNull("one save at a time", draft.send())
        draft.finish(succeeded = true, stored)
        assertFalse(draft.saving)
        assertNull(draft.profile)
    }

    @Test fun anEditMadeWhileTheProfileSavesIsStillThereAfterwards() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        val stored = draft.send()!!(listOf(profile))
        // Back to the value from before: nothing compared with that, but not with what is being stored.
        draft.vidstream(3)
        // Reading the settings meanwhile leaves it alone, whichever side of the save they are from.
        draft.rebase(listOf(profile))
        draft.rebase(stored)
        draft.finish(succeeded = true, stored)
        assertEquals(3, draft.profile.vidstream)
        assertEquals(1, profileChanges(draft.profile!!, stored))
    }

    @Test fun aRefusedSaveLeavesTheEditsAsTheyAre() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        draft.send()
        draft.discard()
        draft.finish(succeeded = false, listOf(profile))
        assertEquals(9, draft.profile.vidstream)
        draft.send()
        draft.vidstream(3)
        draft.finish(succeeded = false, listOf(profile))
        assertNull(draft.profile)
    }

    @Test fun aSourceBackAtItsUsualPriorityIsNoChange() {
        val stepped = profile.withSource("Mixdrop", 2, profile)
        assertEquals(1, profileChanges(stepped, listOf(profile)))
        assertEquals(profile, stepped.withSource("Mixdrop", 1, profile))
        assertEquals(emptyMap<String, Int>(), profile.withSource("Vidstream", 1, profile).sourcePriorities)
        // One that is saved at the usual value stays listed.
        val listed = profile.copy(sourcePriorities = mapOf("Mixdrop" to 1))
        assertEquals(listed, listed.withSource("Mixdrop", 2, listed).withSource("Mixdrop", 1, listed))
    }

    @Test fun sourcesThatCountTheSameShareALevel() {
        val levels = profile.copy(sourcePriorities = mapOf("Vidstream" to 4, "Mixdrop" to -5, "Doodstream" to 4)).levels()
        assertEquals(listOf(PriorityLevel(4, listOf("Doodstream", "Vidstream")), PriorityLevel(1, emptyList()), PriorityLevel(-5, listOf("Mixdrop"))), levels)
        assertEquals(listOf(PriorityLevel(1, listOf("Vidstream"))), profile.copy(sourcePriorities = mapOf("Vidstream" to 1)).levels())
        val many = profile.copy(sourcePriorities = (0..8).associate { "S$it" to it * 3 - 6 }).levels()
        assertEquals(10, many.size)
        assertEquals(listOf(18, 15, 12, 1, -6), many.folded(5).map { it.value })
        assertEquals(levels, levels.folded(5))
    }

    @Test fun startingOverCanBeUndoneUntilTheNextEdit() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        draft.reset(profile)
        assertTrue(draft.profile!!.isUsual)
        assertEquals(null, draft.replaced!!.from)
        // What another device changes meanwhile isn't undone with it.
        draft.rebase(listOf(profile.copy(hideNegativeSources = true)))
        draft.undo(profile)
        assertEquals(9, draft.profile.vidstream)
        assertTrue(draft.profile!!.hideNegativeSources)
        assertNull(draft.replaced)
        draft.reset(profile)
        draft.vidstream(2)
        assertNull(draft.replaced)
    }

    @Test fun aCopyTakesEverythingButTheNameAndCanBeUndone() {
        val anime = SourceProfile(2, "Anime", mapOf("Mixdrop" to 4), mapOf(1080 to 9), mapOf("x265" to 5), hideFailedSources = true, autoPlayPriority = 15)
        val draft = ProfileDraft()
        draft.edit(profile) { it.copy(name = "Movies") }
        draft.copy(profile, anime)
        assertEquals(anime.copy(id = 1, name = "Movies"), draft.profile)
        assertEquals("Anime", draft.replaced!!.from)
        draft.undo(profile)
        assertEquals(profile.copy(name = "Movies"), draft.profile)
        assertNull(draft.replaced)
        draft.copy(profile, anime)
        assertEquals(listOf(anime.copy(id = 1, name = "Movies"), anime), draft.send()!!(listOf(profile, anime)))
    }

    @Test fun editsGoWithAProfileThatIsDeletedElsewhere() {
        val draft = ProfileDraft()
        draft.vidstream(9)
        draft.rebase(emptyList())
        assertEquals("not read yet", 9, draft.profile.vidstream)
        draft.rebase(listOf(SourceProfile(2)))
        assertNull(draft.profile)
    }

    @Test fun choicesOfADeletedProfileGoToTheFirstOneLeft() {
        val s = ServerSettings(sourceProfile = 3, downloadSourceProfile = 1)
        assertEquals(listOf(2, 3) to (3 to 2), s.withoutProfile(1).let { it.sourceProfiles.map { p -> p.id } to (it.sourceProfile to it.downloadSourceProfile) })
        assertEquals(1 to 1, s.withoutProfile(3).let { it.sourceProfile to it.downloadSourceProfile })
        val last = ServerSettings(sourceProfiles = listOf(SourceProfile(1)))
        assertEquals("the last one stays", last, last.withoutProfile(1))
    }

    /** A server whose answers are released by hand, so a test decides what arrives when. */
    private class Server {
        var stored = ServerSettings()
        val sent = mutableListOf<Pair<JsonObject, CompletableDeferred<Unit>>>()
        val saver = SettingsSaver { patch ->
            val answer = CompletableDeferred<Unit>().also { sent += patch to it }
            answer.await()
            patch["autoplay_best"]?.let { stored = stored.copy(autoplayBest = it.jsonPrimitive.boolean) }
            patch["download_concurrent"]?.let { stored = stored.copy(downloadConcurrent = it.jsonPrimitive.int) }
            stored
        }
        fun answer(i: Int) = sent[i].second.complete(Unit)
        fun refuse(i: Int) = sent[i].second.completeExceptionally(IOException("offline"))
        fun CoroutineScope.autoplay(on: Boolean) = async { runCatching { saver.save("autoplay_best", JsonPrimitive(on)) { it.copy(autoplayBest = on) } } }
        fun CoroutineScope.atOnce(n: Int) = async { runCatching { saver.save("download_concurrent", JsonPrimitive(n)) { it.copy(downloadConcurrent = n) } } }
    }

    private fun onServer(test: suspend Server.(CoroutineScope) -> Unit) = runBlocking { Server().apply { saver.load { stored } }.test(this) }

    /** Lets everything that can run get to where it waits. */
    private suspend fun settle() = repeat(10) { yield() }

    @Test fun aChangeShowsBeforeTheServerAnswers() = onServer { scope ->
        val save = scope.autoplay(false)
        settle()
        assertFalse(saver.shown!!.autoplayBest)
        answer(0)
        assertTrue(save.await().isSuccess)
        assertFalse(saver.shown!!.autoplayBest)
    }

    @Test fun aRefusedChangeGoesBackToTheStoredValue() = onServer { scope ->
        val save = scope.autoplay(false)
        settle()
        refuse(0)
        assertTrue(save.await().isFailure)
        assertTrue(saver.shown!!.autoplayBest)
    }

    @Test fun changesGoOutOneAtATimeAndTheOnesWaitingStayShown() = onServer { scope ->
        val first = scope.autoplay(false)
        val second = scope.atOnce(5)
        settle()
        assertEquals(1, sent.size)
        answer(0)
        first.await()
        // The first answer still has the old number of downloads.
        assertEquals(5, saver.shown!!.downloadConcurrent)
        settle()
        answer(1)
        second.await()
        assertEquals(false to 5, saver.shown!!.let { it.autoplayBest to it.downloadConcurrent })
    }

    @Test fun aPartOfASettingIsSavedOnTopOfWhatTheServerHasByThen() = onServer { scope ->
        val first = scope.autoplay(false)
        val second = scope.async {
            saver.savePart("download_concurrent", { stored }, { JsonPrimitive(it.downloadConcurrent) }) { it.copy(downloadConcurrent = it.downloadConcurrent + 1) }
        }
        settle()
        val before = saver.shown!!.downloadConcurrent
        // Changed on another device while the first save is still out.
        stored = stored.copy(downloadConcurrent = 7)
        answer(0)
        first.await()
        settle()
        assertEquals(JsonPrimitive(8), sent[1].first["download_concurrent"])
        answer(1)
        second.await()
        assertEquals(ServerSettings().downloadConcurrent + 1 to 8, before to saver.shown!!.downloadConcurrent)
    }

    @Test fun anAnswerOvertakenByASaveIsDropped() = onServer { scope ->
        val late = CompletableDeferred<ServerSettings>()
        val reading = scope.async { saver.load { late.await() } }
        settle()
        val save = scope.autoplay(false)
        settle()
        answer(0)
        save.await()
        late.complete(ServerSettings())
        reading.await()
        assertFalse(saver.shown!!.autoplayBest)
    }
}
