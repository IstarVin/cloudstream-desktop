package desktop.device

import android.database.Cursor
import android.database.MatrixCursor
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import desktop.device.download.PickedFolder
import desktop.download.FolderNotReady
import desktop.download.SavedFile
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An app that offers a folder of its own; a document's id is its path in there. */
class TestDocuments : DocumentsProvider() {
    companion object {
        lateinit var root: File
        /** One that keeps real files, against one that can't rename and hands out pipes. */
        @Volatile var plain = true
        @Volatile var away = false
    }

    private val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_FLAGS, Document.COLUMN_LAST_MODIFIED)

    private fun at(id: String): File = File(root, id.removePrefix("/")).also { if (away || !it.exists()) throw FileNotFoundException(id) }
    private fun id(file: File) = "/" + file.relativeTo(root).path

    private fun MatrixCursor.add(file: File) = addRow(columns.map { c ->
        when (c) {
            Document.COLUMN_DOCUMENT_ID -> id(file)
            Document.COLUMN_DISPLAY_NAME -> file.name
            Document.COLUMN_MIME_TYPE -> if (file.isDirectory) Document.MIME_TYPE_DIR else "video/mp4"
            Document.COLUMN_SIZE -> file.length()
            Document.COLUMN_LAST_MODIFIED -> file.lastModified()
            else -> if (plain) Document.FLAG_SUPPORTS_RENAME else 0
        }
    }.let { all -> columnNames.map { all[columns.indexOf(it)] } })

    override fun onCreate() = true
    override fun queryRoots(projection: Array<out String>?): Cursor = MatrixCursor(emptyArray())
    override fun isChildDocument(parentDocumentId: String, documentId: String) = true
    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor = MatrixCursor(projection ?: columns).apply { add(at(documentId)) }
    override fun queryChildDocuments(parentDocumentId: String, projection: Array<out String>?, sortOrder: String?): Cursor =
        MatrixCursor(projection ?: columns).apply { at(parentDocumentId).listFiles()!!.forEach { add(it) } }

    override fun createDocument(parentDocumentId: String, mimeType: String, displayName: String): String {
        val file = File(at(parentDocumentId), displayName)
        check(if (mimeType == Document.MIME_TYPE_DIR) file.mkdir() else file.createNewFile()) { "There already" }
        return id(file)
    }

    override fun renameDocument(documentId: String, displayName: String): String = File(at(documentId).parentFile, displayName).let { check(at(documentId).renameTo(it)); id(it) }
    override fun deleteDocument(documentId: String) { at(documentId).deleteRecursively() }

    override fun openDocument(documentId: String, mode: String, signal: CancellationSignal?): ParcelFileDescriptor {
        val file = at(documentId)
        if (plain || mode != "r") return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode))
        val (read, write) = ParcelFileDescriptor.createPipe()
        thread { ParcelFileDescriptor.AutoCloseOutputStream(write).use { out -> try { file.inputStream().use { it.copyTo(out) } } catch (_: IOException) { /* No longer read. */ } } }
        return read
    }
}

@RunWith(AndroidJUnit4::class)
class PickedFolderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val own = File(context.cacheDir, "picked/own")
    private val theirs = File(context.cacheDir, "picked/theirs")
    private var setting = DocumentsContract.buildTreeDocumentUri("desktop.device.test.documents", "/").toString()
    private val folder = PickedFolder(context) { setting }
    private val bytes = Random(1).nextBytes(3_000_000)
    private val video by lazy { File(own, "Season 1 Episode 2 - A & B #1.mp4").apply { writeBytes(bytes) } }
    private val subtitle by lazy { File(own, "${video.nameWithoutExtension}.English.srt").apply { writeText("hello") } }

    @Before
    fun clean() {
        File(context.cacheDir, "picked").deleteRecursively()
        own.mkdirs()
        theirs.mkdirs()
        TestDocuments.root = theirs
        TestDocuments.plain = true
        TestDocuments.away = false
    }

    private fun copy(name: String = video.nameWithoutExtension, going: () -> Boolean = { true }) = folder.copy(7, video, listOf(subtitle), "TVSeries/Show", { name }, going)
    private fun there() = theirs.walk().filter { it.isFile }.map { it.relativeTo(theirs).path }.sorted().toList()
    private fun SavedFile.bytes(from: Long = 0) = read(from).use { it.readBytes() }

    private fun movesAndIsReadBack() {
        val at = copy()
        assertTrue(folder.owns(at))
        assertEquals(video.name, folder.nameOf(at))
        assertEquals(listOf("TVSeries/Show/${subtitle.name}", "TVSeries/Show/${video.name}"), there())
        val found = assertNotNull(folder.find(at))
        assertEquals(bytes.size.toLong(), found.length)
        assertContentEquals(bytes, found.bytes())
        assertContentEquals(bytes.copyOfRange(2_500_000, bytes.size), found.bytes(2_500_000))
        assertEquals("English" to "hello", folder.subtitles(at).single().let { it.first to String(it.second.bytes()) })
        // Another folder picked since, or none, changes nothing for it.
        setting = ""
        assertFalse(folder.chosen)
        assertNotNull(folder.find(at))
        folder.delete(at, andFolder = true)
        assertNull(folder.find(at))
        assertEquals(listOf("TVSeries"), theirs.walk().drop(1).map { it.name }.toList())
    }

    @Test fun aVideoIsCopiedFoundReadAndDeleted() = movesAndIsReadBack()

    @Test
    fun soItIsWhereNothingCanBeRenamedAndFilesArePipes() {
        TestDocuments.plain = false
        movesAndIsReadBack()
    }

    @Test
    fun aCopyThatIsStoppedLeavesNothingAndOneThatWasKilledIsReplaced() {
        assertFailsWith<IOException> { copy(going = { false }) }
        assertEquals(emptyList(), there())
        File(theirs, "tvseries").let { File(theirs, "TVSeries").renameTo(it) }
        File(theirs, "tvseries/Show/.cs-7.part").writeText("half")
        File(theirs, "tvseries/Show/notes.txt").writeText("mine")
        // The folder is found whatever its case.
        val at = copy()
        assertEquals(3, there().size)
        folder.delete(at, andFolder = true)
        assertEquals(listOf("tvseries/Show/notes.txt"), there())
    }

    @Test
    fun aFolderThatIsAwayIsNotTheFilesFault() {
        val at = copy()
        assertEquals(theirs.name, PickedFolder.name(context, setting))
        TestDocuments.away = true
        assertNull(folder.find(at))
        assertEquals(emptyList(), folder.subtitles(at))
        assertFailsWith<FolderNotReady> { copy() }
        folder.delete(at, andFolder = true)
        assertNull(PickedFolder.name(context, setting))
        assertFailsWith<FolderNotReady> { PickedFolder(context) { "content://nobody.is.here/tree/x" }.copy(1, video, emptyList(), "Movies", { "x" }, { true }) }
        TestDocuments.away = false
        assertNotNull(folder.find(at))
    }
}
