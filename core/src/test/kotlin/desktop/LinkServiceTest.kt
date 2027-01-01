package desktop

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import desktop.api.NotFound
import desktop.db.Database
import desktop.db.LinkStat
import desktop.db.Store
import desktop.links.LinkService
import desktop.links.LinkSet
import desktop.links.LocalMedia
import desktop.download.PlainFile
import desktop.api.SubtitleFormat
import desktop.links.ResolvedLink
import desktop.links.ResolvedSubtitle
import desktop.links.readSubtitle
import desktop.player.SourceProfile
import desktop.player.SubtitlePreference
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class LinkServiceTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val store = Store(Database(File(createTempDirectory().toFile(), "test.db")))
    private val service = LinkService(scope, store) { _, _ -> }

    @AfterTest
    fun stop() = scope.cancel()

    /** Emits a link and a subtitle per call, then waits for [gate] of that call before emitting a late link and finishing. */
    private class GatedApi : MainAPI() {
        override var name = "Gate"
        val calls = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        private val gates = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()
        fun gate(call: Int) = gates.getOrPut(call) { CompletableDeferred() }
        override suspend fun loadLinks(
            data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit,
        ): Boolean {
            val n = calls.incrementAndGet()
            subtitleCallback(newSubtitleFile("en", "https://cdn.example/$n.vtt"))
            callback(newExtractorLink("S", "S", "https://cdn.example/$n.m3u8", ExtractorLinkType.M3U8))
            if (n == 1) started.complete(Unit)
            gate(n).await()
            callback(newExtractorLink("S", "S", "https://cdn.example/late$n.m3u8", ExtractorLinkType.M3U8))
            return true
        }
    }

    private fun provider(api: MainAPI) =
        PluginHost.Provider(api, PluginHost.Record(ModuleInfo("Gate", 1, null, null, emptyList(), null, 1)))

    private fun <T> eventually(block: () -> T?): T = runBlocking {
        withTimeout(5_000) {
            var v = block()
            while (v == null) { kotlinx.coroutines.delay(10); v = block() }
            v
        }
    }

    @Test
    fun downloadedCopyIsTheFirstLinkAndAppearsInASetMadeBeforeTheDownloadFinished() {
        val api = GatedApi()
        val p = provider(api)
        var media: LocalMedia? = null
        service.local = { provider, data -> media.takeIf { provider == p.id && data == "ep1" } }

        val before = service.resolve(p, "ep1")
        runBlocking { withTimeout(5_000) { api.started.await() } }
        assertTrue(before.links.none { it.link.source == SourceProfile.DOWNLOADED_SOURCE })

        // The download finishes while the five-minute set is still cached: asking again picks it up, once.
        media = LocalMedia("http://127.0.0.1:1/api/downloads/7/file", 1080, mapOf("X-Test" to "1"))
        assertSame(before, service.resolve(p, "ep1"))
        assertSame(before, service.resolve(p, "ep1"))
        val local = before.links.single { it.link.source == SourceProfile.DOWNLOADED_SOURCE }
        assertTrue(local.playable)
        assertFalse(local.proxied)
        assertEquals("http://127.0.0.1:1/api/downloads/7/file", local.link.url)
        assertEquals(1080, local.link.quality)
        assertEquals("1", local.link.headers["X-Test"])
        assertSame(local, service.link(local.id))

        // Whatever the profile says about the plugin's sources, the downloaded copy ranks first, then the remote links.
        val picky = SourceProfile(sourcePriorities = mapOf("S" to 500))
        assertEquals(local.id, service.ranked(before, picky).first().id)
        assertEquals(local.id, service.ranked(before).first().id)

        // A set made after the download finished has it as link 0, before anything the plugin returns.
        val fresh = service.resolve(p, "ep1", fresh = true)
        assertSame(local.link.url, fresh.links.first().link.url)
        assertEquals(0, fresh.links.first().order)
        assertNull(service.resolve(p, "ep2").links.firstOrNull { it.link.source == SourceProfile.DOWNLOADED_SOURCE })
    }

    @Test
    fun replacedSetKeepsRunningAndIsPurgedOnlyAfterItIsDoneAndExpired() {
        val api = GatedApi()
        val p = provider(api)
        val old = service.resolve(p, "ep1")
        runBlocking { withTimeout(5_000) { api.started.await() } }
        val linkId = eventually { old.links.firstOrNull() }.id
        val subId = eventually { old.subtitles.firstOrNull() }.id

        val replacement = service.resolve(p, "ep1", fresh = true)
        assertNotSame(old, replacement)
        assertSame(replacement, service.existing("Gate", "ep1"))

        // Consumers of the old set (the player session, open streams) keep getting its links.
        assertFalse(old.done)
        assertTrue(old.job.isActive)
        api.gate(1).complete(Unit)
        eventually { old.takeIf { it.done && it.links.size == 2 } }
        assertNotNull(service.link(linkId))
        assertNotNull(service.subtitle(subId))

        // Done, but not purged for half a day; gone after.
        service.expire(old.created + 12 * 3600_000L)
        assertNotNull(service.link(linkId))
        service.expire(old.created + 12 * 3600_000L + 1)
        assertNull(service.link(linkId))
        assertNull(service.subtitle(subId))
    }

    @Test
    fun replacedSetIsNotPurgedWhileItIsStillLoading() {
        val api = GatedApi()
        val p = provider(api)
        val old = service.resolve(p, "ep3")
        runBlocking { withTimeout(5_000) { api.started.await() } }
        val linkId = eventually { old.links.firstOrNull() }.id
        service.resolve(p, "ep3", fresh = true)
        service.expire(old.created + LinkService.TTL * 10)
        assertNotNull(service.link(linkId), "not done yet")
    }

    @Test
    fun reusedSetIsNotRetired() {
        val api = GatedApi()
        val p = provider(api)
        val first = service.resolve(p, "ep2")
        runBlocking { withTimeout(5_000) { api.started.await() } }
        val firstLink = eventually { first.links.firstOrNull() }.id
        assertSame(first, service.resolve(p, "ep2"))
        assertEquals(1, api.calls.get())
        assertNotNull(service.link(firstLink))
    }

    @Test
    fun `a local-only set offers just the download and finishes`() {
        assertNull(service.resolveLocal("Gone", "ep1"), "nothing downloaded")
        service.local = { p, d -> LocalMedia("http://127.0.0.1:1/api/downloads/7/file", 720, mapOf("h" to "v")).takeIf { p == "Gone" && d == "ep1" } }
        val set = assertNotNull(service.resolveLocal("Gone", "ep1"))
        assertTrue(set.done)
        assertEquals(1, set.links.size)
        val link = set.links.single()
        assertEquals(SourceProfile.DOWNLOADED_SOURCE, link.link.source)
        assertTrue(link.playable)
        assertSame(link, service.link(link.id), "/api/stream?link= can find it")
        assertNull(service.existing("Gone", "ep1"), "not registered, so a later resolve with the plugin back runs normally")
        assertNull(service.resolveLocal("Gone", "ep2"))
    }

    @Test
    fun `subtitles saved with a download are offered with it and read from disk`() {
        val file = File(createTempDirectory().toFile(), "Ep.English.srt").apply { writeText("1\n00:00:01,000 --> 00:00:02,000\nHi\n") }
        service.local = { _, _ -> LocalMedia("http://127.0.0.1:1/api/downloads/7/file", 720, emptyMap(), listOf("English (Dulo)" to PlainFile(file))) }
        val set = assertNotNull(service.resolveLocal("Gone", "ep1"))
        val sub = set.subtitles.single()
        assertSame(sub, service.subtitle(sub.id), "/api/subtitle?id= can find it")
        // Players show the subtitles of the link's own source first, and don't wait for the other links with them.
        val copy = set.links.single().link
        assertEquals(listOf("English (Dulo) (Downloaded)"), SubtitlePreference.order(listOf("English", sub.sub.lang), copy.source, copy.name, done = false) { it })
        assertTrue(SubtitlePreference.preferredLanguage(sub.sub.lang))

        val (format, bytes) = runBlocking { readSubtitle(sub, OkHttpClient()) }
        assertEquals(SubtitleFormat.SRT, format)
        assertEquals(file.readText(), String(bytes))
        assertTrue(file.delete())
        assertFailsWith<NotFound> { runBlocking { readSubtitle(sub, OkHttpClient()) } }
    }

    /** A film plays far longer than its links are offered. A subtitle or another source picked near its end still has to be found. */
    @Test
    fun whatAPlayerShowsCanBePickedLongAfterTheListIsTooOld() {
        val api = GatedApi().apply { gate(1).complete(Unit) }
        val set = service.resolve(provider(api), "ep1")
        eventually { set.takeIf { it.done } }
        val sub = set.subtitles.single()
        sub.cached = SubtitleFormat.VTT to "WEBVTT".toByteArray()

        service.expire(set.created + LinkService.TTL * 3)
        assertSame(set, service.existing("Gate", "ep1"))
        assertNotNull(sub.cached)
        service.expire(set.created + LinkService.TTL * 3 + 1)
        assertNull(service.existing("Gate", "ep1"), "not offered again")
        assertNull(sub.cached, "the text isn't kept that long")
        assertSame(sub, service.subtitle(sub.id))
        assertSame(set.links.first(), service.link(set.links.first().id))
        service.expire(set.created + 12 * 3600_000L + 1)
        assertNull(service.subtitle(sub.id))
        assertNull(service.link(set.links.first().id))
    }

    @Test
    fun playersAskingAtOnceShareOneSet() {
        val api = GatedApi()
        val p = provider(api)
        val callers = 8
        repeat(50) { round ->
            val barrier = CyclicBarrier(callers)
            val sets = ConcurrentHashMap.newKeySet<LinkSet>()
            List(callers) { thread { barrier.await(); sets += service.resolve(p, "ep$round").also { it.job.isActive } } }.forEach { it.join() }
            assertEquals(1, sets.size, "round $round")
        }
        eventually { api.calls.get().takeIf { it >= 50 } }
        assertEquals(50, api.calls.get())
    }

    @Test
    fun anOldLinkThatFailsIsNotHeldAgainstItsSource() {
        val link = runBlocking { newExtractorLink("S", "S", "https://cdn.example/1.m3u8", ExtractorLinkType.M3U8) }
        val old = ResolvedLink("a", "Gate", link, null, 0, System.currentTimeMillis() - LinkService.TTL - 1_000)
        val new = ResolvedLink("b", "Gate", link, null, 0)
        service.report(old, success = false)
        assertNull(store.linkStats("Gate")["S"])
        service.report(new, success = false)
        service.report(old, success = true)
        assertEquals(LinkStat(1, 1), store.linkStats("Gate")["S"])
    }

    /** OkHttp only unpacks what it asked for itself. */
    @Test
    fun subtitlesAreNotAskedForPackedTheWayABrowserDoes() {
        var asked: String? = null
        LocalServer { ex -> asked = ex.requestHeaders.getFirst("Accept-Encoding"); ex.respond(200, "WEBVTT\n", "text/vtt") }.use { host ->
            val sub = ResolvedSubtitle("s", runBlocking { newSubtitleFile("en", "${host.url}/en.vtt") { headers = mapOf("accept-encoding" to "gzip, br") } })
            assertEquals("WEBVTT\n", runBlocking { readSubtitle(sub, OkHttpClient()) }.second.decodeToString())
        }
        assertEquals("gzip", asked)
    }
}
