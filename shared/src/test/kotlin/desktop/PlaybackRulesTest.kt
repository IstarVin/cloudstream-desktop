package desktop

import desktop.player.LinkExpiry
import desktop.player.Watched
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PlaybackRulesTest {
    @Test
    fun `a file that stops well before its end broke off`() {
        assertTrue(Watched.endedEarly(position = 480.0, duration = 1_440.0))
        assertTrue(Watched.endedEarly(position = 0.0, duration = 1_440.0))
    }

    @Test
    fun `a file that stops near its end is finished`() {
        assertFalse(Watched.endedEarly(position = 1_439.2, duration = 1_440.0))
        assertFalse(Watched.endedEarly(position = 1_296.0, duration = 1_440.0))
        // A live stream or a file without a length: its end is all there is to go by.
        assertFalse(Watched.endedEarly(position = 480.0, duration = 0.0))
    }

    @Test
    fun `links that stop working after a while are resolved again`() {
        val old = LinkExpiry.TTL_MS + 1
        assertTrue(LinkExpiry.renew(old, wanted = true, left = true))
        assertTrue(LinkExpiry.renew(old, wanted = false, left = false))
        // One that auto-play picked and that never played may just be a bad one; the next is tried first.
        assertFalse(LinkExpiry.renew(old, wanted = false, left = true))
    }

    @Test
    fun `fresh links are not resolved again`() {
        assertFalse(LinkExpiry.renew(LinkExpiry.TTL_MS, wanted = true, left = true))
        assertFalse(LinkExpiry.renew(0, wanted = true, left = false))
        assertFalse(LinkExpiry.renew(0, wanted = false, left = false))
    }
}
