package com.istarvin.cloudstream.player

import androidx.media3.common.C
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

class MkvIndexTest {
    private lateinit var dir: File
    private val mkv = MkvIndexTest::class.java.getResourceAsStream("/clusters.mkv")!!.readBytes()

    @Before fun setUp() { dir = Files.createTempDirectory("chunks").toFile() }
    @After fun tearDown() { dir.deleteRecursively() }

    /** Appends the fixture [step] bytes at a time, scanning after each, as a download would. */
    private fun fill(store: ChunkStore, index: MkvIndex, step: Int) {
        var at = 0
        while (at < mkv.size) {
            val n = minOf(step, mkv.size - at)
            store.append(mkv, at, n)
            index.scan()
            at += n
        }
    }

    @Test fun storeReadsAcrossChunksAndEvictsWholeChunks() {
        val store = ChunkStore(dir, chunkSize = 100)
        val data = ByteArray(450) { it.toByte() }
        store.append(data, 0, 450)
        val out = ByteArray(300)
        assertEquals(300, store.read(120, out, 0, 300))
        assertTrue(out.indices.all { out[it] == data[120 + it] })
        assertEquals(0, store.read(450, out, 0, 10))

        store.evictBefore(250)
        assertEquals(200L, store.start)
        assertEquals(listOf("c2", "c3", "c4"), dir.list()!!.sorted())
        assertEquals(50, store.read(200, out, 0, 50))
        try {
            store.read(199, out, 0, 1)
            fail("Evicted bytes must not be readable")
        } catch (_: IOException) {
        }
    }

    @Test fun storeKeepsTheHeadThroughEviction() {
        val store = ChunkStore(dir, chunkSize = 100)
        val data = ByteArray(600) { it.toByte() }
        store.append(data, 0, 600)
        store.keepHead = 150 // rounds up to two chunks
        store.evictBefore(450)
        assertEquals(400L, store.start)
        assertEquals(listOf("c0", "c1", "c4", "c5"), dir.list()!!.sorted())
        val out = ByteArray(200)
        assertEquals(200, store.read(0, out, 0, 200))
        assertTrue(out.indices.all { out[it] == data[it] })
        assertEquals(100, store.read(400, out, 0, 100))
        try {
            store.read(250, out, 0, 1)
            fail("Evicted bytes must not be readable")
        } catch (_: IOException) {
        }
    }

    @Test fun storeSurvivesAnInterruptedThread() {
        // ExoPlayer cancels a load by interrupting its thread; that must not break the chunk files.
        val store = ChunkStore(dir, chunkSize = 100)
        val data = ByteArray(150) { it.toByte() }
        Thread.currentThread().interrupt()
        try {
            store.append(data, 0, 150)
            assertEquals(150, store.read(0, ByteArray(150), 0, 150))
        } finally {
            Thread.interrupted()
        }
        store.append(data, 0, 50)
        val out = ByteArray(200)
        assertEquals(200, store.read(0, out, 0, 200))
        assertEquals(data[10], out[160])
    }

    @Test fun indexRecordsTheFirstCluster() {
        val store = ChunkStore(dir).also { it.append(mkv, 0, mkv.size) }
        val index = MkvIndex(store).also { it.scan() }
        assertEquals(index.snapshot().first().offset, index.firstCluster)
    }

    @Test fun indexesEveryKeyframeClusterWhetherFedAtOnceOrInPieces() {
        val whole = ChunkStore(File(dir, "a")).also { it.append(mkv, 0, mkv.size) }
        val wholeIndex = MkvIndex(whole).also { it.scan() }
        val expected = wholeIndex.snapshot()

        for (step in listOf(1000, 4096, 777)) {
            val store = ChunkStore(File(dir, "s$step"))
            val index = MkvIndex(store)
            fill(store, index, step)
            assertEquals("step $step", expected, index.snapshot())
        }

        // The fixture has a keyframe every second; each indexed cluster opens with one, at the offset of its header.
        assertTrue("clusters indexed: $expected", expected.size >= 4)
        assertEquals(0L, expected.first().timeUs)
        expected.forEach { p ->
            assertEquals("time $p is a whole second", 0L, p.timeUs % 1_000_000)
            assertEquals(listOf<Byte>(0x1F, 0x43, 0xB6.toByte(), 0x75), mkv.slice(p.offset.toInt() until p.offset.toInt() + 4))
        }
        assertEquals(expected.sortedBy { it.timeUs }, expected)
        assertEquals(expected.map { it.offset }.sorted(), expected.map { it.offset })
        assertEquals(8_000_000.0, wholeIndex.durationUs.toDouble(), 100_000.0)
    }

    @Test fun indexGrowsWithTheDownload() {
        val store = ChunkStore(dir)
        val index = MkvIndex(store)
        val seen = ArrayList<Int>()
        var at = 0
        while (at < mkv.size) {
            val n = minOf(5000, mkv.size - at)
            store.append(mkv, at, n)
            index.scan()
            seen.add(index.snapshot().size)
            at += n
        }
        assertEquals(seen.sorted(), seen)
        assertTrue(seen.first() < seen.last())
    }

    @Test fun seekMapClampsToTheNewestClusterAndHidesEvictedOnes() {
        val store = ChunkStore(dir, chunkSize = 16 * 1024)
        val index = MkvIndex(store)
        fill(store, index, 4096)
        val points = index.snapshot()
        val map = GrowingSeekMap(index, store, C.TIME_UNSET)
        assertTrue(map.isSeekable)

        val second = points[1]
        assertEquals(second.offset, map.getSeekPoints(second.timeUs + 10).first.position)
        assertEquals(second.timeUs, map.getSeekPoints(second.timeUs + 10).first.timeUs)
        assertEquals(points[2].offset, map.getSeekPoints(second.timeUs + 10).second.position)

        // Past the end of the index: the newest cluster, to buffer until the download gets there.
        assertEquals(points.last().offset, map.getSeekPoints(999_000_000).first.position)

        // Before the first: the first.
        assertEquals(points.first().offset, map.getSeekPoints(-1).first.position)

        // Once the start is evicted, clusters in it aren't offered.
        store.evictBefore(store.written / 2)
        val offered = map.getSeekPoints(0).first.position
        assertTrue("offered $offered after evicting to ${store.start}", offered >= store.start + store.chunkSize)
    }
}
