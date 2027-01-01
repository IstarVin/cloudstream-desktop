package desktop

import desktop.api.Catalog
import desktop.api.Details
import desktop.config.Settings
import desktop.db.Database
import desktop.db.Store
import desktop.links.ClientStreams
import desktop.links.LinkService
import desktop.links.StreamProxy
import desktop.local.LocalKind
import desktop.local.LocalLibrary
import desktop.local.LocalProvider
import desktop.local.LocalSort
import desktop.local.LocalStorage
import desktop.local.PlainStorage
import desktop.plugins.PluginHost
import desktop.sync.LibraryPart
import desktop.sync.SyncJournal
import desktop.sync.WatchPart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import java.io.File
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The source made of files on the server, from the folders to what a player gets. */
class LocalLibraryTest {
    private val root = createTempDirectory().toFile().canonicalFile
    private val db = Database(File(createTempDirectory().toFile(), "test.db"))
    private val settings = Settings(db, Settings.localDefaults)
    private val library = LocalLibrary(db, settings, PlainStorage(listOf(root))) { LocalLibrary.Address("/api/local/files/$it") }
    private val journal = SyncJournal(db)
    private val store = Store(db, journal)
    private val catalog = Catalog(
        library::providers, { id -> library.providers().firstOrNull { it.id == id } }, { _, _ -> }, { null }, store,
    ).also { c -> library.onChanged = { c.forget(LocalProvider.ID) } }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val links = LinkService(scope, store) { _, _ -> }.also { it.subtitleFile = library::subtitle }

    private var size = 1000
    /** Each with a size of its own, by which a moved one is known again. */
    private fun file(path: String, bytes: Int = ++size) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }
    private fun add(path: String, kind: LocalKind = LocalKind.AUTO, name: String? = null) = library.addFolder(File(root, path).path, name, kind)
    private fun scan() = runBlocking { library.scanNow() }
    private fun all() = library.titlesIn(LocalLibrary.Section("All", null, false, LocalSort.NAME))
    private fun names() = all().map { it.name }
    private fun details(name: String): Details = runBlocking { catalog.details(LocalProvider.ID, LocalProvider.url(all().single { it.name == name }.id), nsfw = false) }
    private fun links(data: String) = runBlocking { links.resolve(library.providers().single(), data, fresh = true).also { it.job.join() } }

    @Test
    fun `the source is there once it has a folder, with a section for each that is on Home`() = runBlocking {
        file("Films/Heat (1995).mkv")
        file("Shows/Dark/Season 1/Dark S01E01.mkv")
        assertTrue(library.providers().isEmpty())
        val films = add("Films")
        add("Shows", name = "Series")
        scan()
        assertEquals(listOf("Recently added", "Films", "Series"), catalog.homeSections(LocalProvider.ID, false).map { it.name })
        assertEquals(listOf("Heat"), catalog.home(LocalProvider.ID, 1, 1, false).rows.single().items.map { it.name })
        assertEquals(listOf("Dark"), catalog.home(LocalProvider.ID, 2, 1, false).rows.single().items.map { it.name })

        library.saveFolder(films.id) { it.copy(onHome = false) }
        assertEquals(listOf("Recently added", "Series"), catalog.homeSections(LocalProvider.ID, false).map { it.name })
        library.deleteFolder(films.id)
        assertEquals(listOf("Series"), catalog.homeSections(LocalProvider.ID, false).map { it.name })
        scan()
        assertEquals(listOf("Dark"), names())
    }

    @Test
    fun `a show has its episodes in order, and a film all its files as links`() {
        file("Dark/Season 2/Dark S02E01.mkv")
        file("Dark/Season 1/Dark S01E02 - Lies.mkv")
        file("Dark/Season 1/Dark S01E01.mkv")
        file("Dark/Season 1/Sample/sample.mkv")
        file("Heat (1995)/Heat (1995) 1080p.mkv", 5000)
        file("Heat (1995)/Heat.1995.2160p.mkv", 6000)
        file("Heat (1995)/Heat.1995.2160p.en.srt")
        add(".")
        scan()
        assertEquals(listOf("Dark", "Heat"), names())
        val dark = details("Dark")
        assertEquals("series", dark.kind)
        assertEquals(listOf(1 to 1, 1 to 2, 2 to 1), dark.episodes.map { it.season to it.episode })
        assertEquals("Lies", dark.episodes[1].name)
        assertFalse(dark.downloadable)

        val heat = details("Heat")
        assertEquals(1995, heat.year)
        val set = links(heat.movieData!!)
        assertNull(set.error)
        assertEquals(listOf(2160, 1080), set.links.map { it.link.quality })
        assertTrue(set.links.all { it.playable })
        assertEquals("en", set.subtitles.single().sub.lang)
        runBlocking {
            val streams = ClientStreams(links, StreamProxy(scope))
            val stream = streams.stream(set.links.first().id, direct = true, proxyAll = false)
            assertEquals(6000, library.file(stream.url.substringAfterLast('/').toLong())!!.length)
            assertTrue(streams.subtitle(set.subtitles.single().id).second.isNotEmpty())
        }
    }

    @Test
    fun `a renamed or moved file keeps what was watched of it`() {
        val film = file("Films/heat.mkv")
        val episode = file("Shows/Drak/Drak S01E01.mkv")
        add("Films")
        add("Shows")
        scan()
        val heat = details("heat")
        store.saveProgress(LocalProvider.ID, heat.url, heat.movieData!!, null, 100.0, 1000.0, false)
        store.touchHistory(LocalProvider.ID, heat.url, heat.name, null, heat.type, false)
        val drak = details("Drak")
        store.saveProgress(LocalProvider.ID, drak.url, drak.episodes.single().data, null, 200.0, 1000.0, false)

        file("Films/Heat (1995)/x").delete()
        Files.move(film.toPath(), File(root, "Films/Heat (1995)/Heat (1995).mkv").toPath())
        file("Shows/Dark/x").delete()
        Files.move(episode.toPath(), File(root, "Shows/Dark/Dark S01E01.mkv").toPath())
        scan()
        assertEquals(listOf("Dark", "Heat"), names())
        assertEquals(100.0, details("Heat").movieProgress?.position)
        assertEquals(heat.url, details("Heat").url)
        assertEquals(200.0, details("Dark").episodes.single().progress?.position)
    }

    @Test
    fun `a file renamed to what is there already brings its history along`() {
        file("Heat (1995) 1080p.mkv")
        val other = file("haet.mkv")
        add(".")
        scan()
        val wrong = details("haet")
        store.saveProgress(LocalProvider.ID, wrong.url, wrong.movieData!!, null, 100.0, 1000.0, false)
        store.setBookmark(LocalProvider.ID, wrong.url, wrong.name, null, wrong.type, false, "Watching")
        other.renameTo(File(root, "Heat (1995) 720p.mkv"))
        scan()
        val heat = details("Heat")
        assertEquals(100.0, heat.movieProgress?.position)
        assertEquals("Watching", heat.bookmarked)
        assertEquals(2, links(heat.movieData!!).links.size)
    }

    @Test
    fun `a drive that isn't there keeps its titles until it is back`() {
        file("Drive/Heat (1995).mkv")
        file("Here/Alien (1979).mkv")
        add("Drive")
        add("Here")
        scan()
        val heat = details("Heat")
        val drive = File(root, "Drive")
        val away = File(root, "away")
        drive.renameTo(away)
        scan()
        assertEquals(listOf("Alien", "Heat"), names())
        assertNotNull(library.folders.first().error)
        assertTrue("connected" in links(heat.movieData!!).error!!)
        // Its empty place is no different.
        drive.mkdir()
        scan()
        assertEquals(listOf("Alien", "Heat"), names())
        drive.delete()
        away.renameTo(drive)
        scan()
        assertNull(library.folders.first().error)
        assertEquals(heat.url, details("Heat").url)
        assertNull(links(heat.movieData!!).error)
    }

    @Test
    fun `a file that is gone is forgotten, and known again when it comes back`() {
        file("Alien (1979).mkv")
        val film = file("Heat (1995).mkv")
        add(".")
        scan()
        val before = details("Heat")
        film.delete()
        scan()
        assertEquals(listOf("Alien"), names())
        assertTrue("no longer" in links(before.movieData!!).error!!)
        file("Heat (1995).mkv")
        scan()
        assertEquals(before.url, details("Heat").url)
    }

    @Test
    fun `a film in place of another one is a change, and reading the same again is none`() = runBlocking {
        file("Heat (1995).mkv")
        file("Twins (1988).mkv")
        add(".")
        scan()
        val before = library.version
        assertEquals(listOf("Heat", "Twins"), catalog.home(LocalProvider.ID, 0, 1, false).rows.single().items.map { it.name }.sorted())
        scan()
        assertEquals(before, library.version)
        File(root, "Twins (1988).mkv").delete()
        file("Alien (1979).mkv")
        scan()
        assertTrue(library.version != before)
        assertEquals(listOf("Alien", "Heat"), catalog.home(LocalProvider.ID, 0, 1, false).rows.single().items.map { it.name }.sorted())
    }

    @Test
    fun `a folder that leaves the library is given back`() {
        val released = mutableListOf<String>()
        val storage = object : LocalStorage by PlainStorage(listOf(root)) {
            override fun release(location: String) { released += location }
        }
        val library = LocalLibrary(db, settings, storage) { LocalLibrary.Address("/$it") }
        file("Films/Heat (1995).mkv")
        file("Anime/Trigun S01E01.mkv")
        library.addFolder(File(root, "Films").path, null, LocalKind.AUTO)
        val anime = library.addFolder(File(root, "Anime").path, null, LocalKind.AUTO)
        library.deleteFolder(anime.id)
        library.deleteFolder(anime.id)
        assertEquals(listOf(File(root, "Anime").path), released)
    }

    @Test
    fun `a folder inside another one takes its files`() {
        file("Media/Heat (1995).mkv")
        file("Media/Anime/Frieren/Frieren S01E01.mkv")
        add("Media")
        scan()
        val frieren = details("Frieren").url
        val anime = add("Media/Anime")
        scan()
        val sections = library.sections().associateBy { it.name }
        assertEquals(listOf("Heat"), library.titlesIn(sections.getValue("Media")).map { it.name })
        assertEquals(listOf("Frieren"), library.titlesIn(sections.getValue("Anime")).map { it.name })
        assertEquals(frieren, details("Frieren").url)
        library.deleteFolder(anime.id)
        scan()
        assertEquals(listOf("Frieren", "Heat"), library.titlesIn(library.sections().single()).map { it.name })
        assertEquals(frieren, details("Frieren").url)
    }

    @Test
    fun `other videos stand for themselves`() {
        file("Home/2019/Beach.mov")
        file("Home/2020/Beach.mov")
        add("Home", LocalKind.OTHER)
        scan()
        assertEquals(listOf("Beach", "Beach"), names())
        assertEquals(2, all().distinctBy { it.id }.size)
    }

    @Test
    fun `other videos keep what was watched of them when they come back`() {
        // Two of the same name and size, told apart by where they are.
        file("Home/2019/Beach.mov", 500)
        val second = file("Home/2020/Beach.mov", 500)
        file("Home/Party.mov", 600)
        fun watched() = all().associate { t ->
            t.files.single().path to runBlocking { catalog.details(LocalProvider.ID, LocalProvider.url(t.id), nsfw = false) }.movieProgress?.position
        }
        val home = add("Home", LocalKind.OTHER)
        scan()
        all().forEachIndexed { i, t -> LocalProvider.url(t.id).let { store.saveProgress(LocalProvider.ID, it, it, null, 100.0 + i, 1000.0, false) } }
        val before = watched()
        assertEquals(3, before.values.filterNotNull().distinct().size)

        library.deleteFolder(home.id)
        scan()
        assertTrue(all().isEmpty())
        // As part of the folder around it.
        val around = add(".", LocalKind.OTHER)
        scan()
        assertEquals(before.values.filterNotNull().toSet(), watched().values.toSet())
        library.deleteFolder(around.id)
        add("Home", LocalKind.OTHER)
        scan()
        assertEquals(before.values.filterNotNull().toSet(), watched().values.toSet())

        val now = watched()
        second.delete()
        scan()
        assertEquals(2, all().size)
        file("Home/2020/Beach.mov", 500)
        scan()
        assertEquals(now, watched())
        // Another video under the same name is a new one.
        second.delete()
        scan()
        file("Home/2020/Beach.mov", 700)
        scan()
        assertNull(watched().getValue("2020/Beach.mov"))
    }

    @Test
    fun `other videos in a folder added back are the same titles`() {
        file("Home/2019/Beach.mov", 500)
        file("Home/2020/Beach.mov", 500)
        val home = add("Home", LocalKind.OTHER)
        scan()
        val before = all().associate { it.files.single().path to it.id }
        library.deleteFolder(home.id)
        add("Home", LocalKind.OTHER)
        scan()
        assertEquals(before, all().associate { it.files.single().path to it.id })
    }

    @Test
    fun `a name without a year means the title of that name`() {
        file("The Matrix (1999).mkv")
        file("The.Matrix.1080p.mkv")
        file("Dune (1984).mkv")
        file("Dune (2021).mkv")
        add(".")
        scan()
        assertEquals(listOf("Dune", "Dune", "The Matrix"), names())
        assertEquals(1, runBlocking { catalog.home(LocalProvider.ID, 0, 1, false).rows.single().items.count { it.name == "The Matrix" } })
    }

    @Test
    fun `only folders under the roots can be added, and each once`() {
        val outside = createTempDirectory().toFile()
        assertFailsWith<IllegalArgumentException> { library.addFolder(outside.path, null, LocalKind.AUTO) }
        Files.createSymbolicLink(File(root, "link").toPath(), outside.toPath())
        assertFailsWith<IllegalArgumentException> { add("link") }
        assertFailsWith<IllegalArgumentException> { add("missing") }
        File(root, "a").mkdir()
        add("a")
        assertFailsWith<IllegalArgumentException> { add("a/../a") }
    }

    @Test
    fun `folders to add are found by looking through the roots`() {
        file("Media/Films/Heat (1995).mkv")
        file("Media/.hidden/x.mkv")
        file("Media/anime/x.mkv")
        file("Media/note.txt")
        val top = library.browse(null)
        assertEquals(root.path to null, top.location to top.parent)
        val media = library.browse(top.folders.single().location)
        assertEquals(listOf("anime", "Films"), media.folders.map { it.name })
        assertEquals(root.path, media.parent)
        assertFailsWith<IllegalArgumentException> { library.browse(root.parent) }
        val two = LocalLibrary(db, settings, PlainStorage(listOf(File(root, "Media/Films"), File(root, "Media/anime"), File(root, "gone")))) { LocalLibrary.Address("") }
        assertEquals(null to 2, two.browse(null).run { location to folders.size })
    }

    @Test
    fun `a link back to a folder above is not followed forever`() {
        file("a/Heat (1995).mkv")
        Files.createSymbolicLink(File(root, "a/again").toPath(), root.toPath())
        add(".")
        scan()
        assertEquals(listOf("Heat"), names())
        assertEquals(1, links(details("Heat").movieData!!).links.size)
    }

    @Test
    fun `a longer list comes in pages and search finds it`() = runBlocking {
        repeat(45) { file("Film %02d (2000).mkv".format(it)) }
        val folder = add(".")
        library.saveFolder(folder.id) { it.copy(sort = LocalSort.NAME) }
        library.scanNow()
        val first = catalog.home(LocalProvider.ID, 0, 1, false)
        val second = catalog.home(LocalProvider.ID, 0, 2, false)
        assertEquals(listOf(40 to true, 5 to false), listOf(first, second).map { it.rows.single().items.size to it.hasNext })
        val found = mutableListOf<String>()
        catalog.search("film 1", null, false) { _, items, error -> assertNull(error); found += items!!.map { it.name } }
        assertEquals((10..19).map { "Film $it" }, found)
    }

    @Test
    fun `what was watched of it stays on this server`() {
        file("Heat (1995).mkv")
        add(".")
        scan()
        journal.begin("g", 0)
        val heat = details("Heat")
        store.touchHistory(LocalProvider.ID, heat.url, heat.name, null, heat.type, false)
        store.saveProgress(LocalProvider.ID, heat.url, heat.movieData!!, null, 950.0, 1000.0, true)
        store.setBookmark(LocalProvider.ID, heat.url, heat.name, null, heat.type, false, "Watching")
        assertEquals(0, journal.pending())
        val parts = listOf(WatchPart(db) {}, LibraryPart(db))
        assertTrue(parts.all { it.all().isEmpty() })
        // Taking over what another server has leaves it alone.
        parts.forEach { it.clear(emptyList()) }
        assertEquals(1, store.history().size)
        assertEquals("Watching", details("Heat").bookmarked)
        assertEquals(true, details("Heat").movieProgress?.watched)
    }

    @Test
    fun `no plugin can take its name`() {
        assertEquals(listOf("Local (Repo)", "Dulo"), PluginHost.providerIds(listOf("Local" to "Repo", "Dulo" to "Repo"), setOf(LocalProvider.ID)))
    }
}
