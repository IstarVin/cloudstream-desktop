package desktop.player

/**
 * A speed that is held and may be locked on, by a finger on the player or by a remote's "speed" command. The web player
 * does the same in web-player.svelte.ts.
 */
class SpeedHold {
    /** The speed to go back to, or null while nothing is held or locked. */
    private var back: Double? = null
    private var held = 1.0
    var locked = false
        private set

    /**
     * Takes a `hold` (at [value]), `lock`, `unlock` or `release` while playing at [current], and returns the speed to
     * play at from now, or null to leave it as it is.
     */
    fun command(type: String?, value: Double?, current: Double): Double? {
        when (type) {
            "hold" -> {
                // Held again under a lock, or after a release that never arrived: the way back stays.
                if (back == null) back = current
                held = value ?: 2.0
                return held
            }
            "lock" -> locked = back != null
            "unlock" -> locked = false
            "release" -> if (!locked) return end()
            else -> throw IllegalArgumentException("type must be hold, lock, unlock or release")
        }
        return null
    }

    /** The player changed speed by itself: a lock at another speed is over. */
    fun changedElsewhere(speed: Double) {
        if (locked && speed != held) clear()
    }

    /** Lets go of everything, and returns the speed to go back to, if any. */
    fun end(): Double? = back.also { clear() }

    fun clear() {
        back = null
        locked = false
    }
}
