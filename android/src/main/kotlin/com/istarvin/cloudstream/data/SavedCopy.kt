package com.istarvin.cloudstream.data

import android.content.ContentValues
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.istarvin.cloudstream.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream

/** Puts what is at [url] on the server in use into the public Downloads folder as [name], where it stays when the app goes. */
suspend fun saveToDownloads(app: App, url: String, name: String) = runInterruptible(Dispatchers.IO) {
    app.api.http.newCall(Request.Builder().url(url).build()).execute().use { answer ->
        if (!answer.isSuccessful) throw IOException("The file can't be read (${answer.code})")
        val type = answer.body.contentType()?.toString() ?: "application/octet-stream"
        answer.body.byteStream().use { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) toMediaStore(app, it, name, type) else toFolder(app, it, name, type) }
    }
}

@androidx.annotation.RequiresApi(Build.VERSION_CODES.Q)
private fun toMediaStore(app: App, from: InputStream, name: String, type: String) {
    val store = app.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, type)
        // Nobody else sees it until it's whole.
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val entry = store.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Android didn't make the file")
    try {
        (store.openOutputStream(entry) ?: throw IOException("Android didn't open the file")).use { from.copyTo(it, COPY_BUFFER) }
        store.update(entry, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Throwable) {
        store.delete(entry, null, null)
        throw e
    }
}

/** Android 9 and older, with the permission to write there. */
private fun toFolder(app: App, from: InputStream, name: String, type: String) {
    @Suppress("DEPRECATION") val folder = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
    val file = generateSequence(1) { it + 1 }.map { n -> File(folder, if (n == 1) name else "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}") }.first { it.createNewFile() }
    try {
        file.outputStream().use { from.copyTo(it, COPY_BUFFER) }
    } catch (e: Throwable) {
        file.delete()
        throw e
    }
    MediaScannerConnection.scanFile(app, arrayOf(file.path), arrayOf(type), null)
}

private const val COPY_BUFFER = 1 shl 18
