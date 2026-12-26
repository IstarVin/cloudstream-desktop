package desktop.device

import android.os.Debug
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Goes through a real plugin repo on this device, to compare Android versions and devices. Sites come and go, so it only reports,
 * in the log under `RealSites`, and it only runs when asked for:
 *
 *     adb shell am instrument -w -e class desktop.device.RealSitesTest -e repo https://…/repo.json desktop.device.test/androidx.test.runner.AndroidJUnitRunner
 */
@RunWith(AndroidJUnit4::class)
class RealSitesTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val http = OkHttpClient.Builder().readTimeout(75, TimeUnit.SECONDS).callTimeout(90, TimeUnit.SECONDS).build()
    private lateinit var server: OnDeviceServer.Address

    private fun call(path: String, method: String = "GET", body: String? = null): String {
        val request = Request.Builder().url(server.url + path).header("Authorization", "Bearer ${server.token}")
            .method(method, body?.toRequestBody("application/json".toMediaType()))
        return http.newCall(request.build()).execute().use { r ->
            r.body.string().also { check(r.isSuccessful) { "${r.code} ${it.take(150)}" } }
        }
    }

    private fun q(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun say(text: String) { Log.i("RealSites", text) }

    @Test
    fun howFarEveryProviderGets() = runBlocking(Dispatchers.IO) {
        val repo = InstrumentationRegistry.getArguments().getString("repo")
        assumeTrue("No repo given", repo != null)
        val started = System.currentTimeMillis()
        server = OnDeviceServer.start(instrumentation.targetContext.applicationContext)
        try {
            call("/api/plugins/repositories", "POST", """{"url":"$repo"}""")
            fun plugins() = JSONArray(call("/api/plugins")).let { all -> (0 until all.length()).map(all::getJSONObject) }
            val ids = plugins().map { it.getString("id") }
            call("/api/settings", "PUT", JSONObject().put("enabled_plugins", JSONArray(ids)).toString())
            for (i in 1..90) {
                if (plugins().all { it.getString("status") in setOf("loaded", "error") }) break
                delay(1_000)
            }
            plugins().filter { it.getString("status") != "loaded" }.forEach { say("${it.getString("name")}: not loaded, ${it.optString("error").take(200)}") }
            val providers = JSONArray(call("/api/providers")).let { all -> (0 until all.length()).map { all.getJSONObject(it).getString("name") } }
            say("${providers.size} providers of ${ids.size} plugins after ${System.currentTimeMillis() - started} ms, ${memory()}")
            val turns = Semaphore(4)
            val results = providers.map { name -> async { turns.withPermit { name to reach(name) } } }.awaitAll()
            say("Done after ${(System.currentTimeMillis() - started) / 1000} s, ${memory()}: " + results.groupingBy { it.second }.eachCount())
        } finally {
            OnDeviceServer.stop()
        }
    }

    private fun memory() = "${Debug.getPss() / 1024} MB"

    /** The last step that [provider] manages with its first title: home, title, links or stream. */
    private fun reach(provider: String): String {
        var step = "nothing"
        val from = System.currentTimeMillis()
        val error = runCatching {
            val sections = JSONArray(call("/api/providers/${q(provider).replace("+", "%20")}/home"))
            val rows = (0 until minOf(sections.length(), 3)).firstNotNullOfOrNull { i ->
                val index = sections.getJSONObject(i).getInt("index")
                val found = JSONObject(call("/api/providers/${q(provider).replace("+", "%20")}/home/$index")).getJSONArray("rows")
                (0 until found.length()).map { found.getJSONObject(it).getJSONArray("items") }.firstOrNull { it.length() > 0 }
            } ?: error("no titles")
            step = "home"
            val item = rows.getJSONObject(0)
            val title = JSONObject(call("/api/load?provider=${q(item.getString("provider"))}&url=${q(item.getString("url"))}"))
            step = "title"
            val data = title.optString("movieData").ifEmpty { title.getJSONArray("episodes").getJSONObject(0).getString("data") }
            val events = call("/api/links?provider=${q(provider)}&data=${q(data)}")
            val links = Regex("event: link\ndata: (.*)").findAll(events).map { JSONObject(it.groupValues[1]) }.toList()
            if (links.isEmpty()) error("no links " + Regex("event: error\ndata: (.*)").find(events)?.groupValues?.get(1)?.take(150).orEmpty())
            step = "links"
            val tried = links.take(3).map { link -> runCatching { firstBytes(link.getString("id")) } }
            if (tried.none { it.isSuccess }) throw tried.first().exceptionOrNull()!!
            step = "stream"
        }.exceptionOrNull()
        say("$provider: $step in ${System.currentTimeMillis() - from} ms${error?.let { ", ${it.javaClass.simpleName}: ${it.message?.take(200)}" }.orEmpty()}")
        return step
    }

    /** Asks for the stream as the player would: the proxy's address, or the site's with the headers it wants. */
    private fun firstBytes(link: String) {
        val stream = JSONObject(call("/api/stream?link=${q(link)}"))
        val url = stream.getString("url")
        val request = Request.Builder().url(if (url.startsWith("/")) server.url + url else url)
        stream.optJSONObject("headers")?.let { h -> h.keys().forEach { request.header(it, h.getString(it)) } }
        if (request.build().url.host == "127.0.0.1") request.header("Authorization", "Bearer ${server.token}")
        http.newCall(request.build()).execute().use { r ->
            check(r.isSuccessful) { "stream ${r.code} from ${r.request.url.host}" }
            check(r.body.source().request(100)) { "empty stream" }
        }
    }
}
