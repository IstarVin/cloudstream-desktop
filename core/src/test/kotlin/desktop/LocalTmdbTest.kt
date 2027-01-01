package desktop

import com.sun.net.httpserver.HttpExchange
import desktop.api.Catalog
import desktop.api.Details
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.local.LocalDetails
import desktop.local.LocalKind
import desktop.local.LocalLibrary
import desktop.local.LocalProvider
import desktop.local.LocalSort
import desktop.local.Match
import desktop.local.PlainStorage
import desktop.local.Tmdb
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.net.URLDecoder
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the library makes of TMDB's answers. */
class LocalTmdbTest {
    private class Entry(val id: Int, val name: String, val year: Int?, val votes: Int = 100, val original: String = name, val seasons: Map<Int, Int> = emptyMap(), val status: String = "Ended", val imdb: String? = null)

    private val movies = mutableListOf<Entry>()
    private val shows = mutableListOf<Entry>()
    private val asked = ConcurrentLinkedQueue<String>()
    private val accepted = mutableSetOf("k")
    /** The keys that came with the requests to each, null for none. */
    private val sentToTmdb = ConcurrentLinkedQueue<String>()
    private val sentToMirror = ConcurrentLinkedQueue<Map<String, String>>()
    /** Answers with this instead, and how often. */
    @Volatile private var trouble: Pair<Int, Int>? = null

    private val tmdb = LocalServer { ex ->
        val query = query(ex)
        val path = ex.requestURI.path
        asked += path + (query["append_to_response"]?.takeIf { "season/" in it }?.let { "?$it" } ?: "")
        trouble?.let { (code, times) ->
            trouble = if (times > 1) code to times - 1 else null
            return@LocalServer ex.respond(code, """{"status_message":"no"}""", "application/json", mapOf("Retry-After" to "1"))
        }
        query["api_key"]?.let { sentToTmdb += it }
        if (query["api_key"] !in accepted) return@LocalServer ex.respond(401, "{}")
        answer(ex, path, query)
    }

    private val mirror = LocalServer { ex ->
        val query = query(ex)
        sentToMirror += query
        answer(ex, ex.requestURI.path, query)
    }

    private fun query(ex: HttpExchange) = ex.requestURI.rawQuery.orEmpty().split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun answer(ex: HttpExchange, path: String, query: Map<String, String>) {
        val show = "/tv" in path
        val all = if (show) shows else movies
        val parts = path.trim('/').split('/')
        fun hit(e: Entry, show: Boolean) =
            if (show) """{"id":${e.id},"name":"${e.name}","original_name":"${e.original}","first_air_date":"${e.year ?: ""}","vote_count":${e.votes},"poster_path":null}"""
            else """{"id":${e.id},"title":"${e.name}","original_title":"${e.original}","release_date":"${e.year?.let { "$it-05-01" } ?: ""}","vote_count":${e.votes},"poster_path":"/p${e.id}.jpg"}"""
        when (parts[0]) {
            "search" -> {
                val words = query.getValue("query").lowercase().split(' ')
                val year = (query["year"] ?: query["first_air_date_year"])?.toInt()
                val hits = all.filter { e -> words.all { it in e.name.lowercase() || it in e.original.lowercase() } && (year == null || e.year == year) }
                ex.respond(200, """{"results":[${hits.joinToString(",") { hit(it, show) }}]}""", "application/json")
            }
            "find" -> {
                fun found(list: List<Entry>, show: Boolean) = list.filter { it.imdb == parts[1] }.joinToString(",") { hit(it, show) }
                ex.respond(200, """{"movie_results":[${found(movies, false)}],"tv_results":[${found(shows, true)}]}""", "application/json")
            }
            else -> {
                val e = all.firstOrNull { it.id == parts[1].toInt() } ?: return ex.respond(404, "{}")
                val name = if (query["language"] == "de-DE") "${e.name} (de)" else e.name
                val seasons = query["append_to_response"].orEmpty().split(',').filter { it.startsWith("season/") }.map { it.removePrefix("season/").toInt() }.joinToString("") { s ->
                    ""","season/$s":{"episodes":[${(1..(e.seasons[s] ?: 0)).joinToString(",") { n -> """{"episode_number":$n,"name":"E$s-$n","overview":"","still_path":"/s$s-$n.jpg","air_date":"2017-12-0$s","runtime":50,"vote_average":8.1}""" }}]}"""
                }
                ex.respond(
                    200,
                    """{"id":${e.id},"${if (show) "name" else "title"}":"$name","original_${if (show) "name" else "title"}":"${e.original}","${if (show) "first_air_date" else "release_date"}":"${e.year}-01-02",
                    "overview":"About ${e.name}","poster_path":"/p${e.id}.jpg","backdrop_path":"/b${e.id}.jpg","genres":[{"id":1,"name":"Crime"}],"vote_average":7.9,"runtime":${if (show) "null" else "170"},"status":"${e.status}",
                    "external_ids":{"imdb_id":${e.imdb?.let { "\"$it\"" }}},"images":{"logos":[{"file_path":"/l.svg","iso_639_1":"en"},{"file_path":"/l.png","iso_639_1":"en"}]},
                    "credits":{"cast":[{"name":"Al Pacino","character":"Hanna","profile_path":"/a.jpg"}]},"videos":{"results":[{"key":"yt","site":"YouTube","type":"Trailer"},{"key":"no","site":"YouTube","type":"Clip"}]},
                    "release_dates":{"results":[{"iso_3166_1":"US","release_dates":[{"certification":""},{"certification":"R"}]}]},
                    "seasons":[${e.seasons.entries.joinToString(",") { (s, n) -> """{"season_number":$s,"episode_count":$n,"name":"Season $s"}""" }}]$seasons}""",
                    "application/json",
                )
            }
        }
    }

    private val root = createTempDirectory().toFile().canonicalFile
    private val db = Database(File(createTempDirectory().toFile(), "test.db"))
    private val settings = Settings(db, Settings.localDefaults + (Settings.LOCAL_TMDB_KEY to "k"))
    private val library = LocalLibrary(db, settings, PlainStorage(listOf(root)), tmdb.url) { LocalLibrary.Address("/api/local/files/$it") }
    private val store = Store(db)
    private val catalog = Catalog(
        library::providers, { id -> library.providers().firstOrNull { it.id == id } }, { _, _ -> }, { null }, store,
    ).also { c -> library.onChanged = { c.forget(LocalProvider.ID) } }

    private var size = 1000
    private fun file(path: String) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(++size)) }
    private fun set(key: String, value: String) = settings.update(JsonObject(mapOf(key to JsonPrimitive(value))))
    /** Reads the folders and looks everything up. */
    private fun read() = runBlocking {
        if (library.folders.isEmpty()) library.addFolder(root.path, null, LocalKind.AUTO)
        library.scanNow()
        library.matchNow()
    }
    private fun all() = library.titlesIn(LocalLibrary.Section("All", null, false, LocalSort.NAME))
    private fun details(name: String): Details = runBlocking { catalog.details(LocalProvider.ID, LocalProvider.url(all().single { it.name == name }.id), nsfw = false) }
    private fun matches() = library.known(unsure = false).associate { it.name to (it.match to it.tmdbId) }

    @AfterTest
    fun close() {
        tmdb.close()
        mirror.close()
    }

    @Test
    fun `a film gets everything TMDB knows about it`() {
        movies += Entry(949, "Heat", 1995, imdb = "tt0113277")
        file("heat.1995.1080p.mkv")
        read()
        val heat = details("Heat")
        assertEquals("About Heat", heat.plot)
        assertEquals("https://image.tmdb.org/t/p/w500/p949.jpg", heat.poster)
        assertEquals("https://image.tmdb.org/t/p/original/b949.jpg", heat.background)
        assertEquals("https://image.tmdb.org/t/p/w500/l.png", heat.logo)
        assertEquals(listOf("Crime"), heat.tags)
        assertEquals(170, heat.duration)
        assertEquals("R", heat.contentRating)
        assertEquals("tt0113277", heat.imdbId)
        assertEquals(listOf("Al Pacino" to "Hanna"), heat.actors.map { it.name to it.role })
        assertEquals(listOf("https://www.youtube.com/watch?v=yt"), heat.trailers)
        val card = runBlocking { catalog.home(LocalProvider.ID, 0, 1, false) }.rows.single().items.single()
        assertEquals("Heat" to heat.poster, card.name to card.poster)
        val folder = library.folders.single()
        library.saveFolder(folder.id) { it.copy(wide = true) }
        assertEquals("https://image.tmdb.org/t/p/w780/b949.jpg", runBlocking { catalog.home(LocalProvider.ID, 0, 1, false) }.rows.single().items.single().poster)
    }

    @Test
    fun `a show gets its episodes, and only the seasons that are there are asked for`() {
        shows += Entry(70523, "Dark", 2017, seasons = mapOf(0 to 1, 1 to 10, 2 to 8, 3 to 8))
        file("Dark/Season 1/Dark S01E01.mkv")
        file("Dark/Season 1/Dark S01E02E03.mkv")
        read()
        val dark = details("Dark")
        assertEquals(listOf("E1-1", "E1-2 / E1-3"), dark.episodes.map { it.name })
        assertEquals("https://image.tmdb.org/t/p/w300/s1-1.jpg" to 50, dark.episodes[0].run { poster to runtime })
        assertEquals("Completed", dark.showStatus)
        assertEquals(listOf("/tv/70523?season/1"), asked.filter { '?' in it })

        // A season that comes later is asked for at once, and nothing when there is nothing new.
        file("Dark/Season 2/Dark S02E01.mkv")
        read()
        assertEquals("E2-1", details("Dark").episodes.last().name)
        val before = asked.size
        read()
        assertEquals(before, asked.size)
    }

    @Test
    fun `it is only matched when it is clear which one it is`() {
        movies += listOf(
            Entry(1, "Dune", 1984), Entry(2, "Dune", 2021), Entry(3, "The Thing", 1982, votes = 5000), Entry(4, "The Thing", 1950, votes = 10),
            Entry(5, "Wonder Woman 1984", 2020), Entry(6, "Twins of Evil", 1971), Entry(7, "Twins of Steel", 1980), Entry(8, "Los Otros", 2001, original = "The Others"),
        )
        file("Dune (2021).mkv")
        // By the release in another country.
        file("Dune (1985).mkv")
        file("The Thing.mkv")
        file("Wonder Woman 1984.mkv")
        file("Twins.mkv")
        file("The Others.mkv")
        file("Nothing Like It (2011).mkv")
        read()
        val found = library.known(unsure = false).associate { "${it.name} ${it.year}" to it.tmdbId }
        assertEquals(
            mapOf("Dune 2021" to 2, "Dune 1985" to 1, "The Thing null" to 3, "Twins null" to null, "The Others null" to 8, "Nothing Like It 2011" to null),
            found.filterKeys { "Wonder" !in it },
        )
        assertEquals(5, library.known(unsure = false).single { "Wonder" in it.name }.tmdbId)
        assertEquals(listOf("Nothing Like It", "Twins"), library.known(unsure = true).map { it.name })
        assertEquals(2, library.tmdbState.unsure)
        // Those keep the names of their files, and the others are found by either name.
        assertNotNull(all().single { it.name == "Twins" })
        assertEquals(listOf("Los Otros"), library.search("the others").map { it.name })
        assertEquals(listOf("Los Otros"), library.search("otros").map { it.name })
    }

    @Test
    fun `an id in the name counts, unless it is wrong`() {
        movies += listOf(Entry(1, "Solaris", 1972), Entry(2, "Solaris", 2002, imdb = "tt0307479"), Entry(3, "Stalker", 1979))
        file("Solaris [imdbid-tt0307479].mkv")
        file("Stalker (1979) {tmdb-999}.mkv")
        read()
        assertEquals(mapOf("Solaris" to (Match.PICKED to 2), "Stalker" to (Match.AUTO to 3)), matches())
    }

    @Test
    fun `two names of one film are one title, until somebody says otherwise`() {
        movies += listOf(Entry(1, "Spirited Away", 2001, original = "Sen to Chihiro"), Entry(2, "Something Else", 2001))
        file("Spirited Away (2001).mkv")
        file("Sen to Chihiro (2001).mkv")
        library.addFolder(root.path, null, LocalKind.AUTO)
        runBlocking { library.scanNow() }
        for (t in all()) LocalProvider.url(t.id).let { store.saveProgress(LocalProvider.ID, it, it, null, 100.0, 1000.0, false) }
        runBlocking { library.matchNow() }
        val one = all().single()
        assertEquals(2, one.files.size)
        assertEquals(100.0, details("Spirited Away").movieProgress?.position)

        for (t in library.known(unsure = false)) {
            runBlocking { library.pick(t.id, 2) }
            assertEquals(listOf("Something Else", "Spirited Away"), all().map { it.name })
            assertTrue(all().all { it.files.size == 1 })
            runBlocking { library.pick(t.id, 1) }
            assertEquals(listOf("Spirited Away"), all().map { it.name })
            assertEquals(100.0, details("Spirited Away").movieProgress?.position)
        }
    }

    /** Two copies of one film under different names, and what was watched of it: the title that is shown, and the one under it. */
    private fun twoCopies(): Pair<Long, Long> {
        movies += listOf(Entry(1, "Spirited Away", 2001, original = "Sen to Chihiro"), Entry(2, "Heat", 2001))
        file("Spirited Away (2001).mkv")
        file("Sen to Chihiro (2001).mkv")
        read()
        val shown = all().single().id
        val url = LocalProvider.url(shown)
        store.touchHistory(LocalProvider.ID, url, "Spirited Away", null, "Movie", false)
        store.saveProgress(LocalProvider.ID, url, url, null, 100.0, 1000.0, false)
        store.setBookmark(LocalProvider.ID, url, "Spirited Away", null, "Movie", false, "watching")
        return shown to library.known(unsure = false).single { it.id != shown }.id
    }
    private fun nameOf(title: Long) = library.known(unsure = false).single { it.id == title }.name
    private fun rename(from: String, to: String) = assertTrue(File(root, "$from (2001).mkv").renameTo(File(root, "$to (2001) 720p.mkv")))
    private fun assertWatched(name: String) {
        val film = details(name)
        assertEquals(100.0, film.movieProgress?.position)
        assertEquals("watching", film.bookmarked)
        assertEquals(listOf(film.url), store.history().map { it.url })
    }

    @Test
    fun `the shown copy of a film can get the name of the other one`() {
        val (shown, under) = twoCopies()
        rename(nameOf(shown), nameOf(under))
        repeat(2) {
            read()
            assertEquals(2, all().single().files.size)
            assertWatched("Spirited Away")
        }
    }

    @Test
    fun `the other copy of a film can get the name of the shown one`() {
        val (shown, under) = twoCopies()
        rename(nameOf(under), nameOf(shown))
        repeat(2) {
            read()
            assertEquals(2, all().single().files.size)
            assertWatched("Spirited Away")
        }
    }

    private fun becomesAnotherFilm(copy: (Pair<Long, Long>) -> Long) {
        val copies = twoCopies()
        file("Heat (2001).mkv")
        read()
        rename(nameOf(copy(copies)), "Heat")
        read()
        assertEquals(mapOf("Heat" to 2, "Spirited Away" to 1), all().associate { it.name to it.files.size })
        assertWatched("Spirited Away")
    }

    @Test
    fun `the shown copy of a film leaves what was watched when it gets the name of another film`() = becomesAnotherFilm { it.first }

    @Test
    fun `the other copy of a film leaves what was watched when it gets the name of another film`() = becomesAnotherFilm { it.second }

    @Test
    fun `what somebody picked stays`() = runBlocking {
        movies += listOf(Entry(1, "Heat", 1995), Entry(2, "Heat", 1986))
        file("Heat (1995).mkv")
        read()
        val heat = library.known(unsure = false).single()
        assertEquals(listOf(1), library.candidates(heat.id, null, null).map { it.id })
        assertEquals(listOf(1, 2), library.candidates(heat.id, "heat", null).map { it.id })
        assertEquals(listOf(2), library.candidates(heat.id, "https://www.themoviedb.org/movie/2-heat", null).map { it.id })
        library.pick(heat.id, 2)
        library.scanNow()
        library.matchNow()
        assertEquals(Match.PICKED to 2, matches()["Heat"])
        library.pick(heat.id, null)
        library.matchNow()
        assertEquals(Match.NONE to null, matches()["Heat"])
        assertNull(all().single().details)
        library.lookUpAgain(heat.id)
        library.matchNow()
        assertEquals(Match.AUTO to 1, matches()["Heat"])
        assertFailsWith<desktop.api.NotFound> { library.pick(heat.id, 99) }
        Unit
    }

    @Test
    fun `episodes numbered through all seasons are shown in theirs`() {
        shows += Entry(1, "Naruto", 2002, seasons = mapOf(1 to 3, 2 to 4))
        (1..6).forEach { file("Naruto/[Group] Naruto - 0$it.mkv") }
        read()
        val naruto = details("Naruto")
        assertEquals(listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2, 2 to 3), naruto.episodes.map { it.season to it.episode })
        assertEquals("E2-3", naruto.episodes.last().name)
        // Its data is what it was before TMDB was asked.
        assertTrue(naruto.episodes.last().data.endsWith("/1x6"))
        assertEquals(1, library.filesOf(naruto.episodes.last().data).size)

        val through = LocalDetails("One Piece", seasons = mapOf(1 to 61, 2 to 16), episodes = mapOf("2x62" to LocalDetails.Episode()))
        assertEquals(2 to 62, through.place(1, 62))
        assertEquals(3 to 1, through.place(3, 1))
    }

    @Test
    fun `another language is asked for, and the names of the files come back without TMDB`() {
        movies += Entry(1, "Heat", 1995)
        file("heat.1995.mkv")
        read()
        set(Settings.LOCAL_TMDB_LANGUAGE, "de-DE")
        read()
        assertEquals("Heat (de)", all().single().name)
        settings.update(JsonObject(mapOf(Settings.LOCAL_TMDB to JsonPrimitive(false))))
        file("other.mkv")
        val before = asked.size
        read()
        assertEquals(listOf("heat", "other"), all().map { it.name })
        assertEquals(before, asked.size)
        assertFailsWith<IllegalArgumentException> { set(Settings.LOCAL_TMDB_LANGUAGE, "German") }
    }

    @Test
    fun `trouble with TMDB costs nothing that was there`() {
        movies += listOf(Entry(1, "Heat", 1995), Entry(2, "Alien", 1979))
        file("Heat (1995).mkv")
        // Too many requests: it waits as long as TMDB says.
        trouble = 429 to 1
        read()
        assertNull(library.tmdbState.error)
        assertEquals(1, library.tmdbState.matched)

        file("Alien (1979).mkv")
        set(Settings.LOCAL_TMDB_KEY, "wrong")
        read()
        assertTrue("key" in library.tmdbState.error!!)
        assertEquals(mapOf("Heat" to (Match.AUTO to 1), "Alien" to (Match.NEW to null)), matches())
        set(Settings.LOCAL_TMDB_KEY, "k")
        read()
        assertNull(library.tmdbState.error)
        assertEquals(2, library.tmdbState.matched)

        file("Later (2000).mkv")
        tmdb.close()
        read()
        assertTrue("reached" in library.tmdbState.error!!)
        assertEquals(Match.NEW, matches().getValue("Later").first)
        assertEquals("About Heat", details("Heat").plot)
    }

    @Test
    fun `other videos are never looked up`() {
        file("Heat (1995).mkv")
        library.addFolder(root.path, null, LocalKind.OTHER)
        read()
        assertTrue(asked.isEmpty())
        assertTrue(library.known(unsure = false).isEmpty())
    }

    /** A library that has a mirror to turn to, with [api] for TMDB. */
    private fun mirrored(api: String = tmdb.url) =
        LocalLibrary(db, settings, PlainStorage(listOf(root)), api, tmdbMirror = mirror.url) { LocalLibrary.Address("/$it") }

    private fun read(library: LocalLibrary) = runBlocking {
        if (library.folders.isEmpty()) library.addFolder(root.path, null, LocalKind.AUTO)
        library.scanNow()
        library.matchNow()
    }

    @Test
    fun `a refused key gives way to the next one`() {
        movies += Entry(949, "Heat", 1995)
        file("Heat (1995).mkv")
        accepted += Tmdb.SITE_KEY
        set(Settings.LOCAL_TMDB_KEY, "wrong")
        val library = mirrored()
        read(library)
        assertEquals(1, library.tmdbState.matched)
        assertTrue("your API key" in library.tmdbState.error!!)
        assertEquals("wrong", sentToTmdb.first())
        assertTrue(Tmdb.SITE_KEY in sentToTmdb)
        assertTrue(sentToMirror.isEmpty())
    }

    @Test
    fun `the mirror answers without a key when TMDB takes none`() {
        movies += Entry(949, "Heat", 1995)
        file("Heat (1995).mkv")
        accepted.clear()
        val library = mirrored()
        read(library)
        assertEquals(1, library.tmdbState.matched)
        assertTrue(sentToMirror.isNotEmpty())
        assertTrue(sentToMirror.none { "api_key" in it })
        // Each key is tried, and not again for every request after it.
        assertTrue(sentToTmdb.count { it == "k" } <= 4, "$sentToTmdb")
    }

    @Test
    fun `the mirror answers when TMDB can't be reached`() {
        movies += Entry(949, "Heat", 1995)
        file("Heat (1995).mkv")
        val gone = LocalServer { }.let { server -> server.url.also { server.close() } }
        val library = mirrored(gone)
        read(library)
        assertEquals(1, library.tmdbState.matched)
        assertNull(library.tmdbState.error)
        assertTrue(sentToMirror.none { "api_key" in it })
    }
}
