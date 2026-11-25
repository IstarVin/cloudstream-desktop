package desktop

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.newExtractorLink
import desktop.db.Database
import desktop.db.Store
import desktop.links.LinkService
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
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
            subtitleCallback(SubtitleFile("en", "https://cdn.example/$n.vtt"))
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

        // Done, but not purged before three TTLs; gone after.
        service.expire(old.created + LinkService.TTL * 3)
        assertNotNull(service.link(linkId))
        service.expire(old.created + LinkService.TTL * 3 + 1)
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
}
