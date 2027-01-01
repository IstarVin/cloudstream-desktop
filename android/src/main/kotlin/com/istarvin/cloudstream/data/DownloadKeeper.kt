package com.istarvin.cloudstream.data

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import com.istarvin.cloudstream.app
import desktop.device.DownloadWork
import desktop.device.OnDeviceServer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout

private const val TAG = "DownloadKeeper"
private const val WORK_ID = 41
/** How long the server may take to start in a process the system made for the downloads. */
private const val START_MS = 60_000L
/** How long downloads must only wait before the job for them ends: a try that is over may be followed by another right away. */
private const val REST_MS = 10_000L
/** When the system starts a job again that ended like this, doubled each time: about when the queue's own next try is due. */
private const val AGAIN_MS = 60_000L
/** For how long after a tap on a notification the system lets the app start work as if it were on screen: "a few seconds". */
private const val TAP_MS = 5_000L

/**
 * Keeps the process alive while the app's own server downloads, whichever server the app shows: a data transfer job from Android 14
 * on, a foreground service before. The system lets either start only while the app is on screen, so that is when it is asked for.
 *
 * Downloads that a process before this one left, with the app on a desktop server, are the only reason to start this one: it loads
 * all plugins, so it is started when there is the network they need, and not at each start of the app.
 */
class DownloadKeeper(private val context: Context, private val scope: CoroutineScope, private val thisDevice: ThisDevice) {
    private val saved = context.getSharedPreferences("download-keeper", Context.MODE_PRIVATE)
    private var work: DownloadWork? = null
    private var visible = false
    /** There are downloads from before, and the server hasn't been started to go on with them. */
    private var left = false
    /** What the job was last asked for with. */
    private var askedWifiOnly: Boolean? = null
    /** The job runs, or is about to. Otherwise the system has it, for when there is the right network or it is time for another try. */
    private var going = false
    /** When a button of a notification last asked for downloads to go on. */
    private var tappedAt: Long? = null
    /** What such a button asked for is being done. */
    private var asked: Job? = null
    /** Swiped away: what downloads now doesn't bring it back. */
    var dismissed = false
    private val notices = DownloadNotices(context)

    /** [inUse] says whether the app runs on its own server, which then starts anyway. */
    fun start(inUse: Boolean) {
        // The process ended with downloads on their way, and the app shows a desktop: without this they would wait until it's back here.
        left = !inUse && saved.getBoolean(UNFINISHED, false)
        scope.launch {
            OnDeviceServer.downloading.collect { now ->
                val before = work
                work = now
                left = false
                if (now == null) dismissed = false
                if (saved.getBoolean(UNFINISHED, false) != (now != null)) saved.edit().putBoolean(UNFINISHED, now != null).apply()
                if (now == null) return@collect
                if (saved.getBoolean(WIFI_ONLY, true) != now.wifiOnly) saved.edit().putBoolean(WIFI_ONLY, now.wifiOnly).apply()
                // The queue may try again before the system starts the job for it. (The service never left.)
                val ahead = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && !going && before?.running == 0 && now.running > 0
                if (before == null || before.wifiOnly != now.wifiOnly || ahead) check()
            }
        }
        scope.launch { OnDeviceServer.downloadRest.collectLatest { notices.show(it, canWatch = context.app.api.onDevice) } }
        scope.launch { thisDevice.used.drop(1).collect { if (!it) notices.withoutWatch() } }
    }

    /** "Pause" on the notification. */
    fun pause(): Job = scope.launch { change { OnDeviceServer.pauseDownloads() } }

    /** "Resume" on a notification, which may be from a process before this one. */
    fun resume(ids: List<Long>): Job {
        notices.clearPaused()
        dismissed = false
        // Asked for now, because in a moment the system no longer allows it; the job then waits for the server.
        tappedAt = SystemClock.elapsedRealtime()
        left = true
        val asking = thisDevice.finishDownloads { OnDeviceServer.resumeDownloads(ids) }
        asked = asking
        check()
        scope.launch { asking.join(); if (work == null) left = false }
        return asking
    }

    /** "Cancel" on a notification. */
    fun cancel(ids: List<Long>): Job {
        notices.clearPaused()
        return if (OnDeviceServer.hasQueue) scope.launch { change { OnDeviceServer.cancelDownloads(ids) } }
        else thisDevice.finishDownloads { OnDeviceServer.cancelDownloads(ids) }
    }

    /** Does [what] to the queue. Its database can't be written on a full disk, which is no reason to end the app. */
    private suspend fun change(what: suspend () -> Unit) {
        try {
            what()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't change the downloads", e)
        }
    }

    /** The notification for [work], with its picture if that has been loaded. */
    fun notification(work: DownloadWork?, waitingFor: String? = null) = notices.progress(work, waitingFor)

    /** Starts the server for what is [left], unless it has been started. With [wait], once there is the network the downloads need. */
    suspend fun goOn(wait: Boolean) {
        asked?.join()
        if (wait && !OnDeviceServer.hasQueue) {
            // Or the app has turned to this server meanwhile.
            merge(OnDeviceServer.networkFits(context, saved.getBoolean(WIFI_ONLY, true)).filter { it }, OnDeviceServer.downloading).first()
        }
        if (!OnDeviceServer.hasQueue) thisDevice.finishDownloads()
    }

    /** The network [goOn] may be waiting for, null when the server has been started. */
    fun waitsFor(): String? = if (OnDeviceServer.hasQueue || asked?.isActive == true) null else if (saved.getBoolean(WIFI_ONLY, true)) "Waiting for Wi-Fi" else "Waiting for a network"

    /** A screen of the app shows, or none does any more. */
    fun setVisible(on: Boolean) {
        visible = on
        check()
    }

    /** The job has been started, or the system has it [again] for later. */
    fun job(again: Boolean) {
        going = !again
    }

    /** The job or service ended. More may have been queued just before. */
    fun ended() {
        going = false
        scope.launch {
            delay(1000)
            // Not for what is left: a server that didn't start isn't tried again until the app is opened the next time.
            if (work != null) check()
        }
    }

    private fun check() {
        val tapped = tappedAt?.let { SystemClock.elapsedRealtime() - it < TAP_MS } == true
        if (!visible && !tapped || work == null && !left) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) schedule(work?.wifiOnly ?: saved.getBoolean(WIFI_ONLY, true))
            else context.startForegroundService(Intent(context, DownloadService::class.java))
        } catch (e: RuntimeException) {
            // It downloads all the same, only no longer than the app is let run.
            Log.w(TAG, "Couldn't ask to go on in the background", e)
            goOnWithout()
        }
    }

    private fun goOnWithout() {
        if (left) scope.launch { goOn(wait = true) }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(wifiOnly: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        val has = jobs.getPendingJob(WORK_ID)
        // One the system has for later is asked for anew when something runs, since that is what must not end with the process.
        if (has != null && (askedWifiOnly ?: has.wifiOnly) == wifiOnly && (going || (work?.running ?: 0) == 0)) return
        val network = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (wifiOnly) OnDeviceServer.WIFI.forEach(network::addTransportType)
        val job = JobInfo.Builder(WORK_ID, ComponentName(context, DownloadJob::class.java)).setUserInitiated(true).setRequiredNetwork(network.build())
            .setBackoffCriteria(AGAIN_MS, JobInfo.BACKOFF_POLICY_EXPONENTIAL).build()
        if (jobs.schedule(job) == JobScheduler.RESULT_SUCCESS) {
            askedWifiOnly = wifiOnly
            going = true
        } else {
            Log.w(TAG, "The system refused the download job")
            goOnWithout()
        }
    }

    /** Whether this job of an earlier process was asked for with Wi-Fi only. */
    private val JobInfo.wifiOnly @RequiresApi(Build.VERSION_CODES.P) get() = requiredNetwork?.let { asked -> OnDeviceServer.WIFI.any(asked::hasTransport) } == true

    /** Whether to ask for the permission to show notifications: once, so a no stays a no. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun shouldAskToNotify(): Boolean {
        if (saved.getBoolean(ASKED, false) || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
        saved.edit().putBoolean(ASKED, true).apply()
        return true
    }

    private companion object {
        const val UNFINISHED = "unfinished"
        const val WIFI_ONLY = "wifi-only"
        const val ASKED = "asked-to-notify"
    }
}

/** Passes on what the queue does, at most twice a second, until it has nothing to do. */
internal suspend fun Flow<DownloadWork?>.follow(show: (DownloadWork) -> Unit) {
    // Nothing at all comes from a server that couldn't start.
    try { withTimeout(START_MS) { first() } } catch (_: TimeoutCancellationException) { return }
    conflate().first { work ->
        if (work != null) { show(work); delay(500) }
        work == null
    }
}

/** Ends once the queue has only been waiting for a later try for a while. */
@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun Flow<DownloadWork?>.awaitRest(forMs: Long = REST_MS) {
    map { it?.resting == true }.distinctUntilChanged().mapLatest { if (it) delay(forMs); it }.first { it }
}

/** Keeps the process for the downloads from Android 14 on. The system starts it once there is the network it asks for, and again after it had to stop it. */
class DownloadJob : JobService() {
    private var following: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        val keeper = app.downloadKeeper
        fun show(work: DownloadWork?) {
            if (!keeper.dismissed) setNotification(params, WORK_ID, keeper.notification(work), JOB_END_NOTIFICATION_POLICY_REMOVE)
        }
        // The system wants one at every start.
        keeper.dismissed = false
        show(null)
        keeper.job(again = false)
        following = app.scope.launch {
            // The network is there: the job asked for it.
            keeper.goOn(wait = false)
            OnDeviceServer.checkDownloads()
            val over = coroutineScope {
                val rest = async { OnDeviceServer.downloading.awaitRest(); false }
                val end = async { OnDeviceServer.downloading.follow(::show); true }
                select { rest.onAwait { it }; end.onAwait { it } }.also { coroutineContext.cancelChildren() }
            }
            // Waiting for a site to be back, or for room on the disk, needs no device that stays awake.
            jobFinished(params, !over)
            if (over) keeper.ended() else keeper.job(again = true)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        following?.cancel()
        // Someone who stops it in the system's list of running apps wants the downloads stopped, not started again.
        val byUser = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && params.stopReason == JobParameters.STOP_REASON_USER
        if (byUser) app.downloadKeeper.pause()
        app.downloadKeeper.job(again = true)
        return !byUser
    }
}

/** Keeps the process for the downloads up to Android 13. */
class DownloadService : Service() {
    private var following: Job? = null
    private var latest = 0
    private val cpu by lazy { getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "cloudstream:downloads").apply { setReferenceCounted(false) } }
    @Suppress("DEPRECATION") // What came in its place does nothing with the screen off.
    private val wifi by lazy { (applicationContext.getSystemService(WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "cloudstream:downloads").apply { setReferenceCounted(false) } }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latest = startId
        app.downloadKeeper.dismissed = false
        try {
            val notification = app.downloadKeeper.run { notification(null, waitsFor()) }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(WORK_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(WORK_ID, notification)
        } catch (e: RuntimeException) {
            // Started again by the system after it ended the process, which from Android 12 on doesn't allow this.
            Log.w(TAG, "Not allowed in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (following?.isActive != true) following = app.scope.launch {
            app.downloadKeeper.goOn(wait = true)
            app.downloadKeeper.let { if (!it.dismissed) getSystemService(NotificationManager::class.java).notify(WORK_ID, it.notification(null)) }
            OnDeviceServer.downloading.follow(::show)
            // Not if it was asked for again meanwhile.
            if (stopSelfResult(latest)) app.downloadKeeper.ended()
        }
        return START_STICKY
    }

    private fun show(work: DownloadWork) {
        if (work.running > 0 || work.moving > 0) {
            // Renewed with every bit of progress, so one that hangs doesn't keep the device awake for good.
            cpu.acquire(AWAKE_MS)
            wifi.acquire()
        } else sleep()
        val keeper = app.downloadKeeper
        if (!keeper.dismissed) getSystemService(NotificationManager::class.java).notify(WORK_ID, keeper.notification(work))
    }

    private fun sleep() {
        if (cpu.isHeld) cpu.release()
        if (wifi.isHeld) wifi.release()
    }

    override fun onDestroy() {
        following?.cancel()
        sleep()
        super.onDestroy()
    }

    private companion object {
        /** Putting a large video together, or copying it to a slow USB drive, says nothing until it's done. */
        const val AWAKE_MS = 60 * 60_000L
    }
}
