package desktop.device.local

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import desktop.device.Documents
import desktop.device.Documents.Companion.asking
import desktop.download.SavedFile
import desktop.local.LocalStorage
import java.io.IOException

/**
 * Folders picked for the library in Android's own picker: in the shared storage, on a card or a USB drive, or anything else that an
 * app offers there. That picker is also the only way to one, so there is nothing to look through here.
 *
 * A location is the address of a document together with its tree's, which is what the app was given leave to read.
 */
class PickedFolders(context: Context) : LocalStorage {
    private val resolver = context.contentResolver
    private val documents = Documents(resolver)

    private fun entry(location: String): Documents.Entry? = documents.entries(Uri.parse(location)).singleOrNull()

    /** [location] is the address of the tree, as the picker gives it. */
    override fun check(location: String): String {
        val tree = Uri.parse(location)
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree)) { "Pick the folder in the app" }
        val folder = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)).toString()
        val there = try { entry(folder) } catch (e: IOException) { throw IllegalArgumentException("The app can't read that folder", e) }
        require(there?.isFolder == true) { "The app can't read that folder" }
        return folder
    }

    /** Gives the leave to read it back. With leave to write it is the folder for downloads too, which still needs it. */
    override fun release(location: String) {
        val folder = Uri.parse(location)
        val tree = DocumentsContract.buildTreeDocumentUri(folder.authority, DocumentsContract.getTreeDocumentId(folder))
        val leave = resolver.persistedUriPermissions.firstOrNull { it.uri == tree } ?: return
        if (!leave.isWritePermission) resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    override fun name(location: String): String = entry(location)?.name?.ifEmpty { null } ?: "Folder"

    override fun where(location: String): String {
        val document = Uri.parse(location)
        // Only of Android's own it is known that the id is the path.
        if (document.authority != SHARED_STORAGE) return ""
        val (volume, path) = DocumentsContract.getDocumentId(document).split(':', limit = 2).takeIf { it.size == 2 } ?: return ""
        return listOf(if (volume == "primary") "" else volume, path).filter { it.isNotEmpty() }.joinToString("/")
    }

    override fun children(location: String): List<LocalStorage.Item> {
        val folder = Uri.parse(location)
        return documents.children(folder, asking { DocumentsContract.getDocumentId(folder) }).map {
            LocalStorage.Item(it.name, DocumentsContract.buildDocumentUriUsingTree(folder, it.id).toString(), it.isFolder, it.size, it.modified)
        }
    }

    /** Without the tree: a folder can be picked by itself and be inside another one that was. */
    override fun identity(location: String): String = Uri.parse(location).let { "${it.authority}/${DocumentsContract.getDocumentId(it)}" }

    override fun file(location: String): SavedFile? = try {
        entry(location)?.takeIf { !it.isFolder }?.let { documents.file(Uri.parse(location), it.name, it.size) }
    } catch (_: IOException) {
        null
    }

    private companion object {
        const val SHARED_STORAGE = "com.android.externalstorage.documents"
    }
}
