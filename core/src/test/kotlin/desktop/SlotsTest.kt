package desktop

import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.SearchResponse
import desktop.api.Catalog
import desktop.db.Database
import desktop.db.Store
import desktop.plugins.ModuleInfo
import desktop.plugins.PluginHost
import desktop.plugins.Slots
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SlotsTest {
    private val now = AtomicInteger()
    private val most = AtomicInteger()

    private suspend fun work(ms: Long) {
        most.accumulateAndGet(now.incrementAndGet(), ::maxOf)
        try { delay(ms) } finally { now.decrementAndGet() }
    }

    @Test
    fun onlySoManyGoAtOnce() = runBlocking {
        val slots = Slots(3, 60_000)
        List(12) { async { slots.use { work(20) } } }.awaitAll()
        assertEquals(3, most.get())
    }

    @Test
    fun aSlowOneGoesOnWithoutItsSlot() = runBlocking {
        val slots = Slots(1, 100)
        val slow = CompletableDeferred<Unit>()
        val first = async { slots.use { slow.await(); "slow" } }
        withTimeout(5_000) { assertEquals("next", slots.use { "next" }) }
        slow.complete(Unit)
        assertEquals("slow", first.await())
        // The slot came back once, not twice.
        List(6) { async { slots.use { work(20) } } }.awaitAll()
        assertEquals(1, most.get())
    }

    @Test
    fun failedAndCancelledOnesGiveTheirSlotBack() = runBlocking {
        val slots = Slots(1, 60_000)
        assertFailsWith<IllegalStateException> { slots.use { error("no") } }
        val held = launch { slots.use { awaitCancellation() } }
        delay(20)
        val queued = launch { slots.use { error("its turn never came") } }
        delay(20)
        queued.cancelAndJoin()
        held.cancelAndJoin()
        withTimeout(5_000) { slots.use { } }
    }

    @Test
    fun aSearchAsksEveryProviderButNotAllAtOnce() = runBlocking {
        val providers = List(10) { i ->
            val api = object : MainAPI() {
                override var name = "P$i"
                override var mainUrl = "https://p$i.example"
                override suspend fun search(query: String): List<SearchResponse> { work(if (i == 0) 400 else 20); return emptyList() }
            }
            PluginHost.Provider(api, PluginHost.Record(ModuleInfo(api.name, 1, null, null, emptyList(), null, 1)))
        }
        val store = Store(Database(File(createTempDirectory().toFile(), "test.db")))
        val catalog = Catalog({ providers }, { null }, { _, _ -> }, { null }, store, searches = Slots(2, 60_000))
        val answered = CopyOnWriteArrayList<String>()
        catalog.search("dune", null, nsfw = false) { provider, _, error -> assertEquals(null, error); answered += provider }
        assertEquals(providers.map { it.id }.toSet(), answered.toSet())
        assertEquals(10, answered.size)
        assertEquals("P0", answered.last(), "the others don't wait for a slow one")
        assertEquals(2, most.get())
    }
}
