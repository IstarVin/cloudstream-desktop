package desktop.device

import desktop.api.DownloadDto
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class DownloadRoundTest {
    private val round = DownloadRound()

    private fun episode(n: Int, status: String, done: Long = 0) = DownloadDto(
        id = n.toLong(), provider = "P", url = "show", data = "$n", title = "Harbor Lights", poster = "https://x/p.jpg", season = 2, episode = n,
        mode = "auto", status = status, bytesDone = done, bytesTotal = 100, speed = if (status == "downloading") 10 else 0,
        eta = (100 - done).takeIf { status == "downloading" }, created = 0, updated = 0,
    )

    private fun look(vararg all: DownloadDto, moving: Int = 0) = round.look(all.toList(), all.toList(), moving)
    private fun work(vararg all: DownloadDto, named: List<DownloadDto> = all.toList()) = DownloadWork.of(all.toList(), named, wifiOnly = true, round = round.ids.value)

    @Test fun countsWhatFinishedSinceTheQueueWasEmpty() {
        val before = episode(1, "done", 100)
        assertEquals(DownloadRest.Quiet(paused = false), look(before))
        look(before, episode(2, "downloading"), episode(3, "pending"))
        val now = arrayOf(before, episode(2, "done", 100), episode(3, "downloading", 50))
        assertEquals(DownloadRest.Going, look(*now))
        val work = checkNotNull(work(*now))
        assertEquals(1, work.finished)
        assertEquals(2, work.all)
        assertEquals(.75f, work.fraction)
        assertEquals("S2 E3", work.episodes)
        assertEquals(50, work.eta)
        assertNull(work.only)
    }

    @Test fun namesEpisodesOfOneTitleOnly() {
        val two = arrayOf(episode(5, "downloading", 20), episode(4, "resolving"))
        assertEquals("Harbor Lights", work(*two)?.title)
        assertEquals("S2 E4, E5", work(*two)?.episodes)
        // Not known for the one that loads its links.
        assertNull(work(*two)?.eta)
        val other = two[1].copy(url = "other", title = "Dune")
        assertNull(work(two[0], other)?.title)
        // One of them isn't to be named.
        val hidden = checkNotNull(work(*two, named = listOf(two[0])))
        assertNull(hidden.title); assertNull(hidden.episodes); assertNull(hidden.poster)
    }

    @Test fun aSingleOneCanBeCancelled() {
        val work = checkNotNull(work(episode(4, "downloading", 45)))
        assertEquals(4, work.only)
        assertEquals(.45f, work.fraction)
        assertNull(checkNotNull(work(episode(4, "downloading").copy(bytesTotal = 0))).fraction)
    }

    @Test fun goesOnAfterAPause() {
        look(episode(1, "downloading"), episode(2, "pending"), episode(3, "pending"))
        val paused = assertIs<DownloadRest.Paused>(look(episode(1, "done", 100), episode(2, "paused", 50), episode(3, "paused")))
        assertEquals(listOf(2L, 3L), paused.ids)
        assertEquals(1, paused.finished)
        assertEquals(.5f, paused.fraction)
        val again = arrayOf(episode(1, "done", 100), episode(2, "downloading", 50), episode(3, "pending"))
        assertEquals(DownloadRest.Going, look(*again))
        assertEquals(3, work(*again)?.all)
    }

    @Test fun saysOnceHowItEnded() {
        look(episode(1, "downloading"), episode(2, "pending"), episode(3, "pending"))
        val all = arrayOf(episode(1, "done", 100), episode(2, "done", 100), episode(3, "failed").copy(error = "No sources"))
        // Until they are where they belong.
        assertEquals(DownloadRest.Going, look(*all, moving = 1))
        val ended = assertIs<DownloadRest.Ended>(look(*all))
        assertEquals(2, ended.finished); assertEquals(1, ended.failed); assertEquals(200, ended.bytes); assertEquals(1, ended.first?.id)
        // The same again however often the queue is looked at, and nothing once they are deleted.
        assertEquals<DownloadRest>(ended, look(*all))
        assertEquals(DownloadRest.Quiet(paused = false), look(all[2]))
        // The next round starts anew.
        look(*all, episode(4, "downloading"))
        assertEquals(1, work(*all, episode(4, "downloading"))?.all)
    }

    @Test fun whatIsReadyStaysSoWhenTheNextOneIsStopped() {
        look(episode(1, "downloading"))
        val ready = episode(1, "done", 100)
        assertIs<DownloadRest.Ended>(look(ready))
        look(ready, episode(2, "downloading"))
        assertEquals(DownloadRest.Quiet(paused = false, kept = true), look(ready, episode(2, "stopped")))
        assertEquals(DownloadRest.Quiet(paused = false), look(episode(2, "stopped")))
    }

    @Test fun aStoppedOneLeavesNothingToSay() {
        look(episode(1, "downloading"))
        assertEquals(DownloadRest.Quiet(paused = false), look(episode(1, "stopped")))
    }

    @Test fun whatWasPausedBeforeIsOnlyMentioned() {
        assertEquals(DownloadRest.Quiet(paused = true), look(episode(1, "paused", 50)))
    }

    @Test fun aHiddenOneIsNotNamedWhenItIsReady() {
        round.look(listOf(episode(1, "downloading")), emptyList(), 0)
        val ended = assertIs<DownloadRest.Ended>(round.look(listOf(episode(1, "done", 100)), emptyList(), 0))
        assertNull(ended.title); assertNull(ended.poster)
        assertEquals(1, ended.first?.id)
    }
}
