package com.istarvin.cloudstream.update

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Build
import com.istarvin.cloudstream.data.Prefs
import com.istarvin.cloudstream.data.json
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Response
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.coroutines.coroutineContext

internal sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data object Current : UpdateState
    data class Available(val release: AndroidRelease) : UpdateState
    data class Downloading(val release: AndroidRelease, val received: Long, val total: Long) : UpdateState
    data class Ready(val release: AndroidRelease, val file: File) : UpdateState
    data class Failed(val message: String, val release: AndroidRelease? = null) : UpdateState
}

/** The assets folder that the build copies `release-notes/android-v*.md` into. */
private const val NOTES = "release-notes"

/** Application-owned: checks/downloads survive navigation and Activity recreation. No paired-server credentials. */
internal class AppUpdater(private val context: Context, private val prefs: Prefs, private val scope: CoroutineScope) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.MINUTES).build()
    private val mutableState = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state = mutableState.asStateFlow()
    private val mutablePrompting = MutableStateFlow(false)
    /** Whether to ask about the version that is available or ready. Kept here, so an answer outlives the Activity that asked. */
    val prompting = mutablePrompting.asStateFlow()
    fun showPrompt() { mutablePrompting.value = true }
    fun dismissPrompt() { mutablePrompting.value = false }
    private var job: Job? = null
    /** The check that is running was started by the app, so nobody waits to hear that it failed. */
    private var quiet = false
    @Suppress("DEPRECATION")
    private val installed = context.packageManager.getPackageInfo(context.packageName, 0)
    val installedVersion: String = installed.versionName.orEmpty()
    private val directory = File(context.filesDir, "updates")
    private val mutableNewer = MutableStateFlow<List<ReleaseNotes>>(emptyList())
    /** What the versions after the installed one changed, as of the last check. Newest first. */
    val newer = mutableNewer.asStateFlow()
    /** Every version's notes, newest first. The app carries those up to its own version, so they show offline too. */
    val notes = combine(flow { emit(bundledNotes()) }.flowOn(Dispatchers.IO), newer, ::changelog)
        .stateIn(scope, SharingStarted.Lazily, emptyList())

    private fun bundledNotes(): List<ReleaseNotes> = context.assets.list(NOTES).orEmpty().map { name ->
        ReleaseNotes(name.removePrefix("android-v").removeSuffix(".md"), context.assets.open("$NOTES/$name").bufferedReader().use { it.readText() })
    }

    fun check() {
        // Someone waits for the answer now, even when the app's own check is already on its way.
        quiet = false
        startCheck()
    }

    /** The app's own check when it comes on screen, at most once a day. Without an answer it tries again the next time. */
    fun checkDaily() {
        // A debug build is an app of its own, which no release can update.
        if (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) return
        scope.launch {
            if (!updateCheckDue(prefs.updatesCheckedAt(), System.currentTimeMillis())) return@launch
            // Checking again would forget a download that only has to be installed.
            if (job?.isActive == true || state.value is UpdateState.Ready) return@launch
            quiet = true
            startCheck()
        }
    }

    private fun startCheck() {
        if (job?.isActive == true) return
        val before = state.value
        mutableState.value = UpdateState.Checking
        job = scope.launch {
            try {
                val releases = withContext(Dispatchers.IO) {
                    val releases = mutableListOf<AndroidRelease>()
                    var page = 1
                    do {
                        val batch = json.decodeFromString<List<AndroidRelease>>(readText(
                            "https://api.github.com/repos/IstarVin/cloudstream-desktop/releases?per_page=100&page=$page",
                        ))
                        releases += batch
                        page++
                        if (batch.size < 100) break
                        check(page <= 20) { "Too many releases to check. Try again later." }
                    } while (true)
                    releases
                }
                val latest = newestAndroidRelease(releases)
                check(latest != null) { "No stable Android release is published yet. Please try again later." }
                check(versionParts(installedVersion) != null) { "This build has an unsupported version: $installedVersion." }
                prefs.setUpdatesCheckedAt(System.currentTimeMillis())
                mutableNewer.value = notesSince(installedVersion, releases)
                val available = compareVersions(latest.version, installedVersion) > 0
                mutablePrompting.value = available
                mutableState.value = if (available) UpdateState.Available(latest) else UpdateState.Current
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                mutableState.value = if (quiet) before else UpdateState.Failed(e.message ?: "Couldn't check for updates. Try again.")
            }
        }
    }

    fun download(release: AndroidRelease) {
        if (job?.isActive == true) return
        dismissPrompt()
        mutableState.value = UpdateState.Downloading(release, 0, release.apk()?.size ?: 0)
        job = scope.launch {
            try {
                val file = withContext(Dispatchers.IO) { downloadApk(release) }
                showPrompt()
                mutableState.value = UpdateState.Ready(release, file)
            } catch (e: CancellationException) {
                mutableState.value = UpdateState.Available(release)
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                mutableState.value = UpdateState.Failed(e.message ?: "Download failed. Try again.", release)
            }
        }
    }

    fun cancelDownload() { if (mutableState.value is UpdateState.Downloading) job?.cancel() }

    private suspend fun readText(url: String): String = withContext(Dispatchers.IO) {
        coroutineContext.ensureActive()
        withResponse(Request.Builder().url(url)
            .header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .header("User-Agent", "Cloudstream-Android/$installedVersion").build()) { response ->
            if (response.code == 403 || response.code == 429) throw IOException("GitHub's request limit was reached. Try again later.")
            if (!response.isSuccessful) throw IOException("Couldn't check releases (HTTP ${response.code}). Try again.")
            response.body.string()
        }
    }

    private suspend fun downloadApk(release: AndroidRelease): File {
        val asset = requireNotNull(release.apk()) { "This release has no Android APK." }
        require(asset.url == "https://github.com/IstarVin/cloudstream-desktop/releases/download/${release.tag}/${asset.name}") {
            "The release has an unexpected download address."
        }
        val expected = asset.digest?.removePrefix("sha256:")
        require(asset.digest?.startsWith("sha256:") == true && expected != null && Regex("[a-fA-F0-9]{64}").matches(expected)) {
            "This release has no SHA-256 checksum. Please try again after the release is republished."
        }
        check(directory.isDirectory || directory.mkdirs()) { "Couldn't create the update download folder." }
        directory.listFiles()?.forEach { it.delete() }
        val partial = File(directory, "update.apk.part")
        val target = File(directory, "update.apk")
        try {
            withResponse(Request.Builder().url(asset.url).build()) { response ->
                if (!response.isSuccessful) throw IOException("Download failed (HTTP ${response.code}). Try again.")
                response.body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        copyVerifiedApk(input, output, asset.size, expected) { received ->
                            mutableState.value = UpdateState.Downloading(release, received, asset.size)
                        }
                    }
                }
            }
            @Suppress("DEPRECATION")
            val archive = context.packageManager.getPackageArchiveInfo(partial.absolutePath, 0)
            check(archive != null && archive.packageName == context.packageName &&
                archive.versionName == release.version && versionCode(archive) > versionCode(installed)) {
                "This APK isn't a newer compatible Cloudstream build."
            }
            check(partial.renameTo(target)) { "Couldn't save the update. Please try again." }
            return target
        } finally {
            partial.delete()
        }
    }

    // Cancel the socket immediately, including when execute()/read() is blocked on a slow host.
    private suspend fun <T> withResponse(request: Request, block: suspend (Response) -> T): T = coroutineScope {
        val call = client.newCall(request)
        val cancellation = launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { call.cancel() }
        }
        try {
            call.execute().use { block(it) }
        } finally {
            cancellation.cancel()
        }
    }

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}
