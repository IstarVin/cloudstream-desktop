package desktop

import desktop.auth.Auth
import desktop.links.StreamProxy
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.client.statement.readRawBytes
import io.ktor.http.HttpHeaders
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.runBlocking
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StreamProxyTest {
    @Test
    fun splitPeriodsKeepNonzeroSegmentTimelinesSeekable() {
        LocalServer { ex ->
            if (ex.requestURI.path.endsWith(".mpd")) {
                fun period(time: Int) = """<Period duration="PT8S"><AdaptationSet><Representation id="video"><SegmentList timescale="90000" presentationTimeOffset="$time"><Initialization sourceURL="init.m4s"/><SegmentTimeline><S t="$time" d="360000" r="1"/></SegmentTimeline><SegmentURL media="first.m4s"/><SegmentURL media="second.m4s"/></SegmentList></Representation></AdaptationSet></Period>"""
                ex.respond(200, "<?xml version=\"1.0\"?><MPD>${period(0)}${period(45938393)}</MPD>", "application/dash+xml")
            } else ex.respond(200, ex.requestURI.path, "video/mp4")
        }.use { upstream ->
            val proxy = StreamProxy()
            val periods = runBlocking { proxy.periodPaths(proxy.register("${upstream.url}/main.mpd", emptyMap(), null)) }!!
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val manifest = client.get(periods[1]).bodyAsText()
                assertTrue("<SegmentList" !in manifest && "<SegmentTemplate" in manifest)
                assertTrue("presentationTimeOffset=\"45938393\"" in manifest && "t=\"45938393\"" in manifest)
                val media = Regex("""\bmedia="([^"]+)"""").find(manifest)!!.groupValues[1]
                assertEquals("/first.m4s", client.get(media.replace("\$Number\$", "0")).bodyAsText())
                assertEquals("/second.m4s", client.get(media.replace("\$Number\$", "1")).bodyAsText())
            }
        }
    }

    @Test
    fun splitPeriodsUseCompactSegmentUrls() {
        val mediaPath = "/" + "long-cdn-path/".repeat(30)
        val seen = ConcurrentHashMap<String, String>()
        LocalServer { ex ->
            seen[ex.requestURI.path] = ex.requestHeaders.getFirst("Referer").orEmpty()
            if (ex.requestURI.path.endsWith(".mpd")) {
                val period = """<Period duration="PT4S"><AdaptationSet><Representation id="video"><SegmentList duration="4"><Initialization sourceURL="${mediaPath}init.m4s"/><SegmentURL media="${mediaPath}segment.m4s"/></SegmentList></Representation></AdaptationSet></Period>"""
                ex.respond(200, "<?xml version=\"1.0\"?><MPD>$period$period</MPD>", "application/dash+xml")
            } else ex.respond(200, "media", "video/mp4")
        }.use { upstream ->
            val proxy = StreamProxy()
            val path = proxy.register("${upstream.url}/main.mpd", mapOf("Referer" to "https://embed.example/"), null)
            val periods = runBlocking { proxy.periodPaths(path) }!!
            assertEquals(2, periods.size)
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                for (period in periods) {
                    val manifest = client.get(period).bodyAsText()
                    for (match in Regex("""(?:sourceURL|media)="([^"]+)"""").findAll(manifest)) {
                        val segment = match.groupValues[1]
                        assertTrue(segment.length < 128, "FFmpeg's SegmentList buffer must fit the segment: $segment")
                        assertEquals("media", client.get(segment).bodyAsText())
                    }
                }
            }
            assertEquals("https://embed.example/", seen["${mediaPath}segment.m4s"])
        }
    }

    @Test
    fun exposesSharedRepresentationProtectionToDashPlayers() {
        val cenc = """<ContentProtection schemeIdUri="urn:mpeg:dash:mp4protection:2011" value="cenc" xmlns:cenc="urn:mpeg:cenc:2013" cenc:default_KID="3290efe4-c5cf-6716-5e84-6a0742c22cd9"/>"""
        val clearKey = """<ContentProtection schemeIdUri="urn:uuid:e2719d58-a985-b3c9-781a-b030af78d30e"/>"""
        fun manifest(second: String) = "<MPD><Period><AdaptationSet><Representation id=\"1\">$cenc</Representation>" +
            "<Representation id=\"2\">$second</Representation></AdaptationSet>" +
            "<AdaptationSet mimeType=\"application/mp4\"><Representation id=\"text\"/></AdaptationSet></Period></MPD>"
        val out = StreamProxy.withClearKeyProtection(manifest(cenc))
        assertTrue("<AdaptationSet>$cenc$clearKey<Representation" in out)
        assertTrue("<AdaptationSet mimeType=\"application/mp4\"><Representation" in out, "text stays unencrypted")
        assertEquals(out, StreamProxy.withClearKeyProtection(out))
        for (second in listOf("", cenc.replace("3290efe4", "00000000"))) {
            assertTrue("<AdaptationSet><Representation" in StreamProxy.withClearKeyProtection(manifest(second)), "don't lift mixed protection")
        }
        val alreadyNamed = manifest(cenc).replace(cenc, cenc + clearKey)
        assertTrue("<AdaptationSet>$cenc$clearKey<Representation" in StreamProxy.withClearKeyProtection(alreadyNamed))
    }

    private fun decode(line: String) =
        String(Base64.getUrlDecoder().decode(line.removePrefix("/proxy/tok/").substringBefore('/')))

    @Test
    fun servesDashTemplatesAndInitializationWithTheOriginalHeaders() {
        val requests = ConcurrentHashMap<String, String>()
        LocalServer { ex ->
            requests[ex.requestURI.toString()] = ex.requestHeaders.getFirst("Referer").orEmpty()
            if (ex.requestURI.path.endsWith(".mpd")) {
                val manifest = """<MPD><Period><AdaptationSet><Representation id="video">
                    <SegmentTemplate media="v/${'$'}RepresentationID${'$'}/${'$'}Number%05d${'$'}.m4s?sig=a&amp;b=c"
                        initialization="v/${'$'}RepresentationID${'$'}/init.mp4"/>
                    </Representation></AdaptationSet></Period></MPD>""".trimIndent()
                ex.respond(200, manifest, "application/dash+xml")
            } else ex.respond(200, "media", "video/mp4")
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val manifest = client.get(proxy.register("${upstream.url}/live/main.mpd", mapOf("Referer" to "https://embed.example/"), null)).bodyAsText()
                fun attribute(name: String) = Regex("""\b$name="([^"]+)"""").find(manifest)!!.groupValues[1].replace("&amp;", "&")
                val media = attribute("media").replace("\$RepresentationID\$", "video").replace("\$Number%05d\$", "00042")
                val init = attribute("initialization").replace("\$RepresentationID\$", "video")
                assertEquals("media", client.get(media).bodyAsText())
                assertEquals("media", client.get(init).bodyAsText())
                assertEquals("https://embed.example/", requests["/live/v/video/00042.m4s?sig=a&b=c"])
                assertEquals("https://embed.example/", requests["/live/v/video/init.mp4"])
                assertEquals(io.ktor.http.HttpStatusCode.BadRequest, client.get(attribute("media").substringBefore('?')).status)
            }
        }
    }

    @Test
    fun rewritesSegmentsKeysAndVariants() {
        val playlist = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x1
            #EXT-X-MEDIA:TYPE=AUDIO,URI="https://cdn.example/audio/en.m3u8"
            #EXTINF:4.0,
            seg-1.ts?sig=abc
            /abs/seg-2.ts
        """.trimIndent()
        val out = StreamProxy().rewrite(playlist, "https://host.example/path/index.m3u8?t=1", "tok").lines()

        assertEquals("#EXTM3U", out[0])
        val key = Regex("""URI="([^"]+)"""").find(out[1])!!.groupValues[1]
        assertEquals("https://host.example/path/key.bin", decode(key))
        val audio = Regex("""URI="([^"]+)"""").find(out[2])!!.groupValues[1]
        assertEquals("https://cdn.example/audio/en.m3u8", decode(audio))
        assertTrue(audio.endsWith("/en.m3u8"), "keeps the file name so mpv can sniff the type")
        assertEquals("https://host.example/path/seg-1.ts?sig=abc", decode(out[4]))
        assertEquals("https://host.example/abs/seg-2.ts", decode(out[5]))
    }

    /** ffmpeg opens bare .vtt renditions as playlists and the video variants fail with them (HentaiHaven). */
    @Test
    fun dropsTextSubtitleRenditions() {
        val master = """
            #EXTM3U
            #EXT-X-MEDIA:URI="snd/a.m3u8",TYPE=AUDIO,GROUP-ID="audio",NAME="English"
            #EXT-X-MEDIA:URI="s/en.vtt",TYPE=SUBTITLES,GROUP-ID="subs",LANGUAGE="en",NAME="English"
            #EXT-X-STREAM-INF:BANDWIDTH=800000,AUDIO="audio",SUBTITLES="subs"
            360p/v.m3u8
        """.trimIndent()
        assertTrue(StreamProxy.hasTextSubtitles(master))
        val out = StreamProxy().rewrite(master, "https://host.example/v/master.m3u8", "tok")
        assertTrue("TYPE=SUBTITLES" !in out && "SUBTITLES=" !in out && "en.vtt" !in out)
        assertTrue("TYPE=AUDIO" in out)
        assertTrue(!StreamProxy.hasTextSubtitles(master.replace("en.vtt", "en.m3u8")))
    }

    @Test
    fun rewritesMasterPlaylistsAndInitSegments() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360
            360p/index.m3u8

            #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720
            https://other.example/720p/index.m3u8?sig=x
            #EXT-X-MAP:URI="init.mp4"
        """.trimIndent()
        val out = StreamProxy().rewrite(master, "https://host.example/v/master.m3u8", "tok").lines()
        assertEquals("https://host.example/v/360p/index.m3u8", decode(out[2]))
        assertEquals("", out[3], "blank lines stay blank")
        assertEquals("https://other.example/720p/index.m3u8?sig=x", decode(out[5]))
        assertEquals("https://host.example/v/init.mp4", decode(Regex("""URI="([^"]+)"""").find(out[6])!!.groupValues[1]))
    }

    /** The download tools get an address on their command line, which others on this machine can read, so it opens only itself. */
    @Test
    fun aSignedStreamNeedsNoOtherSecret() {
        val long = "a-long-cdn-path/".repeat(60)
        LocalServer { ex ->
            val path = ex.requestURI.path
            if (path.endsWith("master.m3u8")) ex.respond(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nv/index.m3u8\n", "application/x-mpegURL")
            else if (path.endsWith("index.m3u8")) ex.respond(200, "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:4.0,\nseg-1.mp4\n#EXTINF:4.0,\n${long}seg-2.mp4\n#EXT-X-ENDLIST\n", "application/x-mpegURL")
            else ex.respond(200, path, "video/mp4")
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                suspend fun open(address: String): String {
                    val (path, ticket) = address.split("?ticket=")
                    assertEquals(Auth.streamTicket(path), ticket, address)
                    assertTrue(Auth.INTERNAL_TOKEN !in address)
                    return client.get(address).bodyAsText()
                }
                val master = open(proxy.register("${upstream.url}/master.m3u8", emptyMap(), null, signed = true))
                val playlist = open(master.lines().single { it.startsWith("/proxy/") })
                assertEquals("/v/init.mp4", open(Regex("""URI="([^"]+)"""").find(playlist)!!.groupValues[1]))
                assertEquals(listOf("/v/seg-1.mp4", "/v/${long}seg-2.mp4"), playlist.lines().filter { it.startsWith("/proxy/") }.map { open(it) })
                // The players' streams go without: these addresses are handed to other machines too.
                assertTrue("ticket" !in client.get(proxy.register("${upstream.url}/v/index.m3u8", emptyMap(), null)).bodyAsText())
            }
        }
    }

    /** ffmpeg won't open a `data:` key itself (GoPlay's SAMPLE-AES keys), so the proxy answers it. */
    @Test
    fun servesInlineKeys() {
        val data = "data:application/octet-stream;base64,NqW2zqmvjXE0rSEbcmEEFg=="
        LocalServer { ex ->
            ex.respond(200, "#EXTM3U\n#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"$data\",KEYFORMAT=\"identity\"\n#EXTINF:4.0,\nseg-1.mp4\n#EXT-X-ENDLIST\n", "application/x-mpegURL")
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val playlist = client.get(proxy.register("${upstream.url}/v/index.m3u8", emptyMap(), null)).bodyAsText().lines()
                val key = Regex("""URI="([^"]+)"""").find(playlist[1])!!.groupValues[1]
                assertTrue(key.startsWith("/proxy/"), key)
                assertContentEquals(Base64.getDecoder().decode("NqW2zqmvjXE0rSEbcmEEFg=="), client.get(key).readRawBytes())
                assertTrue(playlist[1].endsWith(",KEYFORMAT=\"identity\""), playlist[1])
            }
        }
    }

    /** HentaiHaven's CDN labels its fMP4 init segment mpegurl; decoding it as text corrupts the bytes. */
    @Test
    fun keepsBinaryBodiesLabelledAsPlaylists() {
        val init = ByteArray(64) { (it * 7 + 0x80).toByte() }
        LocalServer { ex -> ex.respond(200, init, "application/x-mpegURL") }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                assertContentEquals(init, client.get(proxy.register("${upstream.url}/snd/i.mp4", emptyMap(), null)).readRawBytes())
            }
        }
    }

    /** Some hosts pass their playlists off as text. Players see what they are, and so do the download tools. */
    @Test
    fun aPlaylistIsOneWhateverTheHostCallsIt() {
        val ts = tsPackets(5)
        LocalServer { ex ->
            when (ex.requestURI.path) {
                "/master.txt" -> ex.respond(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlist/index.txt\n", "text/plain")
                "/list/index.txt" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg.txt\n#EXT-X-ENDLIST\n", "text/plain")
                "/list/seg.txt" -> ex.respond(200, ts, "text/plain")
                else -> ex.respond(404, "")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val master = client.get(proxy.register("${upstream.url}/master.txt", emptyMap(), null))
                assertEquals("application/vnd.apple.mpegurl", master.headers[HttpHeaders.ContentType])
                val index = client.get(master.bodyAsText().lines().single { it.startsWith("/proxy/") }).bodyAsText()
                assertContentEquals(ts, client.get(index.lines().single { it.startsWith("/proxy/") }).readRawBytes())
            }
        }
    }

    /** With a 200, the tools of a download take any of these for a part of the film, and the film has a hole there. */
    @Test
    fun whatIsNoPartOfAStreamIsNotPassedOffAsOne() {
        val page = "<!DOCTYPE html>\n<html><body>Please try again later</body></html>".toByteArray()
        assertEquals(0, page.size % 16, "it could be decrypted")
        val none = mapOf(
            "page.ts" to page, "error.ts" to """{"error": "This link has expired"}""".toByteArray(), "message.ts" to "Too many requests, slow down".toByteArray(),
            "foreign.ts" to "Слишком много запросов".toByteArray(charset("windows-1251")), "short.ts" to "Not found".toByteArray(), "empty.ts" to ByteArray(0),
            "as-long-as-a-key.ts" to "error code: 1015".toByteArray(), "that-long-too.ts" to "File not found.\n".toByteArray(),
            "png.ts" to tinyPng, "gif.ts" to "GIF89a".toByteArray() + ByteArray(37) { it.toByte() }, "jpeg.ts" to tinyJpeg, "webp.ts" to tinyWebp,
        )
        // Encrypted, but it begins like a page. Its only control character is one of the last.
        val encrypted = "<".toByteArray() + ByteArray(8000) { (0x80 + it % 0x80).toByte() } + ByteArray(31) { 1 }
        val some = mapOf(
            "behind-a-page.ts" to page + tsPackets(5), "a-film.avi" to "RIFF....AVI LIST".toByteArray() + ByteArray(90),
            "encrypted.mp4" to encrypted, "sound.aac" to byteArrayOf(-1, 0xF1.toByte(), 0x50, 0x80.toByte(), 2) + ByteArray(30) { 0x21 }, "key" to "<0123456789abcd>".toByteArray(),
            "another-key" to " words and bytes".toByteArray().also { it[9] = 0xE9.toByte() },
            "list" to "\uFEFF\r\n#EXT-X-VERSION:3\n#EXTINF:4.0,\nseg.ts\n".toByteArray(),
        )
        val playlist = (none.keys + "damaged.ts").joinToString("") { "#EXTINF:4.0,\n$it\n" } + "#EXT-X-ENDLIST\n"
        LocalServer { ex ->
            when (val name = ex.requestURI.path.removePrefix("/")) {
                "encrypted.m3u8" -> ex.respond(200, "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n$playlist", "application/vnd.apple.mpegurl")
                "no-key.m3u8" -> ex.respond(200, "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"empty.ts\"\n#EXTINF:4.0,\nencrypted.mp4\n#EXT-X-ENDLIST\n", "application/vnd.apple.mpegurl")
                "damaged.ts" -> ex.respond(200, tsPackets(8).copyOf(1001), "video/mp2t")
                else -> ex.respond(200, (none + some).getValue(name), "text/html")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            fun register(name: String, stream: Boolean = true, signed: Boolean = true) =
                proxy.register("${upstream.url}/$name", emptyMap(), null, decryptHls = stream, decryptAes128 = stream, signed = signed)
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                for ((name, body) in none) {
                    assertEquals(502, client.get(register(name)).status.value, name)
                    // A file is looked at once it is there, and a player gets what the host has sent.
                    for (path in listOf(register(name, stream = false), register(name, signed = false))) assertContentEquals(body, client.get(path).readRawBytes(), name)
                }
                for ((name, body) in some) assertContentEquals(body, client.get(register(name)).readRawBytes(), name)
                for (list in listOf("encrypted.m3u8", "no-key.m3u8")) {
                    val segments = client.get(register(list)).bodyAsText().lines().filter { it.startsWith("/proxy/") }
                    assertEquals(if (list == "no-key.m3u8") 1 else none.size + 1, segments.size)
                    for (segment in segments) assertEquals(502, client.get(segment).status.value, segment)
                }
            }
        }
    }

    /** What is left of a segment that broke off can be a few bytes, or look like text. */
    @Test
    fun theRestOfASegmentCanBeAnything() {
        for ((rest, status) in listOf("G" to 206, "Just some letters in the middle of a film" to 206, "" to 502)) {
            LocalServer { ex ->
                assertEquals("bytes=1000-", ex.requestHeaders.getFirst("Range"))
                ex.respond(206, rest.toByteArray(), "video/mp2t", mapOf("Content-Range" to "bytes 1000-${999 + rest.length}/${1000 + rest.length}"))
            }.use { upstream ->
                val proxy = StreamProxy()
                testApplication {
                    routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                    val res = client.get(proxy.register("${upstream.url}/seg.ts", emptyMap(), null, decryptHls = true, signed = true)) { header(HttpHeaders.Range, "bytes=1000-") }
                    assertEquals(status, res.status.value, rest)
                    if (status == 206) assertEquals(rest, res.bodyAsText())
                }
            }
        }
    }

    /** Someone who only looks at the beginning of a file must not leave the others with half of a playlist. */
    @Test
    fun thePartOfAPlaylistThatAClientAskedForIsNotKept() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow\n#EXT-X-STREAM-INF:BANDWIDTH=2\nhigh\n"
        for (length in listOf("${master.length}", "*", null)) LocalServer { ex ->
            val to = ex.requestHeaders.getFirst("Range")?.substringAfter('-')?.toIntOrNull()
            if (to == null) ex.respond(200, master, "text/plain")
            else ex.respond(206, master.take(to + 1), "text/plain", if (length == null) emptyMap() else mapOf("Content-Range" to "bytes 0-$to/$length"))
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val path = proxy.register("${upstream.url}/list", emptyMap(), null)
                suspend fun variants(range: String?) = client.get(path) { range?.let { header(HttpHeaders.Range, it) } }.bodyAsText().lines().count { it.startsWith("/proxy/") }
                assertEquals(1, variants("bytes=0-${master.indexOf("low") + 3}"))
                assertEquals(2, variants(null), "$length")
            }
        }
    }

    /** ffmpeg asks for playlists with `bytes=0-` too, and for a master twice. What it gets is all there is, if the host doesn't say otherwise. */
    @Test
    fun aPlaylistThatComesAsAPartFromTheStartIsKeptWhenItIsWhole() {
        val master = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nlow\n"
        val length = master.length
        for ((said, kept) in listOf("bytes 0-${length - 1}/$length" to true, "bytes 0-${length - 1}/*" to true, null to true, "bytes 0-${length - 1}/9999" to false, "bytes 5-${length + 4}/*" to false)) {
            var asked = 0
            LocalServer { ex -> asked++; ex.respond(206, master, "text/plain", if (said == null) emptyMap() else mapOf("Content-Range" to said)) }.use { upstream ->
                val proxy = StreamProxy()
                testApplication {
                    routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                    val path = proxy.register("${upstream.url}/list", emptyMap(), null)
                    val first = client.get(path) { header(HttpHeaders.Range, "bytes=0-") }.bodyAsText()
                    assertEquals(first, client.get(path) { header(HttpHeaders.Range, "bytes=0-") }.bodyAsText())
                }
                assertEquals(if (kept) 1 else 2, asked, "$said")
            }
        }
    }

    /** GoPlay's playlist URLs work once, and mpv asks for a master twice; live playlists must still reload. */
    @Test
    fun fetchesStaticPlaylistsFromTheUpstreamOnce() {
        val hits = ConcurrentHashMap<String, Int>()
        LocalServer { ex ->
            val path = ex.requestURI.path
            if (hits.merge(path, 1, Int::plus)!! > 1 && path != "/live.m3u8") return@LocalServer ex.respond(403, "")
            when (path) {
                "/master.m3u8" -> ex.respond(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvod.m3u8\n", "application/x-mpegURL")
                "/vod.m3u8" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg.ts\n#EXT-X-ENDLIST\n", "application/x-mpegURL")
                "/live.m3u8" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg${hits[path]}.ts\n", "application/x-mpegURL")
                else -> ex.respond(404, "")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val master = proxy.register("${upstream.url}/master.m3u8", emptyMap(), null)
                val first = client.get(master).bodyAsText()
                assertEquals(first, client.get(master).bodyAsText())
                val vod = first.lines()[2]
                assertEquals(client.get(vod).bodyAsText(), client.get(vod).bodyAsText())

                val live = proxy.register("${upstream.url}/live.m3u8", emptyMap(), null)
                assertTrue(client.get(live).bodyAsText() != client.get(live).bodyAsText(), "live playlists reach the upstream every time")
            }
            assertEquals(1, hits["/master.m3u8"])
            assertEquals(1, hits["/vod.m3u8"])
        }
    }

    /** GoPlay: SAMPLE-AES fMP4 with an inline key, behind playlists that work once. mpv needs the key up front. */
    @Test
    fun readsASampleAesKeyAheadWithoutSpendingThePlaylists() {
        val hits = ConcurrentHashMap<String, Int>()
        val media = "#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n" +
            "#EXT-X-KEY:METHOD=SAMPLE-AES,URI=\"data:application/octet-stream;base64,NqW2zqmvjXE0rSEbcmEEFg==\",KEYFORMAT=\"identity\"\n" +
            "#EXTINF:4.0,\nseg.mp4\n#EXT-X-ENDLIST\n"
        LocalServer { ex ->
            if (hits.merge(ex.requestURI.path, 1, Int::plus)!! > 1) return@LocalServer ex.respond(403, "")
            when (ex.requestURI.path) {
                "/master.m3u8" -> ex.respond(200, "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\nvideo.m3u8\n", "application/x-mpegURL")
                "/video.m3u8" -> ex.respond(200, media, "application/x-mpegURL")
                "/plain.m3u8" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg.ts\n#EXT-X-ENDLIST\n", "application/x-mpegURL")
                else -> ex.respond(404, "")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            val master = proxy.register("${upstream.url}/master.m3u8", emptyMap(), null)
            assertEquals("36a5b6cea9af8d7134ad211b72610416", runBlocking { proxy.sampleAesKey(master) })
            assertEquals(null, runBlocking { proxy.sampleAesKey(proxy.register("${upstream.url}/plain.m3u8", emptyMap(), null)) })
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val variant = client.get(master).bodyAsText().lines()[2]
                assertTrue(client.get(variant).bodyAsText().contains("#EXT-X-KEY"), "mpv still gets the playlists")
            }
        }
    }

    /** ffmpeg cuts URLs at 4096 bytes; GoPlay's playlist URLs are about 4.5 KB before encoding. */
    @Test
    fun keepsLongUrlsUnderFfmpegsLimit() {
        val seen = ConcurrentHashMap<String, String>()
        LocalServer { ex ->
            seen[ex.requestURI.path] = ex.requestURI.rawQuery
            when (ex.requestURI.path) {
                "/stream.m3u8" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg.ts?d=${"y".repeat(4500)}\n#EXT-X-ENDLIST\n", "application/x-mpegURL")
                else -> ex.respond(200, "segment", "video/mp2t")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val master = proxy.register("${upstream.url}/stream.m3u8?d=${"x".repeat(4500)}", emptyMap(), null)
                assertTrue(master.length < 200 && master.endsWith("/stream.m3u8"), master)
                val segment = client.get(master).bodyAsText().lines()[2]
                assertTrue(segment.length < 200, segment)
                assertEquals("segment", client.get(segment).bodyAsText())
                assertEquals(404, client.get(master.replace("/~", "/~x")).status.value)
            }
            assertEquals("d=${"x".repeat(4500)}", seen["/stream.m3u8"])
            assertEquals("d=${"y".repeat(4500)}", seen["/seg.ts"])
        }
    }

    /** The whole path: link headers reach the upstream, playlists come back rewritten, ranges pass through. */
    @Test
    fun servesThroughTheUpstreamWithTheLinksHeaders() {
        val seen = ConcurrentHashMap<String, String>()
        val segment = ByteArray(1000) { it.toByte() }
        LocalServer { ex ->
            seen[ex.requestURI.path] = "${ex.requestHeaders.getFirst("Referer")}|${ex.requestHeaders.getFirst("X-Token")}"
            when (ex.requestURI.path) {
                "/v/index.m3u8" -> ex.respond(200, "#EXTM3U\n#EXTINF:4.0,\nseg-1.ts\n", "application/vnd.apple.mpegurl")
                "/v/seg-1.ts" -> {
                    val range = ex.requestHeaders.getFirst("Range")
                    if (range == "bytes=100-199") ex.respond(206, segment.copyOfRange(100, 200), "video/mp2t", mapOf("Content-Range" to "bytes 100-199/1000"))
                    else ex.respond(200, segment, "video/mp2t")
                }
                else -> ex.respond(404, "")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val path = proxy.register("${upstream.url}/v/index.m3u8", mapOf("Referer" to "https://site.example/", "X-Token" to "abc"), null)
                val playlist = client.get(path).bodyAsText().lines()
                assertEquals("#EXTM3U", playlist[0])
                val segPath = playlist[2]
                assertTrue(segPath.startsWith("/proxy/"), segPath)

                assertContentEquals(segment, client.get(segPath).readRawBytes())
                val partial = client.get(segPath) { header(HttpHeaders.Range, "bytes=100-199") }
                assertEquals(206, partial.status.value)
                assertEquals("bytes 100-199/1000", partial.headers[HttpHeaders.ContentRange])
                assertContentEquals(segment.copyOfRange(100, 200), partial.readRawBytes())

                assertEquals(404, client.get("/proxy/unknown/${segPath.split('/')[3]}").status.value)
            }
            assertEquals("https://site.example/|abc", seen["/v/index.m3u8"])
            assertEquals("https://site.example/|abc", seen["/v/seg-1.ts"], "segments carry the link's headers too")
        }
    }

    /** GoPlay labels its DASH manifest mpegurl and lists only Widevine and PlayReady; dash.js needs ClearKey named. */
    @Test
    fun namesClearKeyInAManifestTheCdnCallsMpegurl() {
        val mpd = """<?xml version="1.0"?><MPD><Period><AdaptationSet>""" +
            """<ContentProtection value="cenc" schemeIdUri="urn:mpeg:dash:mp4protection:2011" cenc:default_KID="f32da79c-c8c7-4e4a-ab11-d85ed50e9368"/>""" +
            """<ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>""" +
            """<Representation><BaseURL>https://cdn.example/v.mp4</BaseURL></Representation></AdaptationSet></Period></MPD>"""
        LocalServer { ex -> ex.respond(200, mpd, "application/x-mpegURL") }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val res = client.get(proxy.register("${upstream.url}/stream_dash.mpd?d=abc", emptyMap(), null))
                assertTrue(res.headers[HttpHeaders.ContentType]!!.startsWith("application/dash+xml"), res.headers[HttpHeaders.ContentType])
                val body = res.bodyAsText()
                assertEquals(1, Regex("e2719d58-a985-b3c9-781a-b030af78d30e").findAll(body).count(), body)
                assertTrue("urn:uuid:edef8ba9" in body, "other schemes stay")
                assertEquals(body, StreamProxy.withClearKeyProtection(body), "a manifest naming ClearKey is left alone")
            }
        }
    }

    @Test
    fun activeUpstreamTypesAreServedAsOctetStreamWithHardeningHeaders() {
        val types = mapOf(
            "/a.html" to "text/html; charset=utf-8", "/b.xhtml" to "application/xhtml+xml", "/c.svg" to "image/svg+xml",
            "/d.js" to "application/javascript", "/e.js" to "text/javascript", "/f.js" to "application/x-javascript",
        )
        LocalServer { ex -> ex.respond(200, "<script>alert(1)</script>", types[ex.requestURI.path] ?: "video/mp4") }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                for (path in types.keys) {
                    val res = client.get(proxy.register("${upstream.url}$path", emptyMap(), null))
                    assertEquals("application/octet-stream", res.headers[HttpHeaders.ContentType], path)
                    assertEquals("nosniff", res.headers["X-Content-Type-Options"], path)
                    assertEquals("sandbox", res.headers["Content-Security-Policy"], path)
                }
                val video = client.get(proxy.register("${upstream.url}/clip.mp4", emptyMap(), null))
                assertEquals("video/mp4", video.headers[HttpHeaders.ContentType])
                assertEquals("nosniff", video.headers["X-Content-Type-Options"])
                assertEquals("sandbox", video.headers["Content-Security-Policy"])
            }
        }
    }

    @Test
    fun safeTypeKeepsPlaylistAndSubtitleTypes() {
        for (t in listOf("application/vnd.apple.mpegurl", "application/dash+xml", "text/vtt", "application/x-subrip", "video/mp2t"))
            assertEquals(t, StreamProxy.safeType(t).toString(), t)
        for (t in listOf("TEXT/HTML", "text/xml; charset=utf-8", "application/xml", "application/xslt+xml", "image/svg+xml", "text/javascript"))
            assertEquals("application/octet-stream", StreamProxy.safeType(t).toString(), t)
        assertEquals("application/octet-stream", StreamProxy.safeType("not a type").toString())
    }

    @Test
    fun rangedDocumentsCarryHardeningHeaders() {
        LocalServer { ex -> ex.respond(200, "<MPD/>", "application/dash+xml") }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val res = client.get(proxy.register("${upstream.url}/main.mpd", emptyMap(), null)) { header(HttpHeaders.Range, "bytes=0-2") }
                assertEquals(206, res.status.value)
                assertEquals("nosniff", res.headers["X-Content-Type-Options"])
                assertEquals("sandbox", res.headers["Content-Security-Policy"])
            }
        }
    }

    private val tinyPng = byteArrayOf(
        0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0x0D, 0x49, 0x48, 0x44, 0x52, 0, 0, 0, 1, 0, 0, 0, 1, 8, 6, 0, 0, 0, 0x1F, 0x15, 0xC4.toByte(), 0x89.toByte(),
        0, 0, 0, 0x0B, 0x49, 0x44, 0x41, 0x54, 0x78, 0xDA.toByte(), 0x62, 0, 2, 0, 0, 5, 0, 1, 0x0D, 0x0A, 0x2D, 0xB4.toByte(),
        0, 0, 0, 0, 0x49, 0x45, 0x4E, 0x44, 0xAE.toByte(), 0x42, 0x60, 0x82.toByte(),
    )

    private val tinyJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0, 16) + ByteArray(400) { (it * 7).toByte() }

    private val tinyWebp = "RIFF....WEBPVP8 ".toByteArray() + ByteArray(90)

    private fun tsPackets(count: Int) = ByteArray(188 * count) { if (it % 188 == 0) 0x47 else (it % 251).toByte() }

    @Test
    fun segmentsHiddenBehindAPictureAreServedAsPlainTransportStream() {
        val ts = tsPackets(5)
        // Nothing is behind them, or only what may be chance: too little, and not up to the end of the file.
        val pictures = mapOf("picture" to tinyPng, "chance" to tinyPng + tsPackets(4) + 1, "large" to ("GIF89a".toByteArray() + ByteArray(65_536 - 6 - 376) + tsPackets(2) + ByteArray(9_000)))
        LocalServer { ex ->
            when (ex.requestURI.path) {
                "/disguised" -> ex.respond(200, tinyPng + ts, "image/png")
                "/unnamed" -> ex.respond(200, tinyPng + ts, "application/octet-stream")
                "/jpeg" -> ex.respond(200, tinyJpeg + ts, "image/jpeg")
                // As far on as ffmpeg would look for it.
                "/gif" -> ex.respond(200, "GIF89a".toByteArray() + ByteArray(64_500) + ts, "image/gif")
                "/webp" -> ex.respond(200, tinyWebp + ts, "image/webp")
                // It starts with the byte that a packet starts with, and is just as long.
                "/packet" -> ex.respond(200, "GIF89a".toByteArray() + ByteArray(182) + ts, "image/gif")
                else -> ex.respond(200, pictures[ex.requestURI.path.drop(1)] ?: (tinyPng + tsPackets(ex.requestURI.path.drop(1).toInt())), "image/png")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                for (name in listOf("disguised", "unnamed", "jpeg", "gif", "webp", "packet")) for (download in listOf(false, true)) {
                    val segment = client.get(proxy.register("${upstream.url}/$name", emptyMap(), null, decryptHls = download, signed = download))
                    assertContentEquals(ts, segment.readRawBytes())
                    assertEquals("video/mp2t", segment.headers[HttpHeaders.ContentType])
                    assertEquals(ts.size.toString(), segment.headers[HttpHeaders.ContentLength])
                }
                // The last bit of the sound is often as short as this.
                for (count in 2..4) for (download in listOf(false, true)) {
                    assertContentEquals(tsPackets(count), client.get(proxy.register("${upstream.url}/$count", emptyMap(), null, decryptHls = download, signed = download)).readRawBytes())
                }
                // A real picture passes through as it is.
                for ((name, body) in pictures) {
                    val picture = client.get(proxy.register("${upstream.url}/$name", emptyMap(), null))
                    assertContentEquals(body, picture.readRawBytes())
                    assertEquals("image/png", picture.headers[HttpHeaders.ContentType])
                }
            }
        }
    }

    /** ffmpeg asks for every segment with `Range: bytes=0-`, and some CDNs answer that with a 206 of the whole file. */
    @Test
    fun aDisguisedSegmentServedAsOneFullRangeIsStrippedToo() {
        val ts = tsPackets(5)
        val file = tinyPng + ts
        LocalServer { ex ->
            when (ex.requestURI.path) {
                "/full" -> ex.respond(206, file, "image/png", mapOf("Content-Range" to "bytes 0-${file.size - 1}/${file.size}", "Accept-Ranges" to "bytes"))
                "/plain" -> ex.respond(200, file, "image/png", mapOf("Accept-Ranges" to "bytes"))
                "/part" -> ex.respond(206, file, "image/png", mapOf("Content-Range" to "bytes 0-${file.size - 1}/99999", "Accept-Ranges" to "bytes"))
                else -> ex.respond(404, "")
            }
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                for (path in listOf("/full", "/plain")) {
                    val res = client.get(proxy.register("${upstream.url}$path", emptyMap(), null)) { header(HttpHeaders.Range, "bytes=0-") }
                    assertEquals(200, res.status.value, path)
                    assertContentEquals(ts, res.readRawBytes(), path)
                    assertEquals("video/mp2t", res.headers[HttpHeaders.ContentType], path)
                    assertEquals(ts.size.toString(), res.headers[HttpHeaders.ContentLength], path)
                    assertEquals(null, res.headers[HttpHeaders.ContentRange], path)
                    assertEquals(null, res.headers[HttpHeaders.AcceptRanges], path)
                }
                val part = client.get(proxy.register("${upstream.url}/part", emptyMap(), null)) { header(HttpHeaders.Range, "bytes=0-${file.size - 1}") }
                assertEquals(206, part.status.value)
                assertContentEquals(file, part.readRawBytes(), "a real part keeps its bytes")
                assertEquals("bytes 0-${file.size - 1}/99999", part.headers[HttpHeaders.ContentRange])
                assertEquals("bytes", part.headers[HttpHeaders.AcceptRanges])
            }
        }
    }

    /** A client resuming such a segment counts from after the picture; the host would count from before it. */
    @Test
    fun aDisguisedSegmentIsServedWholeToAClientResumingIt() {
        val ts = tsPackets(8)
        val file = tinyPng + ts
        LocalServer { ex ->
            val from = ex.requestHeaders.getFirst("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
            if (from == null) ex.respond(200, file, "image/png", mapOf("Accept-Ranges" to "bytes"))
            else ex.respond(206, file.copyOfRange(from, file.size), "image/png", mapOf("Content-Range" to "bytes $from-${file.size - 1}/${file.size}"))
        }.use { upstream ->
            val proxy = StreamProxy()
            testApplication {
                routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                val path = proxy.register("${upstream.url}/seg", emptyMap(), null)
                assertContentEquals(ts, client.get(path).readRawBytes())
                val again = client.get(path) { header(HttpHeaders.Range, "bytes=376-") }
                assertEquals(200, again.status.value, "not a part, so the client starts the segment over")
                assertContentEquals(ts, again.readRawBytes())
            }
        }
    }

    /** Players and yt-dlp try a 502 again; a 500 says this server broke, and is logged with a stack trace each time. */
    @Test
    fun aHostThatIsDownIsABadGateway() {
        val address = LocalServer { }.use { it.url }
        val proxy = StreamProxy()
        testApplication {
            routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
            for (name in listOf("index.m3u8", "seg-1.ts", "manifest.mpd")) {
                assertEquals(502, client.get(proxy.register("$address/$name", emptyMap(), null)).status.value, name)
            }
        }
    }

    /** What this server fetches whole to decrypt it keeps the host's own answer: yt-dlp gives up on a 403 but not on a 503. */
    @Test
    fun aRefusedKeyIsAnsweredTheWayTheHostDid() {
        var status = 403
        LocalServer { ex ->
            when (ex.requestURI.path) {
                "/index.m3u8" -> ex.respond(200, "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\"\n#EXTINF:4.0,\nseg.ts\n#EXT-X-ENDLIST\n", "application/vnd.apple.mpegurl")
                "/key" -> ex.respond(status, "")
                else -> ex.respond(200, ByteArray(1600), "video/mp2t")
            }
        }.use { upstream ->
            for (code in listOf(403, 503)) {
                status = code
                val proxy = StreamProxy()
                testApplication {
                    routing { get("/proxy/{token}/{encoded}/{name?}") { proxy.serve(call, call.parameters["token"]!!, call.parameters["encoded"]!!) } }
                    val playlist = client.get(proxy.register("${upstream.url}/index.m3u8", emptyMap(), null, decryptHls = true, decryptAes128 = true)).bodyAsText()
                    assertEquals(code, client.get(playlist.lines().first { it.startsWith("/proxy/") }).status.value, playlist)
                }
            }
        }
    }
}
