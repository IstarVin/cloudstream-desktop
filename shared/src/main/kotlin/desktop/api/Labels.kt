package desktop.api

/** Labels saved with progress, so Continue Watching reads the same whichever player saved it. */
object Labels {
    /** "S1E3: Name", "E7", or the position when the provider numbers nothing. */
    fun episode(e: Episode, index: Int): String {
        val num = listOfNotNull(e.season?.let { "S$it" }, e.episode?.let { "E$it" }).joinToString("")
        return listOf(num, e.name.orEmpty()).filter { it.isNotBlank() }.joinToString(": ").ifBlank { "Episode ${index + 1}" }
    }

    /**
     * A label taken apart for a card that shows the two on lines of their own: "S1 E3" to "The Journey". The web player
     * saves " · " where [episode] has ": ". Cases shared with `web/src/lib/api.ts` in `testdata/episode-label-cases.json`.
     */
    fun split(label: String?): Pair<String?, String?> {
        val text = label?.takeUnless { it.isBlankInJs() } ?: return null to null
        val m = NUMBERED.matchEntire(text) ?: return null to text
        return listOf(m.groupValues[1], m.groupValues[2]).filter { it.isNotEmpty() }.joinToString(" ") to m.groupValues[3].takeUnless { it.isBlankInJs() }
    }

    /** What the web's `trim()` empties, which counts a no-break space that Kotlin doesn't. */
    private fun String.isBlankInJs() = all { it.isWhitespace() || it == '\u00a0' || it == '\ufeff' }

    private val NUMBERED = Regex("(?=[SE]\\d)(S\\d+)?(E\\d+)?(?:(?:: | · )(.*))?", RegexOption.DOT_MATCHES_ALL)
}
