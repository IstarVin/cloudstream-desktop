package desktop

import desktop.api.LinkDto
import desktop.config.Settings
import desktop.db.Database
import desktop.links.LinkRanking
import desktop.player.AutoPlay
import desktop.player.SourceProfile
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SourceProfileTest {
    @Serializable
    data class CaseLink(val id: String, val source: String, val quality: Int, val priority: Int, val name: String = id)
    @Serializable
    data class Case(val name: String, val profile: SourceProfile, val links: List<CaseLink>, val expected: List<String>, val autoPlay: Boolean? = null)
    @Serializable
    data class Cases(val cases: List<Case>)

    @Test
    fun rankingAndPrioritiesMatchTheWeb() {
        val cases = Json.decodeFromString<Cases>(File("../testdata/source-priority-cases.json").readText()).cases
        for (case in cases) {
            val links = case.links.mapIndexed { i, l ->
                assertEquals(l.priority, case.profile.priority(l.source, l.quality, l.name), case.name)
                LinkDto(l.id, l.source, l.name, l.quality, "", "M3U8", false, true, false, "", i)
            }
            assertEquals(case.expected, links.sortedWith(LinkRanking.comparator(case.profile)).map { it.id }, case.name)
            case.autoPlay?.let { assertEquals(it, AutoPlay.ready(fallback = false, done = false, links.maxOf(case.profile::priority), case.profile), case.name) }
            val unsupported = links.first().copy(id = "drm", playable = false)
            assertEquals("drm", (links + unsupported).sortedWith(LinkRanking.comparator(case.profile)).last().id)
        }
    }

    @Test
    fun filtersKeepCurrentLinksAndTreatZeroAsVisible() {
        val profile = SourceProfile(hideFailedSources = true, hideNegativeSources = true)
        assertFalse(profile.visible("bad", 10, setOf("bad"), null))
        assertFalse(profile.visible("negative", -1, emptySet(), null))
        assertTrue(profile.visible("zero", 0, emptySet(), null))
        assertTrue(profile.visible("current", -10, setOf("current"), "current"))
        assertTrue(SourceProfile().visible("bad", -10, setOf("bad"), null))
    }

    @Test
    fun autoPlayStartsAtPriorityTen() {
        fun ready(priority: Int) = AutoPlay.ready(fallback = false, done = false, bestPriority = priority, profile = SourceProfile())
        assertFalse(ready(9))
        assertTrue(ready(10))
        assertTrue(ready(11))
    }

    @Test
    fun settingsExposeDefaultsAndPersistIsolatedProfilesAndSelection() {
        val file = File(createTempDirectory().toFile(), "profiles.db")
        val settings = Settings(Database(file), emptyMap())
        val defaults = settings.all()[Settings.SOURCE_PROFILES]!!.jsonArray
        assertEquals(3, defaults.size)
        assertEquals(JsonPrimitive("Profile 1"), defaults[0].jsonObject["name"])
        assertEquals(JsonObject(emptyMap()), defaults[0].jsonObject["sourcePriorities"])
        assertEquals(JsonPrimitive(false), defaults[0].jsonObject["hideNegativeSources"])
        assertEquals(JsonObject(emptyMap()), defaults[0].jsonObject["keywordPriorities"])
        val profiles = SourceProfile.defaults().map { if (it.id == 2) it.copy(name = "Low data", sourcePriorities = mapOf("A" to 15), keywordPriorities = mapOf("x265" to 4), hideNegativeSources = true) else it }
        settings.update(JsonObject(mapOf(
            Settings.SOURCE_PROFILES to Json.encodeToJsonElement(profiles),
            Settings.SOURCE_PROFILE to JsonPrimitive(2),
        )))
        val reloaded = Settings(Database(file), emptyMap())
        assertEquals("Low data", reloaded.activeSourceProfile().name)
        assertEquals(20, reloaded.activeSourceProfile().priority("A", 720))
        assertEquals(6, reloaded.sourceProfiles().first().priority("A", 720))
        assertEquals(24, reloaded.activeSourceProfile().priority("A", 720, "720p BluRay x265"))
        assertEquals(mapOf("x265" to 4), reloaded.activeSourceProfile().keywordPriorities)
    }

    private fun Settings.patch(vararg values: Pair<String, Any>) = update(JsonObject(values.associate { (key, value) ->
        @Suppress("UNCHECKED_CAST")
        key to if (value is Int) JsonPrimitive(value) else Json.encodeToJsonElement(value as List<SourceProfile>)
    }))

    @Test
    fun aProfileIsAddedAndChosenInOnePatch() {
        val settings = Settings(Database(File(createTempDirectory().toFile(), "profiles.db")), emptyMap())
        val added = SourceProfile.new(settings.sourceProfiles())
        assertEquals(SourceProfile(4, "Profile 4"), added)
        settings.patch(Settings.SOURCE_PROFILE to 4, Settings.SOURCE_PROFILES to settings.sourceProfiles() + added)
        assertEquals(added, settings.activeSourceProfile())
        assertEquals(1, settings.downloadSourceProfile().id)
    }

    @Test
    fun choicesOfADeletedProfileGoToTheFirstOneForGood() {
        val settings = Settings(Database(File(createTempDirectory().toFile(), "profiles.db")), emptyMap())
        val changed = mutableListOf<String>()
        settings.patch(Settings.SOURCE_PROFILE to 3, Settings.DOWNLOAD_SOURCE_PROFILE to 1)
        settings.onChange { changed += it }
        settings.patch(Settings.SOURCE_PROFILES to listOf(SourceProfile(2), SourceProfile(3)))
        assertEquals(3, settings.activeSourceProfile().id)
        assertEquals(2, settings.downloadSourceProfile().id)
        assertEquals(listOf(Settings.SOURCE_PROFILES, Settings.DOWNLOAD_SOURCE_PROFILE), changed)
        settings.patch(Settings.SOURCE_PROFILES to listOf(SourceProfile(2)))
        assertEquals(2, settings.activeSourceProfile().id)
        // Its id is used again.
        settings.patch(Settings.SOURCE_PROFILES to listOf(SourceProfile(2), SourceProfile(3)))
        assertEquals(2, settings.activeSourceProfile().id)
        assertEquals(JsonPrimitive(2), settings.all()[Settings.SOURCE_PROFILE])
    }

    @Test
    fun theAutoPlayPriorityIsStoredAndLeftOutAtItsDefault() {
        val settings = Settings(Database(File(createTempDirectory().toFile(), "profiles.db")), emptyMap())
        settings.patch(Settings.SOURCE_PROFILES to listOf(SourceProfile(1, autoPlayPriority = 15), SourceProfile(2)))
        assertEquals(listOf(15, 10), settings.sourceProfiles().map { it.autoPlayPriority })
        // Servers from before it refuse a profile that names it.
        val sent = settings.all()[Settings.SOURCE_PROFILES]!!.jsonArray.map { it.jsonObject["autoPlayPriority"] }
        assertEquals(listOf(JsonPrimitive(15), null), sent)
    }

    @Test
    fun profilesStoredBeforeKeywordsStillLoad() {
        val old = Json.decodeFromString<SourceProfile>("""{"id":3,"name":"Old","sourcePriorities":{"A":2},"qualityPriorities":{},"hideFailedSources":false,"hideNegativeSources":false}""")
        assertEquals(emptyMap(), old.keywordPriorities)
        assertEquals(7, old.priority("A", 720, "x265"))
    }

    @Test
    fun invalidPatchesCannotPartiallyChangeSelection() {
        val settings = Settings(Database(File(createTempDirectory().toFile(), "profiles.db")), emptyMap())
        val invalid = listOf(
            emptyList(),
            (1..SourceProfile.MAX_COUNT + 1).map { SourceProfile(it) },
            SourceProfile.defaults().map { it.copy(id = it.id - 1) },
            SourceProfile.defaults().map { it.copy(id = 1) },
            SourceProfile.defaults().map { it.copy(name = " ") },
            SourceProfile.defaults().map { it.copy(sourcePriorities = mapOf("A" to 1001)) },
            SourceProfile.defaults().map { it.copy(autoPlayPriority = 1001) },
            SourceProfile.defaults().map { it.copy(qualityPriorities = mapOf(999 to 2)) },
            SourceProfile.defaults().map { it.copy(keywordPriorities = mapOf("x265" to 1001)) },
            SourceProfile.defaults().map { it.copy(keywordPriorities = mapOf(" " to 1)) },
            SourceProfile.defaults().map { it.copy(keywordPriorities = (1..SourceProfile.MAX_KEYWORDS + 1).associate { n -> "k$n" to 1 }) },
        )
        for (profiles in invalid) {
            assertFailsWith<IllegalArgumentException> {
                settings.update(JsonObject(mapOf(Settings.SOURCE_PROFILE to JsonPrimitive(2), Settings.SOURCE_PROFILES to Json.encodeToJsonElement(profiles))))
            }
            assertEquals(1, settings.activeSourceProfile().id)
        }
        for (id in listOf(JsonPrimitive(0), JsonPrimitive(4), JsonPrimitive(1.5), JsonPrimitive("2"))) {
            assertFailsWith<IllegalArgumentException> { settings.update(JsonObject(mapOf(Settings.SOURCE_PROFILE to id))) }
        }
    }
}
