package desktop

import desktop.player.AutoPlay
import desktop.player.SourceProfile
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AutoPlayTest {
    private fun ready(bestPriority: Int, done: Boolean = false, fallback: Boolean = false, profile: SourceProfile = SourceProfile()) =
        AutoPlay.ready(fallback, done, bestPriority, profile)

    @Test
    fun keepsWaitingUntilALinkReachesPriorityTen() {
        assertFalse(ready(0), "nothing yet")
        assertFalse(ready(9), "no matter how many low-priority links are in")
        assertTrue(ready(10))
    }

    @Test
    fun aProfileCanSetItsOwnPriority() {
        val patient = SourceProfile(autoPlayPriority = 15)
        assertFalse(ready(14, profile = patient))
        assertTrue(ready(15, profile = patient))
        assertTrue(ready(3, done = true, profile = patient))
        assertTrue(ready(-2, profile = SourceProfile(autoPlayPriority = -2)))
    }

    @Test
    fun takesTheBestOnceEveryLinkIsInOrOnFallback() {
        assertTrue(ready(3, done = true))
        assertTrue(ready(3, fallback = true))
    }
}
