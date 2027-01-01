package com.istarvin.cloudstream.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.istarvin.cloudstream.R
import com.istarvin.cloudstream.app
import com.istarvin.cloudstream.player.PlayerActivity
import com.istarvin.cloudstream.ui.MainActivity
import com.istarvin.cloudstream.ui.pictureRequest
import desktop.api.PlayRequest
import desktop.device.DownloadRest
import desktop.device.DownloadWork
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

private const val CHANNEL = "downloads"
private const val PAUSED_ID = 42
private const val ENDED_ID = 43
/** Above this many downloads a part of the bar for each would be too small to see. */
private const val MAX_PARTS = 12
/** A chip in the status bar always shows this many characters whole, and may cut more. */
private const val CHIP_CHARS = 6
private const val POSTER_PX = 256
private const val POSTER_MS = 5_000L
/** Android takes an app that handles a broadcast for 10 seconds for one that hangs. */
private const val RECEIVE_MS = 8_000L

/** What a notification about downloads says. */
internal data class DownloadWords(
    val title: String,
    /** Beside the app's name, or after the title while it is collapsed, when there is no room for [text]. */
    val side: String?,
    val text: String?,
    /** In the status bar while it is a Live Update. */
    val chip: String? = null,
)

private fun parts(vararg said: String?) = said.filterNot { it.isNullOrEmpty() }.joinToString(" · ").ifEmpty { null }

private fun size(done: Long, total: Long): String? = when {
    total > 0 -> "${formatBytes(done)} of ${formatBytes(total)}"
    done > 0 -> formatBytes(done)
    else -> null
}

private fun count(n: Int, episodes: Boolean) = if (episodes) (if (n == 1) "1 episode" else "$n episodes") else if (n == 1) "1 video" else "$n videos"

internal fun DownloadWork.words(): DownloadWords {
    if (running == 0 && moving > 0) return DownloadWords(
        if (moving == 1) "Moving a video to your folder" else "Moving $moving videos to your folder", null, "$waiting waiting".takeIf { waiting > 0 },
    )
    if (running == 0) return DownloadWords(
        if (waiting == 1) "1 download is waiting" else "$waiting downloads are waiting", null,
        when (why) {
            DownloadWork.NO_WIFI -> if (waiting == 1) "It starts again on Wi-Fi" else "They start again on Wi-Fi"
            DownloadWork.NO_NETWORK -> if (waiting == 1) "It starts again when you're online" else "They start again when you're online"
            else -> why
        },
    )
    val left = eta?.let { if (it < 60) "under a minute left" else "${formatEta(it.toDouble())} left" }
    val size = size(done, total) ?: "Starting…"
    val percent = fraction?.let { "${(it * 100).toInt()}%" }
    val name = title ?: if (running == 1) "Downloading a video" else "Downloading $running videos"
    if (all == 1) return DownloadWords(name, left, parts(episodes, size, speed.takeIf { it > 0 }?.let { "${formatBytes(it)}/s" }), percent)
    return DownloadWords(
        name,
        if (running == 1) "${finished + 1} of $all" else "$finished of $all done",
        // What it is comes first: the end is cut off where there is no room.
        if (episodes != null) parts(episodes, left ?: size) else parts(size, left),
        if (running == 1) "${finished + 1} of $all".let { if (it.length > CHIP_CHARS) it.replace(" of ", "/") else it } else percent,
    )
}

internal fun DownloadRest.Paused.words(): DownloadWords {
    val n = ids.size
    return DownloadWords(
        title ?: if (n == 1) "A video" else count(n, false), "Paused",
        if (n == 1) parts(episodes, size(done, total)) else if (title != null) "${count(n, episodes != null)} left" else size(done, total),
    )
}

internal fun DownloadRest.Ended.words(): DownloadWords {
    val several = finished + failed > 1
    val lost = "$failed failed".takeIf { failed > 0 }
    return when {
        finished == 0 -> DownloadWords("Couldn't download ${title ?: if (several) count(failed, false) else "a video"}", null, if (several) lost else parts(episodes, error))
        title == null && finished > 1 -> DownloadWords("${count(finished, false)} are ready", null, parts(formatBytes(bytes), lost))
        else -> DownloadWords("${title ?: "A video"} is ready", null, parts(if (finished > 1) count(finished, episodes != null) else episodes, formatBytes(bytes), lost))
    }
}

/**
 * The notifications about the app's own downloads. What downloads now is a Live Update from Android 16 on: at the top of the shade and
 * the lock screen, with a chip in the status bar. Everything else is an ordinary silent one, as are all of them before that.
 */
internal class DownloadNotices(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    /** The last poster asked for, by its address. */
    private var poster: Pair<String, CompletableDeferred<Bitmap?>>? = null
    /** How the last round ended that this process showed the end of. */
    private var ended: DownloadRest.Ended? = null

    /** With no [work] yet, the server is starting, or it will be once there is what it is [waitingFor]. */
    fun progress(work: DownloadWork?, waitingFor: String? = null): Notification {
        val words = work?.words() ?: DownloadWords("Downloads", null, waitingFor ?: "Starting…")
        return notification(words, work?.poster?.let(::ready)).apply {
            setCategory(NotificationCompat.CATEGORY_PROGRESS).setOngoing(true)
            setDeleteIntent(action(DownloadActions.DISMISSED))
            if (work == null) return@apply
            if (work.running > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                setStyle(bar(work)).setRequestPromotedOngoing(true)
                words.chip?.let(::setShortCriticalText)
            } else if (work.running > 0 || work.moving > 0) {
                setProgress(100, ((work.fraction ?: 0f) * 100).roundToInt(), work.fraction == null)
            }
            if (work.running + work.waiting > 0) addAction(0, if (work.running + work.waiting > 1) "Pause all" else "Pause", action(DownloadActions.PAUSE))
            work.only?.let { addAction(0, "Cancel", action(DownloadActions.CANCEL, listOf(it))) }
        }.build()
    }

    /** A bar with a part for each download, which the marker moves along. */
    private fun bar(work: DownloadWork): NotificationCompat.ProgressStyle {
        val parts = work.all.takeIf { it <= MAX_PARTS } ?: 1
        return NotificationCompat.ProgressStyle()
            .setProgressSegments(List(parts) { NotificationCompat.ProgressStyle.Segment(100) })
            .setProgress(((work.fraction ?: 0f) * parts * 100).roundToInt())
            .setProgressIndeterminate(work.fraction == null)
            .setProgressTrackerIcon(IconCompat.createWithResource(context, R.drawable.ic_download_marker))
    }

    /** Says what came of a round that is paused or over. */
    suspend fun show(rest: DownloadRest, canWatch: Boolean) {
        when (rest) {
            DownloadRest.Going -> {
                manager.cancel(PAUSED_ID)
                // Most likely what failed is being tried again. What is ready stays so.
                if (ended?.finished == 0) clearEnded()
            }
            is DownloadRest.Quiet -> {
                // One from a process before this stays as long as there is something to resume.
                if (!rest.paused) manager.cancel(PAUSED_ID)
                if (ended != null && !rest.kept) clearEnded()
            }
            is DownloadRest.Paused -> manager.notify(PAUSED_ID, notification(rest.words(), rest.poster?.let { load(it) }).apply {
                rest.fraction?.let { setProgress(100, (it * 100).roundToInt(), false) }
                addAction(0, if (rest.ids.size > 1) "Resume all" else "Resume", action(DownloadActions.RESUME, rest.ids))
                rest.ids.singleOrNull()?.let { addAction(0, "Cancel", action(DownloadActions.CANCEL, listOf(it))) }
            }.build())
            is DownloadRest.Ended -> {
                manager.cancel(PAUSED_ID)
                manager.notify(ENDED_ID, notification(rest.words(), rest.poster?.let { load(it) }).apply {
                    setAutoCancel(true)
                    rest.first?.takeIf { canWatch }?.let { first ->
                        val play = PlayerActivity.intent(context, PlayRequest(first.provider, first.url, first.data)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        addAction(0, "Watch", PendingIntent.getActivity(context, ENDED_ID, play, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                    }
                }.build())
                ended = rest
            }
        }
    }

    fun clearPaused() = manager.cancel(PAUSED_ID)

    private fun clearEnded() {
        manager.cancel(ENDED_ID)
        ended = null
    }

    /** The app has left its own server, and another can't play what was downloaded here. */
    suspend fun withoutWatch() {
        if (manager.activeNotifications.none { it.id == ENDED_ID }) return
        // What a process before this one showed can't be told again.
        ended?.let { show(it, canWatch = false) } ?: manager.cancel(ENDED_ID)
    }

    private fun notification(words: DownloadWords, picture: Bitmap?): NotificationCompat.Builder {
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Downloads to this device"
            setShowBadge(false)
        })
        val open = Intent(context, MainActivity::class.java).setAction(MainActivity.OPEN_DOWNLOADS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_download)
            .setContentTitle(words.title).setContentText(words.text).setSubText(words.side)
            .setLargeIcon(picture)
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE))
            .setOnlyAlertOnce(true).setShowWhen(false)
    }

    private fun action(name: String, ids: List<Long> = emptyList()): PendingIntent = PendingIntent.getBroadcast(
        context, 0, Intent(context, DownloadActions::class.java).setAction(name).putExtra(DownloadActions.IDS, ids.toLongArray()),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /** The poster at [url] if it is there by now. Loading doesn't hold up the notification, which is renewed every second. */
    private fun ready(url: String): Bitmap? = ask(url).let { if (it.isCompleted) it.getCompletedOrNull() else null }

    private suspend fun load(url: String): Bitmap? = withTimeoutOrNull(POSTER_MS) { ask(url).await() }

    private fun CompletableDeferred<Bitmap?>.getCompletedOrNull(): Bitmap? {
        @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
        return getCompleted()
    }

    private fun ask(url: String): CompletableDeferred<Bitmap?> {
        poster?.let { (of, bitmap) -> if (of == url) return bitmap }
        val asked = CompletableDeferred<Bitmap?>()
        poster = url to asked
        context.app.scope.launch {
            asked.complete(runCatching {
                val request = pictureRequest(context, url, null)?.newBuilder()?.size(POSTER_PX)?.allowHardware(false)?.build()
                request?.let { (SingletonImageLoader.get(context).execute(it) as? SuccessResult)?.image?.toBitmap()?.let(::whole) }
            }.getOrNull())
        }
        return asked
    }

    /** All of [picture] with round corners, at the end of a square: Android cuts anything taller than wide to one. */
    private fun whole(picture: Bitmap): Bitmap {
        val side = POSTER_PX.toFloat()
        val scale = minOf(side / picture.width, side / picture.height)
        val place = RectF(side - picture.width * scale, (side - picture.height * scale) / 2, side, (side + picture.height * scale) / 2)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(scale, scale); postTranslate(place.left, place.top) })
        }
        return createBitmap(POSTER_PX, POSTER_PX).also { Canvas(it).drawRoundRect(place, side / 10, side / 10, paint) }
    }
}

/** The buttons of the notifications, and swiping one away. */
class DownloadActions : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val ids = intent.getLongArrayExtra(IDS)?.toList().orEmpty()
        val keeper = context.app.downloadKeeper
        val doing = when (intent.action) {
            PAUSE -> keeper.pause()
            RESUME -> keeper.resume(ids)
            CANCEL -> keeper.cancel(ids)
            DISMISSED -> { keeper.dismissed = true; return }
            else -> return
        }
        // With the app closed the server has to start first, and without this the system may end or freeze the process before it has.
        val result = goAsync()
        context.app.scope.launch { try { withTimeoutOrNull(RECEIVE_MS) { doing.join() } } finally { result.finish() } }
    }

    internal companion object {
        const val PAUSE = "pause"
        const val RESUME = "resume"
        const val CANCEL = "cancel"
        const val DISMISSED = "dismissed"
        const val IDS = "ids"
    }
}
