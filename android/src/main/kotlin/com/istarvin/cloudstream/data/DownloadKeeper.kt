package com.istarvin.cloudstream.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.annotation.RequiresApi
import com.istarvin.cloudstream.R
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.ui.MainActivity
import desktop.device.DownloadWork
import desktop.device.OnDeviceServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.math.roundToInt

private const val TAG = "DownloadKeeper"
private const val WORK_ID = 41
private const val CHANNEL = "downloads"
/** How long the server may take to start in a process the system made for the downloads. */
private const val START_MS = 60_000L

/**
 * Keeps the process alive while the app's own server downloads, whichever server the app shows: a data transfer job from Android 14
 * on, a foreground service before. The system lets either start only while the app is on screen, so that is when it is asked for.
 */
class DownloadKeeper(private val context: Context, private val scope: CoroutineScope, private val thisDevice: ThisDevice) {
    private val saved = context.getSharedPreferences("download-keeper", Context.MODE_PRIVATE)
    private var work: DownloadWork? = null
    private var visible = false
    /** What the job was last asked for with. */
    private var askedWifiOnly: Boolean? = null

    /** [inUse] says whether the app runs on its own server, which then starts anyway. */
    fun start(inUse: Boolean) {
        // The process ended with downloads on their way, and the app shows a desktop: without this they would wait until it's back here.
        if (!inUse && saved.getBoolean(UNFINISHED, false)) thisDevice.finishDownloads()
        scope.launch {
            OnDeviceServer.downloading.collect { now ->
                val before = work
                work = now
                if ((before != null) != (now != null)) saved.edit().putBoolean(UNFINISHED, now != null).apply()
                if (now != null && (before == null || before.wifiOnly != now.wifiOnly)) check()
            }
        }
    }

    /** A screen of the app shows, or none does any more. */
    fun setVisible(on: Boolean) {
        visible = on
        check()
    }

    /** The job or service ended. More may have been queued just before. */
    fun ended() {
        scope.launch {
            delay(1000)
            check()
        }
    }

    private fun check() {
        val wanted = work?.takeIf { visible } ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) schedule(wanted.wifiOnly)
            else context.startForegroundService(Intent(context, DownloadService::class.java))
        } catch (e: RuntimeException) {
            // It downloads all the same, only no longer than the app is let run.
            Log.w(TAG, "Couldn't ask to go on in the background", e)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun schedule(wifiOnly: Boolean) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (jobs.getPendingJob(WORK_ID) != null && askedWifiOnly == wifiOnly) return
        val network = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        if (wifiOnly) OnDeviceServer.WIFI.forEach(network::addTransportType)
        val job = JobInfo.Builder(WORK_ID, ComponentName(context, DownloadJob::class.java)).setUserInitiated(true).setRequiredNetwork(network.build()).build()
        if (jobs.schedule(job) == JobScheduler.RESULT_SUCCESS) askedWifiOnly = wifiOnly else Log.w(TAG, "The system refused the download job")
    }

    /** Whether to ask for the permission to show notifications: once, so a no stays a no. */
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun shouldAskToNotify(): Boolean {
        if (saved.getBoolean(ASKED, false) || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return false
        saved.edit().putBoolean(ASKED, true).apply()
        return true
    }

    private companion object {
        const val UNFINISHED = "unfinished"
        const val ASKED = "asked-to-notify"
    }
}

/** Passes on what the queue does, at most twice a second, until it has nothing to do. */
private suspend fun Flow<DownloadWork?>.follow(show: (DownloadWork) -> Unit) {
    // Nothing at all comes from a server that couldn't start.
    try { withTimeout(START_MS) { first() } } catch (_: TimeoutCancellationException) { return }
    conflate().first { work ->
        if (work != null) { show(work); delay(500) }
        work == null
    }
}

/** Keeps the process for the downloads from Android 14 on. The system starts it once there is the network it asks for, and again after it had to stop it. */
class DownloadJob : JobService() {
    private var following: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        fun show(work: DownloadWork?) = setNotification(params, WORK_ID, downloadNotification(this, work), JOB_END_NOTIFICATION_POLICY_REMOVE)
        show(null)
        following = app.scope.launch {
            OnDeviceServer.downloading.follow(::show)
            jobFinished(params, false)
            app.downloadKeeper.ended()
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        following?.cancel()
        // Someone who stops it in the system's list of running apps wants the downloads stopped, not started again.
        val byUser = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && params.stopReason == JobParameters.STOP_REASON_USER
        if (byUser) app.scope.launch { OnDeviceServer.pauseDownloads() }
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
        try {
            val notification = downloadNotification(this, null)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) startForeground(WORK_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(WORK_ID, notification)
        } catch (e: RuntimeException) {
            // Started again by the system after it ended the process, which from Android 12 on doesn't allow this.
            Log.w(TAG, "Not allowed in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        if (following?.isActive != true) following = app.scope.launch {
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
        getSystemService(NotificationManager::class.java).notify(WORK_ID, downloadNotification(this, work))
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

/** "Pause" on the notification. */
class PauseDownloads : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val result = goAsync()
        context.app.scope.launch { try { OnDeviceServer.pauseDownloads() } finally { result.finish() } }
    }
}

/** [work] as a notification's title and text. */
internal fun DownloadWork.words(): Pair<String, String> {
    val title = when {
        running == 0 && moving > 0 -> if (moving == 1) "Moving a video to your folder" else "Moving $moving videos to your folder"
        running == 0 -> if (waiting == 1) "1 download is waiting" else "$waiting downloads are waiting"
        title != null -> "Downloading $title"
        running == 1 -> "Downloading a video"
        else -> "Downloading $running videos"
    }
    val text = listOfNotNull(
        when {
            running == 0 -> why.takeIf { moving == 0 }
            total > 0 -> "${formatBytes(done)} of ${formatBytes(total)}"
            done > 0 -> formatBytes(done)
            else -> null
        },
        "$waiting waiting".takeIf { (running > 0 || moving > 0) && waiting > 0 },
    ).joinToString(" · ")
    return title to text
}

private fun downloadNotification(context: Context, work: DownloadWork?): Notification {
    val manager = context.getSystemService(NotificationManager::class.java)
    manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Progress of downloads to this device"
        setShowBadge(false)
    })
    val open = PendingIntent.getActivity(context, WORK_ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
    val pause = PendingIntent.getBroadcast(context, WORK_ID, Intent(context, PauseDownloads::class.java), PendingIntent.FLAG_IMMUTABLE)
    val (title, text) = work?.words() ?: ("Downloads" to "Starting…")
    return Notification.Builder(context, CHANNEL)
        .setSmallIcon(R.drawable.ic_download)
        .setContentTitle(title).setContentText(text)
        .setContentIntent(open)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
        .apply {
            if (work == null) return@apply
            if (work.total > 0) setProgress(100, (work.done * 100.0 / work.total).roundToInt().coerceIn(0, 100), false)
            else if (work.running > 0 || work.moving > 0) setProgress(0, 0, true)
            if (work.running > 0 || work.waiting > 0) addAction(Notification.Action.Builder(null as Icon?, "Pause", pause).build())
        }.build()
}
