package desktop.device

import android.provider.DocumentsContract
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import desktop.device.local.PickedFolders
import desktop.local.walk
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The library of local files over folders that another app keeps. */
@RunWith(AndroidJUnit4::class)
class PickedFoldersTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
    private val root = File(context.cacheDir, "library")
    private val storage = PickedFolders(context)
    private val bytes = Random(1).nextBytes(300_000)
    private val http = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()

    private fun tree(id: String) = DocumentsContract.buildTreeDocumentUri("desktop.device.test.documents", id).toString()
    private fun add(path: String, content: ByteArray = bytes) = File(root, path).apply { parentFile!!.mkdirs(); writeBytes(content) }

    @Before
    fun clean() {
        root.deleteRecursively()
        add("Shows/Some Show/Some Show S01E01.mkv")
        add("Shows/Some Show/Some Show S01E01.en.srt", "1\n00:00:01,000 --> 00:00:02,000\nHello\n".toByteArray())
        add("Shows/Some Show/Some Show S01E02.mkv")
        add("A Film (2001).mp4")
        TestDocuments.root = root
        TestDocuments.plain = true
        TestDocuments.away = false
    }

    @Test
    fun aPickedFolderIsWalkedAndRead() {
        val all = storage.check(tree("/"))
        val shows = storage.check(tree("/Shows"))
        assertEquals("Shows", storage.name(shows))
        assertNull(storage.places)
        // The same folder, whether it was picked itself or is in one that was.
        assertEquals(storage.identity(shows), storage.identity(storage.children(all).single { it.name == "Shows" }.location))
        assertEquals(listOf("A Film (2001).mp4"), storage.walk(all, setOf(storage.identity(all), storage.identity(shows))).videos.map { it.path })

        val walk = storage.walk(all, emptySet())
        assertEquals(setOf("A Film (2001).mp4", "Shows/Some Show/Some Show S01E01.mkv", "Shows/Some Show/Some Show S01E02.mkv"), walk.videos.map { it.path }.toSet())
        val first = walk.videos.single { it.name.endsWith("E01.mkv") }
        assertEquals(1, first.subtitles.size)
        assertTrue(first.modified > 0)
        val file = assertNotNull(storage.file(first.location))
        assertEquals(bytes.size.toLong(), file.length)
        assertContentEquals(bytes.copyOfRange(200_000, bytes.size), file.read(200_000).use { it.readBytes() })
        assertNull(storage.file(shows), "a folder is no file")
    }

    @Test
    fun whatIsNoFolderOrAwayIsNotAnEmptyOne() {
        for (bad in listOf("", "/sdcard/Movies", "content://nobody.is.here/tree/x", tree("/Nothing"), tree("/A Film (2001).mp4"))) {
            assertFailsWith<IllegalArgumentException>(bad) { storage.check(bad) }
        }
        val all = storage.check(tree("/"))
        val film = storage.children(all).single { !it.isFolder }.location
        TestDocuments.away = true
        assertFailsWith<IOException> { storage.children(all) }
        assertNull(storage.file(film))
    }

    @Test
    fun androidsOwnFoldersSayWhereTheyAre() {
        fun at(id: String) = storage.where(DocumentsContract.buildDocumentUriUsingTree(DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", id), id).toString())
        assertEquals("Movies/My Films", at("primary:Movies/My Films"))
        assertEquals("1A2B-3C4D/Shows", at("1A2B-3C4D:Shows"))
        assertEquals("", storage.where(storage.check(tree("/Shows"))))
    }

    /** From adding the folder to the bytes of an episode, through the server the app uses. */
    @Test
    fun theServerPlaysFromAPickedFolder() = runBlocking<Unit> {
        val server = OnDeviceServer.start(context)
        fun call(path: String, method: String = "GET", body: String? = null, range: String? = null) = http.newCall(
            Request.Builder().url(server.url + path).method(method, body?.toRequestBody("application/json".toMediaType()))
                .header("Authorization", "Bearer ${server.token}").apply { range?.let { header("Range", it) } }.build(),
        ).execute().use { it.code to it.body.bytes() }
        fun ok(path: String, method: String = "GET", body: String? = null) = call(path, method, body).let { (code, answer) -> String(answer).also { assertEquals(200, code, "$method $path: $it") } }
        fun q(value: String) = URLEncoder.encode(value, "UTF-8")
        fun providers() = JSONArray(ok("/api/providers")).let { all -> List(all.length()) { all.getJSONObject(it).getString("name") } }

        assertFalse("Local" in providers())
        assertFalse(JSONObject(ok("/api/local")).getBoolean("browsable"))
        assertEquals(400, call("/api/local/folders", "POST", """{"location":"/sdcard","kind":"auto"}""").first)
        // The titles stay as their files name them, and the test off the internet.
        ok("/api/settings", "PUT", """{"local_tmdb":false}""")
        try {
            ok("/api/local/folders", "POST", """{"location":"${tree("/Shows")}","kind":"auto"}""")
            withTimeout(20_000) { while (JSONObject(ok("/api/local")).getBoolean("scanning")) delay(50) }
            val folder = JSONObject(ok("/api/local")).getJSONArray("folders").getJSONObject(0)
            assertEquals("Shows" to 1, folder.getString("name") to folder.getInt("titles"))
            assertTrue("Local" in providers())

            val show = JSONArray(Regex("event: results\ndata: (.*)").findAll(ok("/api/search?q=some+show&providers=Local")).first().groupValues[1].let { "[$it]" }).getJSONObject(0).getJSONArray("items").getJSONObject(0)
            val details = JSONObject(ok("/api/load?provider=Local&url=${q(show.getString("url"))}"))
            assertFalse(details.optBoolean("downloadable", true))
            val data = "${show.getString("url")}/1x1"
            assertTrue("\"$data\"" in details.toString().replace("\\/", "/"), details.toString())
            val links = ok("/api/links?provider=Local&data=${q(data)}")
            val id = JSONObject(Regex("event: link\ndata: (.*)").find(links)!!.groupValues[1]).getString("id")
            // By its path alone: the address is another one after every start.
            val file = JSONObject(ok("/api/stream?link=$id")).getString("url")
            assertTrue(file.startsWith("/api/local/files/"), file)
            val (code, part) = call(file, range = "bytes=1000-1999")
            assertEquals(206, code)
            assertContentEquals(bytes.copyOfRange(1000, 2000), part)
            val subtitle = JSONObject(Regex("event: subtitle\ndata: (.*)").find(links)!!.groupValues[1]).getString("id")
            assertTrue("Hello" in ok("/api/subtitle?id=$subtitle"))

            // Its app is gone for a while: the titles stay, the file can't be had.
            TestDocuments.away = true
            ok("/api/local/scan", "POST", "{}")
            withTimeout(20_000) { while (JSONObject(ok("/api/local")).getBoolean("scanning")) delay(50) }
            val away = JSONObject(ok("/api/local")).getJSONArray("folders").getJSONObject(0)
            assertEquals(1, away.getInt("titles"))
            assertTrue(away.getString("error").isNotEmpty())
            assertEquals(404, call(file).first)
        } finally {
            TestDocuments.away = false
            val folders = JSONObject(ok("/api/local")).getJSONArray("folders")
            repeat(folders.length()) { ok("/api/local/folders/${folders.getJSONObject(it).getLong("id")}", "DELETE") }
            OnDeviceServer.stop()
        }
    }
}
