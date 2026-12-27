package desktop.device.download

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import desktop.download.DownloadNames
import desktop.download.FinishedFolder
import desktop.download.FolderNotReady
import desktop.download.SavedFile
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream

/**
 * The folder picked for downloads in Android's own picker: in the shared storage, on a card or a USB drive, or anything else that an
 * app offers there. [setting] is its tree address, empty for none.
 *
 * A location is the address of the file's document, which carries the permission of its tree and so outlives a change of the setting.
 * After the `#` come the document its folder is and the file's name, neither of which every app can tell from the document.
 */
class PickedFolder(context: Context, private val setting: () -> String) : FinishedFolder {
    private val files = context.contentResolver

    private class Entry(val id: String, val name: String, val isFolder: Boolean, val size: Long)

    override val chosen: Boolean get() = setting().isNotEmpty()

    override fun owns(location: String) = location.startsWith("content://")

    private fun location(document: Uri, folder: String, name: String) = "$document#${Uri.encode(folder)}&${Uri.encode(name)}"
    private fun document(location: String): Uri = Uri.parse(location.substringBefore('#'))
    private fun folderOf(location: String): String = Uri.decode(location.substringAfter('#').substringBefore('&'))
    override fun nameOf(location: String): String = Uri.decode(location.substringAfter('#').substringAfter('&'))

    override fun find(location: String): SavedFile? {
        val document = document(location)
        return try {
            entries(document).singleOrNull()?.takeIf { !it.isFolder }?.let { file(document, nameOf(location), it.size) }
        } catch (_: IOException) {
            null
        }
    }

    override fun subtitles(location: String): List<Pair<String, SavedFile>> = try {
        beside(location).map { (label, it) -> label to file(DocumentsContract.buildDocumentUriUsingTree(document(location), it.id), it.name, it.size) }
    } catch (_: IOException) {
        emptyList()
    }

    private fun beside(location: String): List<Pair<String, Entry>> {
        val base = nameOf(location).substringBeforeLast('.')
        return children(document(location), folderOf(location)).filter { !it.isFolder }
            .mapNotNull { e -> DownloadNames.subtitleLabel(e.name, base)?.let { it to e } }.sortedBy { it.second.name }
    }

    override fun copy(id: Long, video: File, subtitles: List<File>, folder: String, base: (names: List<String>) -> String, going: () -> Boolean): String {
        val tree = Uri.parse(setting())
        val (dir, there) = try {
            var at = asking { DocumentsContract.getTreeDocumentId(tree) }
            for (part in folder.split('/')) {
                at = children(tree, at).firstOrNull { it.isFolder && it.name.equals(part, ignoreCase = true) }?.id
                    ?: DocumentsContract.getDocumentId(create(tree, at, Document.MIME_TYPE_DIR, part))
            }
            at to children(tree, at)
        } catch (e: IOException) {
            throw FolderNotReady("The folder can't be used now", e)
        }
        val partName = ".cs-$id.part"
        there.filter { it.name == partName }.forEach { delete(DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) }
        val name = base(there.map { it.name })
        val made = mutableListOf<Uri>()
        try {
            // Not under its own name until it's whole, where the folder can rename.
            val part = create(tree, dir, UNKNOWN, partName).also(made::add)
            val renames = asking { files.query(part, arrayOf(Document.COLUMN_FLAGS), null, null, null) }
                ?.use { it.moveToFirst() && it.getInt(0) and Document.FLAG_SUPPORTS_RENAME != 0 } == true
            val target = if (renames) part else {
                delete(part)
                made -= part
                create(tree, dir, UNKNOWN, "$name.${video.extension}").also(made::add)
            }
            write(video, target, going)
            for (subtitle in subtitles) {
                val called = name + subtitle.name.removePrefix(video.nameWithoutExtension)
                // There already from an earlier process that ended at the wrong moment, or someone's own.
                if (there.any { it.name.equals(called, ignoreCase = true) }) continue
                write(subtitle, create(tree, dir, UNKNOWN, called).also(made::add), going)
            }
            val whole = if (!renames) target else asking { DocumentsContract.renameDocument(files, target, "$name.${video.extension}") }
                ?.also { made -= target; made += it } ?: throw IOException("It can't be renamed")
            // The folder has the last word on the name.
            return location(whole, dir, entries(whole).singleOrNull()?.name ?: "$name.${video.extension}")
        } catch (e: Throwable) {
            made.forEach(::delete)
            throw e
        }
    }

    private fun write(from: File, to: Uri, going: () -> Boolean) {
        open(to, "w").use { out ->
            // Asked of the file, since an app may not ask how much room a folder has.
            val room = try { Os.fstatvfs(out.fileDescriptor).let { it.f_bavail * it.f_frsize } } catch (_: ErrnoException) { 0 }
            if (room in 1 until from.length() + SPARE) throw FolderNotReady("Not enough space in the folder")
            var copied = 0L
            from.inputStream().use { input ->
                val stream = ParcelFileDescriptor.AutoCloseOutputStream(out.dup())
                stream.use {
                    val buffer = ByteArray(1 shl 20)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (!going()) throw IOException("It's no longer wanted")
                        it.write(buffer, 0, n)
                        copied += n
                    }
                }
            }
            if (copied != from.length()) throw IOException("Only $copied of ${from.length()} bytes were copied")
            // The original is deleted next, so this has to be on the disk and not just on its way.
            try { Os.fsync(out.fileDescriptor) } catch (e: ErrnoException) { if (e.errno != OsConstants.EINVAL) throw IOException("The disk didn't take it", e) }
        }
        val size = entries(to).singleOrNull()?.size ?: 0
        if (size > 0 && size != from.length()) throw IOException("The copy has $size of ${from.length()} bytes")
    }

    override fun delete(location: String, andFolder: Boolean) {
        val document = document(location)
        val folder = folderOf(location)
        val subtitles = try { beside(location) } catch (_: IOException) { emptyList() }
        delete(document)
        subtitles.forEach { (_, it) -> delete(DocumentsContract.buildDocumentUriUsingTree(document, it.id)) }
        // Deleting a folder takes all that is in it along, so only one that was seen to be empty.
        if (andFolder && try { children(document, folder).isEmpty() } catch (_: IOException) { false }) delete(DocumentsContract.buildDocumentUriUsingTree(document, folder))
    }

    private fun delete(document: Uri) {
        try { asking { DocumentsContract.deleteDocument(files, document) } } catch (_: IOException) { /* Gone already, or away. */ }
    }

    private fun create(tree: Uri, folder: String, type: String, name: String): Uri =
        asking { DocumentsContract.createDocument(files, DocumentsContract.buildDocumentUriUsingTree(tree, folder), type, name) } ?: throw IOException("$name can't be made")

    private fun children(tree: Uri, folder: String) = entries(DocumentsContract.buildChildDocumentsUriUsingTree(tree, folder))

    private fun entries(of: Uri): List<Entry> = asking {
        files.query(of, arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE), null, null, null)?.use { c ->
            List(c.count) { c.moveToPosition(it); Entry(c.getString(0), c.getString(1).orEmpty(), c.getString(2) == Document.MIME_TYPE_DIR, if (c.isNull(3)) 0 else c.getLong(3)) }
        }
    } ?: throw IOException("Nothing answers at $of")

    private fun open(document: Uri, mode: String): ParcelFileDescriptor =
        asking { files.openFileDescriptor(document, mode) } ?: throw IOException("$document can't be opened")

    private fun file(document: Uri, called: String, size: Long) = object : SavedFile {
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
        /** So that no folder puts an extension of its own behind the name. */
        private const val UNKNOWN = "application/octet-stream"
        private const val SPARE = 20L shl 20

        /** Whoever keeps the folder is another app: whatever goes wrong there arrives here as some RuntimeException. */
        private inline fun <T> asking(block: () -> T): T = try {
            block()
        } catch (e: RuntimeException) {
            throw IOException(e.message ?: e.javaClass.simpleName, e)
        }

        /** What the folder picked as [tree] is called, null when it isn't there now or the app may no longer use it. */
        fun name(context: Context, tree: String): String? = try {
            val uri = Uri.parse(tree)
            val root = DocumentsContract.buildDocumentUriUsingTree(uri, DocumentsContract.getTreeDocumentId(uri))
            context.contentResolver.query(root, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        } catch (_: RuntimeException) {
            null
        }
    }
}
