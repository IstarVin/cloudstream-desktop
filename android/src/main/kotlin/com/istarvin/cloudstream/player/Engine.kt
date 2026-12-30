@file:OptIn(UnstableApi::class)

package com.istarvin.cloudstream.player

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Base64
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mkv.MatroskaExtractor
import androidx.media3.ui.SubtitleView
import desktop.api.ClearKeyDto
import desktop.api.StreamDto
import desktop.device.OnDeviceServer
import desktop.player.SubtitleLine
import desktop.player.SubtitleLines
import io.github.peerless2012.ass.media.AssHandler
import io.github.peerless2012.ass.media.AssHandlerConfig
import io.github.peerless2012.ass.media.extractor.AssMatroskaExtractor
import io.github.peerless2012.ass.media.kt.withAssSupport
import io.github.peerless2012.ass.media.parser.AssSubtitleParserFactory
import io.github.peerless2012.ass.media.type.AssRenderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * ExoPlayer with libass for ASS/SSA subtitles (side-loaded and inside MKV), HLS, DASH and ClearKey, fetching through
 * the app's OkHttp client so requests to the desktop carry the pairing token.
 *
 * ASS renders in an OpenGL overlay on top of the [SubtitleView] ([attach]), at the viewport's resolution, so styles,
 * positions and animations come out as in mpv. Other formats render as ordinary cues in the same view.
 */
class Engine(context: Context, private val http: OkHttpClient) {
    private val httpFactory = OkHttpDataSource.Factory(http)
    private val dataSourceFactory: DataSource.Factory =
        SequentialRouter.Factory(DefaultDataSource.Factory(context, httpFactory)) { sequential }

    /** The ClearKey key of the link being prepared; the DRM provider reads it when ExoPlayer asks. */
    @Volatile private var clearKey: ClearKeyDto? = null

    /** Flags for the next Matroska extractor; [item] sets them from whether the link's host honours `Range`. */
    @Volatile private var matroskaFlags = 0

    /** The front-to-back download of the current link when its host ignores `Range` and the file is Matroska. */
    @Volatile private var sequential: SequentialSession? = null
    private val sequentialDir = File(context.cacheDir, "sequential").apply { deleteRecursively() }

    /** The current link is starting and isn't the last one: a host that doesn't answer isn't worth another try. */
    @Volatile private var impatient = false

    val ass = AssHandler(AssRenderType.OVERLAY_OPEN_GL, AssHandlerConfig())

    /** When subtitles are shown, and the lines they have. */
    internal val sync = SubtitleSync()

    val player: ExoPlayer

    init {
        val parsers = AssSubtitleParserFactory(ass)
        // The library's own wrapper would drop the flags, so the libass-aware Matroska extractor is swapped in here.
        val extractors = ExtractorsFactory {
            val session = sequential
            DefaultExtractorsFactory().createExtractors().map {
                if (it is MatroskaExtractor) AssMatroskaExtractor(parsers, ass, matroskaFlags).let { mkv ->
                    if (session != null) SequentialSeekExtractor(mkv, session) else mkv
                } else it
            }.toTypedArray()
        }
        val sources = DefaultMediaSourceFactory(dataSourceFactory, extractors)
            .setSubtitleParserFactory(parsers)
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                    val load = info.loadEventInfo
                    return if (impatient && silentHost(load.bytesLoaded, load.loadDurationMs)) C.TIME_UNSET else super.getRetryDelayMsFor(info)
                }
            })
            .setDrmSessionManagerProvider { item ->
                val key = clearKey
                if (item.localConfiguration?.drmConfiguration == null || key == null) DrmSessionManager.DRM_UNSUPPORTED
                else DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.CLEARKEY_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .build(ClearKeyCallback(key))
            }
        val renderers = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        // Keep recent samples for backward seeks, including the keyframe needed to decode them.
        // Buffer ahead without delaying startup; high-bitrate streams hit the byte target sooner. What is kept behind
        // counts toward that target too, so it has to be short, or a 4K stream has next to nothing ahead.
        val loadControl = DefaultLoadControl.Builder()
            .setBackBuffer(BACK_BUFFER_MS, true)
            .setBufferDurationsMs(
                60_000,
                120_000,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_MS,
                DefaultLoadControl.DEFAULT_BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .setTargetBufferBytes(bufferBytes(Runtime.getRuntime().maxMemory()))
            .setPrioritizeTimeOverSizeThresholds(false)
            .build()
        player = ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .setMediaSourceFactory(sources)
            .setRenderersFactory(SyncRenderersFactory(renderers.withAssSupport(ass), ass, sync))
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Keeps the CPU and Wi-Fi awake, or playback with the screen off stalls.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(10_000)
            .build()
        ass.init(player)
        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) impatient = false
            }

            override fun onEvents(player: Player, events: Player.Events) {
                if (!events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_PLAY_WHEN_READY_CHANGED)) return
                OnDeviceServer.playing(this@Engine, player.playWhenReady && player.playbackState in listOf(Player.STATE_BUFFERING, Player.STATE_READY))
            }

            // libass was told no size if the subtitles were there before the picture, as when an episode starts in the background.
            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) ass.render?.setStorageSize(videoSize.width, videoSize.height)
            }
        })
    }

    /** Puts the libass overlay into the player view's subtitle layer. Call once per view. */
    fun attach(view: SubtitleView) {
        view.withAssSupport(ass)
    }

    /** Text size for ASS subtitles (1 = as authored). */
    fun setAssScale(scale: Float) {
        ass.render?.setFontScale(scale)
        ass.renderCallback = { it?.setFontScale(scale) }
    }

    /** Shows subtitles [ms] later than their file says, or earlier if it is negative. */
    fun setSubtitleDelay(ms: Long) {
        if (sync.delayUs == ms * 1000) return
        sync.delayUs = ms * 1000
        redrawSubtitles()
    }

    /** Has the lines still to come read as far as the video has loaded, or no longer. */
    fun listSubtitleLines(on: Boolean) {
        sync.listing = on
        if (on) redrawSubtitles()
    }

    /** A paused video doesn't look at its subtitles for up to a second. After a message, even an empty one, it does. */
    private fun redrawSubtitles() {
        player.createMessage { _, _ -> }.send()
    }

    /**
     * The lines of the subtitle on screen, whose track is [format]: all of them if it is a file, or as many as were read
     * from the stream so far.
     */
    internal fun subtitleLines(format: Format): List<SubtitleLine> = SubtitleLines.tidy(
        if (format.ass) ass.track?.getEvents().orEmpty().map { SubtitleLine(it.start, it.start + it.duration, SubtitleLines.assText(it.text)) }
        else sync.cues(format.id)?.lines().orEmpty(),
    )

    /** How the host serves a progressive file: [RANGES] if it honours `Range`, otherwise front to back only. */
    enum class Access { RANGES, SEQUENTIAL, SEQUENTIAL_MKV }

    /**
     * Asks the host at [url] for one byte. A `206` means ranges work. A `200` means the file can only be read from the
     * start; its first bytes then say whether it's Matroska, which [item] can play with seeking. The answer is
     * [Access.RANGES] when [stream] isn't a plain file or the probe is inconclusive, so playback goes as it always did.
     * With [others] to go on with, a host that doesn't answer fails here: the player would only wait for it once more.
     */
    suspend fun probe(stream: StreamDto, url: String, others: Boolean): Access {
        if (stream.type != "VIDEO") return Access.RANGES
        return withContext(Dispatchers.IO) {
            val asked = SystemClock.elapsedRealtime()
            val access = runCatching {
                val request = Request.Builder().url(url).header("Range", "bytes=0-0")
                    .apply { if (!stream.proxied) stream.headers.forEach { (k, v) -> header(k, v) } }.build()
                http.newCall(request).execute().use {
                    when {
                        !it.isSuccessful -> null
                        it.code != 200 -> Access.RANGES
                        it.peekBody(4).bytes().contentEquals(EBML_MAGIC) -> Access.SEQUENTIAL_MKV
                        else -> Access.SEQUENTIAL
                    }
                }
            }.getOrNull()
            if (access == null && others && silentHost(0, SystemClock.elapsedRealtime() - asked)) throw IOException("No answer from the host")
            access ?: Access.RANGES
        }
    }

    /**
     * The media item for [stream] at [url] (already resolved against the server), with the side-loaded [subtitles] and
     * the [metadata] the notification shows. Direct links carry their own headers; proxied ones only need the token the client adds.
     * With an [access] other than [Access.RANGES] the host ignores `Range`. A Matroska file then plays from one download
     * kept on disk, seekable as far as it has arrived (the extractor would otherwise request the cues at the file's tail,
     * get the whole file back and read through all of it first, and every seek would restart it from byte 0).
     * With [others] there is another link to go on with if this one doesn't start.
     */
    fun item(
        stream: StreamDto,
        url: String,
        subtitles: List<MediaItem.SubtitleConfiguration>,
        metadata: androidx.media3.common.MediaMetadata,
        access: Access = Access.RANGES,
        others: Boolean = false,
    ): MediaItem {
        impatient = others
        clearKey = stream.clearKey
        matroskaFlags = if (access == Access.RANGES) 0 else MatroskaExtractor.FLAG_DISABLE_SEEK_FOR_CUES
        retire(sequential)
        sequential = if (access == Access.SEQUENTIAL_MKV) {
            SequentialSession(url, http, if (stream.proxied) emptyMap() else stream.headers, File(sequentialDir, UUID.randomUUID().toString()))
        } else null
        httpFactory.setDefaultRequestProperties(if (stream.proxied) emptyMap() else stream.headers)
        return MediaItem.Builder()
            .setUri(url)
            .setMimeType(
                when (stream.type) {
                    "M3U8" -> MimeTypes.APPLICATION_M3U8
                    "DASH" -> MimeTypes.APPLICATION_MPD
                    else -> null
                },
            )
            .setSubtitleConfigurations(subtitles)
            .setMediaMetadata(metadata)
            .apply { if (stream.clearKey != null) setDrmConfiguration(MediaItem.DrmConfiguration.Builder(C.CLEARKEY_UUID).build()) }
            .build()
    }

    /** Closes a finished download a moment later: the player may still be reading it while the next item is set. */
    private fun retire(session: SequentialSession?) {
        session ?: return
        Handler(Looper.getMainLooper()).postDelayed(session::close, 3_000)
    }

    fun release() {
        player.release()
        OnDeviceServer.playing(this, false)
        sequential?.close()
        sequential = null
    }

    private companion object {
        /** The first four bytes of every Matroska and WebM file. */
        val EBML_MAGIC = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte())
    }
}

/** How much of what was played stays loaded: one double tap back by default. Media3 can't change it later on. */
internal const val BACK_BUFFER_MS = 10_000

/**
 * How many bytes of the video may be loaded in an app that may use [maxHeap]. They are on the Java heap, which the app
 * and, on "This device", the plugins need as well.
 */
internal fun bufferBytes(maxHeap: Long): Int = (maxHeap / 3).coerceIn(32L shl 20, 128L shl 20).toInt()

/** Whether a load that failed after [durationMs] says that the host doesn't answer at all: a long wait, and not a byte. */
internal fun silentHost(bytesLoaded: Long, durationMs: Long) = bytesLoaded == 0L && durationMs > 5_000

/**
 * Answers ClearKey license requests locally with the link's key. The request lists the key ids the content needs; a
 * single-key link's key goes to the id the server named, or to whichever id the content asks for.
 */
private class ClearKeyCallback(private val key: ClearKeyDto) : MediaDrmCallback {
    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest): MediaDrmCallback.Response =
        throw UnsupportedOperationException("ClearKey needs no provisioning")

    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
        val requested = runCatching {
            val kids = JSONObject(String(request.data)).getJSONArray("kids")
            (0 until kids.length()).map { kids.getString(it) }
        }.getOrDefault(emptyList())
        val kids = key.kid?.let { listOf(b64(hex(it))) } ?: requested.ifEmpty { listOf("") }
        val keys = JSONArray()
        kids.forEach { kid -> keys.put(JSONObject().put("kty", "oct").put("kid", kid).put("k", b64(hex(key.key)))) }
        return MediaDrmCallback.Response(JSONObject().put("keys", keys).put("type", "temporary").toString().toByteArray())
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
}
