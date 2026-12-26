package desktop.links

/**
 * Works the `BaseURL`s of a DASH manifest into its addresses. The rest of the proxy looks at one address at a time, and players
 * resolve what the proxy makes of it against whatever `BaseURL` is left, so afterwards each `Representation` either has whole
 * segment addresses and no `BaseURL`, or, when the `BaseURL` is the media file itself, that one with its whole address.
 *
 * On the text, like the other changes to manifests, so all else in it stays as it is.
 */
internal class MpdBaseUrls private constructor(private val mpd: String, address: String) {
    private class Element(val name: String, val parent: Element?, val start: Int, val bodyStart: Int, val empty: Boolean) {
        val children = ArrayList<Element>()
        var bodyEnd = bodyStart
        var end = bodyStart
        fun all(name: String) = children.filter { it.name == name }
    }

    /** An MPD, Period, AdaptationSet or Representation, with the address its references start from. [named] when a `BaseURL` gave it. */
    private class Level(val element: Element, val base: String, val named: Boolean)
    private class Edit(val start: Int, val end: Int, val text: String)

    private val edits = ArrayList<Edit>()
    private var found = false
    private val top = Level(Element("", null, 0, 0, false), address, false)

    private fun Element.text() = mpd.substring(start, end)
    private fun Element.tag() = mpd.substring(start, bodyStart)

    /** The elements under one made-up root, or null for text that isn't well-formed. */
    private fun parse(): Element? {
        val root = Element("", null, 0, 0, false)
        var open = root
        for (m in TOKEN.findAll(mpd)) {
            val name = m.groupValues[2]
            if (m.groupValues[1].isNotEmpty()) {
                if (open.name != m.groupValues[1]) return null
                open.bodyEnd = m.range.first
                open.end = m.range.last + 1
                open = open.parent ?: return null
            } else if (name.isNotEmpty()) {
                val element = Element(name, open, m.range.first, m.range.last + 1, m.value.endsWith("/>"))
                open.children += element
                if (!element.empty) open = element
            }
        }
        return root.takeIf { open === root }
    }

    private fun resolved(): String {
        val root = parse() ?: return mpd
        root.all(LEVELS[0]).forEach { walk(it, listOf(top)) }
        if (!found) return mpd
        val out = StringBuilder()
        var at = 0
        for (e in edits.sortedBy { it.start }) {
            out.append(mpd, at, e.start).append(e.text)
            at = e.end
        }
        return out.append(mpd, at, mpd.length).toString()
    }

    /** [above] are the levels around [element], the nearest first. */
    private fun walk(element: Element, above: List<Level>) {
        val outer = above.first()
        // Several are the same files on other servers.
        val own = element.all("BaseURL").firstNotNullOfOrNull { b -> content(mpd.substring(b.bodyStart, b.bodyEnd)).takeIf { it.isNotEmpty() } }
        if (own != null) found = true
        val level = Level(element, own?.let { resolveRef(outer.base, it) } ?: outer.base, own != null || outer.named)
        if (element.name == LEVELS.last()) return representation(level, above)
        element.all("BaseURL").forEach { edits += Edit(it.start, it.end, "") }
        for (s in element.children) if (s.name in SEGMENTS) edits += Edit(s.start, s.end, absolute(s.text(), level.base))
        val inner = LEVELS[LEVELS.indexOf(element.name) + 1]
        element.all(inner).forEach { walk(it, listOf(level) + above) }
    }

    private fun representation(level: Level, above: List<Level>) {
        val element = level.element
        val chain = listOf(level) + above
        val kind = chain.firstNotNullOfOrNull { l -> l.element.children.firstOrNull { it.name in SEGMENTS } }?.name
        // How the segments are described, from the nearest level on: each fills in what the ones before it leave out.
        val infos = chain.mapNotNull { l -> l.element.all(kind.orEmpty()).firstOrNull()?.let { it to l.base } }
        val own = infos.firstOrNull()?.first?.takeIf { it.parent === element }
        val moved = infos.any { (info, base) -> addresses(info.text()).any { resolveRef(base, it) != resolveRef(level.base, it) } }
        val segments = if (own == null && !moved) null else merged(infos.map { it.first }, level.base)
        val file = if (level.named && playsBase(kind, infos.map { it.first }))
            "<BaseURL>${escape(level.base)}</BaseURL>" else ""

        val bases = element.all("BaseURL")
        bases.forEachIndexed { i, b -> edits += Edit(b.start, b.end, if (i == 0) file else "") }
        val added = (if (bases.isEmpty()) file else "")
        if (own != null) edits += Edit(own.start, own.end, added + segments)
        else if (element.empty) {
            if (added.isNotEmpty() || segments != null) edits += Edit(element.start, element.end, "${element.tag().dropLast(2)}>$added${segments.orEmpty()}</${element.name}>")
        } else edits += Edit(element.bodyEnd, element.bodyEnd, added + segments.orEmpty())
    }

    /** The first of [infos] with whole addresses, and with those that only a later one has. */
    private fun merged(infos: List<Element>, base: String): String {
        val first = infos.first()
        val attributes = listOf("media", "initialization").filter { attribute(first, it) == null }.mapNotNull { name ->
            infos.firstNotNullOfOrNull { attribute(it, name) }?.let { """ $name="${escape(resolveRef(base, it))}"""" }
        }.joinToString("")
        fun missing(name: String) = if (first.all(name).isNotEmpty()) ""
            else infos.firstOrNull { it.all(name).isNotEmpty() }?.all(name).orEmpty().joinToString("") { absolute(it.text(), base) }
        val (before, after) = missing("Initialization") to missing("SegmentURL")
        val tag = absolute(first.tag(), base).removeSuffix("/>").removeSuffix(">") + attributes
        if (first.empty && before.isEmpty() && after.isEmpty()) return "$tag/>"
        return "$tag>$before${absolute(mpd.substring(first.bodyStart, first.bodyEnd), base)}$after</${first.name}>"
    }

    /** Whether something of the media described by [infos] is at the `BaseURL` itself, with at most a byte range in it. */
    private fun playsBase(kind: String?, infos: List<Element>): Boolean {
        fun nearest(name: String) = infos.firstOrNull { it.all(name).isNotEmpty() }?.all(name).orEmpty()
        if (nearest("Initialization").any { attribute(it, "sourceURL") == null }) return true
        return when (kind) {
            "SegmentTemplate" -> infos.all { attribute(it, "media") == null }
            "SegmentList" -> nearest("SegmentURL").let { urls -> urls.isEmpty() || urls.any { attribute(it, "media") == null } }
            else -> true
        }
    }

    private fun attribute(element: Element, name: String): String? =
        ADDRESS.findAll(element.tag()).firstOrNull { it.groupValues[1] == name }?.let(::value)

    companion object {
        private val LEVELS = listOf("MPD", "Period", "AdaptationSet", "Representation")
        private val SEGMENTS = setOf("SegmentBase", "SegmentList", "SegmentTemplate")
        /** An end tag, a start tag, or what may have tags in it that don't count. */
        private val TOKEN = Regex("""<!--.*?-->|<!\[CDATA\[.*?]]>|<\?.*?\?>|</([^\s<>]+)\s*>|<([^\s<>/!?"']+)(?:[^<>"']++|"[^"]*+"|'[^']*+')*+>""", RegexOption.DOT_MATCHES_ALL)
        private val ADDRESS = Regex("""(?<=\s)(media|sourceURL|initialization)\s*=\s*(?:"([^"]*)"|'([^']*)')""")
        private val CONTENT = Regex("""<!--.*?-->|<!\[CDATA\[(.*?)]]>|([^<]+)""", RegexOption.DOT_MATCHES_ALL)
        private val ENTITY = Regex("""&(?:#(\d{1,7})|#x([0-9a-fA-F]{1,6})|(amp|lt|gt|quot|apos));""")
        private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

        /** [mpd], which came from [address], without the `BaseURL`s that others build on; itself when it has none. */
        fun resolve(mpd: String, address: String): String = if ("<BaseURL" in mpd) MpdBaseUrls(mpd, address).resolved() else mpd

        private fun value(m: MatchResult) = unescape(m.groupValues[2] + m.groupValues[3]).trim()
        private fun addresses(text: String) = ADDRESS.findAll(text).map(::value)
        private fun absolute(text: String, base: String) =
            ADDRESS.replace(text) { m -> """${m.groupValues[1]}="${escape(resolveRef(base, value(m)))}"""" }

        private fun content(text: String) = CONTENT.findAll(text).joinToString("") { it.groupValues[1] + unescape(it.groupValues[2]) }.trim()
        private fun unescape(text: String) = ENTITY.replace(text) { m ->
            val (decimal, hex, name) = m.destructured
            NAMED[name] ?: runCatching { String(Character.toChars(if (hex.isEmpty()) decimal.toInt() else hex.toInt(16))) }.getOrDefault(m.value)
        }
        private fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace("\"", "&quot;")
    }
}
