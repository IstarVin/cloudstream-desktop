package desktop

import desktop.config.Settings
import desktop.db.Database
import desktop.local.FrameGrabber
import desktop.local.LocalKind
import desktop.local.LocalLibrary
import desktop.local.PlainStorage
import desktop.local.Thumbnails
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Pictures taken from the videos of the library, for those that TMDB has none for. */
class LocalThumbnailTest {
    private val root = createTempDirectory().toFile().canonicalFile
    private val kept = createTempDirectory().toFile()
    private val db = Database(File(createTempDirectory().toFile(), "test.db"))
    private val asked = mutableListOf<String>()
    private val grabber = FrameGrabber { location, to, _ ->
        asked += File(location).name
        if ("broken" in location) false else true.also { to.writeText("picture of ${File(location).name}") }
    }
    private val library = LocalLibrary(db, Settings(db, Settings.localDefaults), PlainStorage(listOf(root)), thumbnails = Thumbnails(kept, grabber)) {
        LocalLibrary.Address("/api/local/files/$it")
    }

    private var size = 1000
    private fun file(path: String, bytes: Int = ++size) = File(root, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(bytes)) }
    private fun add(kind: LocalKind = LocalKind.OTHER) = library.addFolder(root.path, "Videos", kind).also { scan() }
    private fun scan() = runBlocking { library.scanNow() }
    private fun section() = library.sections().single()
    private fun pictured() = library.titlesIn(section()).single().pictured
    private fun picture() = runBlocking { library.thumbnail(pictured().id) }

    @Test
    fun `a picture is taken once, and again when the video is another one`() {
        val video = file("clip.mp4")
        add()
        val address = library.thumbnailUrl(pictured())
        assertEquals("picture of clip.mp4", picture()?.readText())
        picture()
        assertEquals(listOf("clip.mp4"), asked)

        video.writeBytes(ByteArray(5000))
        scan()
        // Browsers keep pictures for good.
        assertNotEquals(address, library.thumbnailUrl(pictured()))
        assertEquals(emptyList(), kept.list()!!.toList())
        assertNotNull(picture())
        assertEquals(1, kept.list()!!.size)
    }

    @Test
    fun `a video that gives none is not tried again, one whose drive is away is`() {
        val broken = file("broken.mp4")
        add()
        assertNull(picture())
        assertNull(picture())
        assertEquals(listOf("broken.mp4"), asked)
        broken.delete()
        asked.clear()

        val clip = file("clip.mp4")
        scan()
        val id = pictured().id
        val aside = File(root.parentFile, "${root.name}-aside")
        assertTrue(clip.renameTo(aside))
        assertNull(runBlocking { library.thumbnail(id) })
        assertTrue(aside.renameTo(clip))
        assertNotNull(runBlocking { library.thumbnail(id) })
        assertEquals(listOf("clip.mp4"), asked)
    }

    @Test
    fun `pictures of videos that are gone are thrown out, with the last folder too`() {
        file("clip.mp4")
        val folder = add()
        picture()
        library.deleteFolder(folder.id)
        scan()
        assertEquals(emptyList(), kept.list()!!.toList())
    }

    @Test
    fun `other videos start out landscape, and what is set afterwards stays`() {
        file("clip.mp4")
        val folder = add()
        assertTrue(section().wide)
        library.saveFolder(folder.id) { it.copy(wide = false) }
        assertFalse(section().wide)
    }

    @Test
    fun `films and shows start out with posters`() {
        file("A Film (2001).mp4")
        add(LocalKind.AUTO)
        assertFalse(section().wide)
    }

    @Test
    fun `a show is pictured by its first episode, not by a special`() {
        file("Show/Specials/Show S00E01.mkv")
        file("Show/Season 1/Show S01E02.mkv")
        file("Show/Season 1/Show S01E01.mkv")
        add(LocalKind.AUTO)
        assertEquals("Show S01E01.mkv", pictured().name)
    }
}
