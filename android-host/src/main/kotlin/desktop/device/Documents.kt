package desktop.device

import android.content.ContentResolver
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import desktop.download.SavedFile
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/** The files that other apps, among them Android's own for the shared storage, offer as documents. Whatever goes wrong there is an [IOException] here. */
internal class Documents(private val files: ContentResolver) {
    /** [modified] is in milliseconds, 0 when the folder doesn't say. */
    class Entry(val id: String, val name: String, val isFolder: Boolean, val size: Long, val modified: Long)

    /** What is in the folder with the document [folder] of [tree]. */
    fun children(tree: Uri, folder: String): List<Entry> = entries(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder))

    fun entries(of: Uri): List<Entry> = asking {
        files.query(of, COLUMNS, null, null, null)?.use { c ->
            List(c.count) {
                c.moveToPosition(it)
                Entry(c.getString(0), c.getString(1).orEmpty(), c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3), if (c.isNull(4)) 0 else c.getLong(4))
            }
        }
    } ?: throw IOException("Nothing answers at $of")

    fun open(document: Uri, mode: String): ParcelFileDescriptor =
        asking { files.openFileDescriptor(document, mode) } ?: throw IOException("$document can't be opened")

    fun file(document: Uri, called: String, size: Long) = object : SavedFile {
        override val name = called
        override val length = size
        override fun read(from: Long): InputStream = ParcelFileDescriptor.AutoCloseInputStream(open(document, "r")).also { it.goTo(from) }
    }

    private fun FileInputStream.goTo(position: Long) {
        if (position == 0L) return
        try {
            try {
                channel.position(position)
            } catch (_: IOException) {
                // Not a file but a pipe, from an app that makes it up as it goes.
                var left = position
                while (left > 0) left -= skip(left).also { if (it <= 0) throw IOException("It ends before $position") }
            }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    companion object {
        private val COLUMNS = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)

        /** Whoever keeps the folder is another app: whatever goes wrong there arrives here as some RuntimeException. */
        inline fun <T> asking(block: () -> T): T = try {
            block()
        } catch (e: RuntimeException) {
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }
    }
}
