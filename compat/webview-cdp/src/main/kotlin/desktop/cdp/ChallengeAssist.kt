package desktop.cdp

import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.logging.Logger
import kotlin.random.Random

/**
 * Does what a person would do on a Cloudflare check that shows a "Verify you are human" checkbox: waits, then clicks it.
 *
 * Most Turnstile widgets pass on their own in a browser that looks real, and those are never touched: a click is only
 * made once a widget has sat unsolved for [PATIENCE_MS]. The widget lives in a cross-origin iframe, usually inside a
 * closed shadow root, so page script can't reach it. The DOM domain can (`pierce`), and a click goes through the
 * Input domain, so it arrives as a trusted event. Neither needs `Runtime.enable`, which a page can detect.
 */
internal object ChallengeAssist {
    private val log = Logger.getLogger("desktop.cdp.ChallengeAssist")

    /** How long a widget gets to pass by itself before it is clicked. */
    private const val PATIENCE_MS = 4_000L

    /** Time between clicks on one widget (a click that worked ends the check, so a second one means it didn't). */
    private const val RETRY_MS = 7_000L
    private const val MAX_CLICKS = 3

    /** The middle of the checkbox's row, from the top of the widget. */
    private const val CHECKBOX_Y = 32.5

    private const val WIDGET_HOST = "challenges.cloudflare.com"

    /**
     * Watches [tab] until [done] returns true or [timeoutMs] passes, clicking a check's checkbox when one stays
     * unsolved. Returns the number of clicks made.
     */
    suspend fun assist(tab: Chromium.Tab, timeoutMs: Long, done: suspend () -> Boolean): Int {
        val deadline = System.currentTimeMillis() + timeoutMs
        var firstSeen = 0L
        var lastClick = 0L
        var clicks = 0
        while (System.currentTimeMillis() < deadline && !done()) {
            val widget = runCatching { find(tab) }.getOrNull()
            val now = System.currentTimeMillis()
            if (widget == null) {
                firstSeen = 0
            } else {
                if (firstSeen == 0L) firstSeen = now
                if (clicks < MAX_CLICKS && now - firstSeen >= PATIENCE_MS && now - lastClick >= RETRY_MS) {
                    if (runCatching { click(tab, widget) }.getOrDefault(false)) {
                        clicks++
                        lastClick = System.currentTimeMillis()
                        log.info("Clicked a Cloudflare check's checkbox ($clicks)")
                    }
                }
            }
            delay(1_000)
        }
        return clicks
    }

    private class Widget(val nodeId: Int)

    /** The Cloudflare challenge iframe, if the page has one drawn at a usable size. */
    private suspend fun find(tab: Chromium.Tab): Widget? {
        val root = tab.send("DOM.getDocument", buildJsonObject {
            put("depth", -1)
            put("pierce", true)
        })["root"]?.jsonObject ?: return null
        return findIframe(root)?.let { Widget(it) }
    }

    private fun findIframe(node: JsonObject): Int? {
        if (node["nodeName"]?.jsonPrimitive?.contentOrNull.equals("IFRAME", ignoreCase = true)) {
            val attrs = node["attributes"]?.jsonArray.orEmpty().map { it.jsonPrimitive.content }
            val src = attrs.chunked(2).firstOrNull { it.firstOrNull() == "src" }?.getOrNull(1).orEmpty()
            if (WIDGET_HOST in src) node["nodeId"]?.jsonPrimitive?.intOrNull?.let { return it }
        }
        for (key in CHILD_KEYS) {
            (node[key] as? JsonArray)?.forEach { child -> findIframe(child.jsonObject)?.let { return it } }
        }
        return (node["contentDocument"] as? JsonObject)?.let(::findIframe)
    }

    private val CHILD_KEYS = listOf("children", "shadowRoots")

    private suspend fun click(tab: Chromium.Tab, widget: Widget): Boolean {
        runCatching { tab.send("DOM.scrollIntoViewIfNeeded", buildJsonObject { put("nodeId", widget.nodeId) }) }
        val model = tab.send("DOM.getBoxModel", buildJsonObject { put("nodeId", widget.nodeId) })["model"]?.jsonObject ?: return false
        val quad = model["content"]?.jsonArray?.map { it.jsonPrimitive.doubleOrNull ?: return false } ?: return false
        val w = model["width"]?.jsonPrimitive?.doubleOrNull ?: return false
        val h = model["height"]?.jsonPrimitive?.doubleOrNull ?: return false
        // The iframe is empty until the widget has drawn; clicking then would miss the checkbox.
        if (w < 100 || h < 40) return false
        val x = quad[0] + (if (w >= 200) 30.0 else 22.0) + Random.nextDouble(-3.0, 3.0)
        // Its row is at the top in every size; the compact widget (150x140) has the logo and links below it.
        val y = quad[1] + CHECKBOX_Y + Random.nextDouble(-4.0, 4.0)

        // Arrive from somewhere else, the way a pointer does, before pressing.
        mouse(tab, "mouseMoved", x - Random.nextDouble(60.0, 140.0), y - Random.nextDouble(15.0, 40.0))
        delay(Random.nextLong(120, 260))
        mouse(tab, "mouseMoved", x, y)
        delay(Random.nextLong(80, 200))
        mouse(tab, "mousePressed", x, y, pressed = true)
        delay(Random.nextLong(50, 130))
        mouse(tab, "mouseReleased", x, y, pressed = true)
        return true
    }

    private suspend fun mouse(tab: Chromium.Tab, type: String, x: Double, y: Double, pressed: Boolean = false) {
        tab.send("Input.dispatchMouseEvent", buildJsonObject {
            put("type", type)
            put("x", x)
            put("y", y)
            if (pressed) {
                put("button", "left")
                put("clickCount", 1)
            }
        })
    }
}
