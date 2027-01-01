package com.istarvin.cloudstream.data

import android.content.Context
import android.util.Log
import desktop.api.PluginSettingsDto
import desktop.device.OnDeviceServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import java.io.IOException
import java.io.InterruptedIOException

/** The server in the app didn't start or answer. There is no address or network to check, unlike with a desktop. */
class ThisDeviceException(message: String, cause: Throwable? = null) : IOException(message, cause)

/** Where the server in the app is right now; both change every time it starts. */
class DeviceAddress(val url: String, val token: String)

/**
 * The server in the app, which plays the part of a desktop while there is none. To the rest of the app it has the address
 * [ServerConfig.THIS_DEVICE], which never changes, so what is kept per server stays with it. It runs while it's in use.
 */
class ThisDevice(private val context: Context, private val scope: CoroutineScope) {
    private val _used = MutableStateFlow(false)
    /** Whether the app uses this server. */
    val used: StateFlow<Boolean> = _used
    private val inUse get() = _used.value
    private var stopping: Job? = null

    /** The app now uses this server, or has left it. Starting takes a moment, and requests made meanwhile wait for it. */
    fun use(on: Boolean) {
        stopping?.cancel()
        _used.value = on
        if (on) scope.launch {
            try {
                OnDeviceServer.start(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // The first request tries again and says what's wrong.
                Log.w("ThisDevice", "The server didn't start", e)
            }
        } else stopping = scope.launch {
            // A player that just closed still has its position to save.
            delay(LINGER_MS)
            OnDeviceServer.stop()
        }
    }

    /** Runs this server for the downloads left in its queue, and no longer than they take unless the app uses it. Does [first] to the queue before. */
    fun finishDownloads(first: suspend () -> Unit = {}): Job =
        scope.launch {
            try {
                OnDeviceServer.start(context)
                first()
                if (!inUse) OnDeviceServer.stop()
                // The app turned to it just then.
                if (inUse) OnDeviceServer.start(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ThisDevice", "The server didn't start for its downloads", e)
            }
        }

    /** Puts the plugins' preference [files] in place of the ones here. */
    suspend fun replacePluginSettings(files: PluginSettingsDto) {
        // Not after the app has left this server: that would start it again, for nobody.
        withContext(Dispatchers.IO) { address() }
        OnDeviceServer.replacePrefs(context, files)
    }

    /** Waits until the server is up. Not for the main thread. */
    fun address(): DeviceAddress {
        val at = OnDeviceServer.address ?: try {
            if (!inUse) throw ThisDeviceException("The app no longer runs on this device's own server.")
            runBlocking { OnDeviceServer.start(context) }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw ThisDeviceException("Couldn't start on this device: ${e.message ?: e.javaClass.simpleName}", e)
        }
        return DeviceAddress(at.url, at.token)
    }

    private companion object {
        const val LINGER_MS = 20_000L
    }
}

/**
 * Sends what is meant for [ServerConfig.THIS_DEVICE] to where that server is now, with its token. The answer keeps the address that
 * was asked for: a player resolves a playlist's links against it.
 */
internal fun toThisDevice(address: () -> DeviceAddress) = Interceptor { chain ->
    val request = chain.request()
    if (request.url.host != THIS_DEVICE_HOST) return@Interceptor chain.proceed(request)
    val at = address()
    val base = at.url.toHttpUrl()
    val url = request.url.newBuilder().scheme(base.scheme).host(base.host).port(base.port).build()
    val answer = try {
        chain.proceed(request.newBuilder().url(url).header("Authorization", "Bearer ${at.token}").build())
    } catch (e: InterruptedIOException) {
        throw e
    } catch (e: IOException) {
        if (chain.call().isCanceled()) throw e
        throw ThisDeviceException("The app's own server stopped answering. Try again, or close the app and open it again.", e)
    }
    answer.newBuilder().request(request).build()
}

internal val THIS_DEVICE_HOST = ServerConfig.THIS_DEVICE.toHttpUrl().host
