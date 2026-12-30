package com.istarvin.cloudstream

import android.app.Activity
import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import desktop.api.DeviceKind
import com.istarvin.cloudstream.data.Api
import com.istarvin.cloudstream.data.Cast
import com.istarvin.cloudstream.data.DownloadKeeper
import com.istarvin.cloudstream.data.Downloads
import com.istarvin.cloudstream.data.Prefs
import com.istarvin.cloudstream.data.Servers
import com.istarvin.cloudstream.data.SessionVault
import com.istarvin.cloudstream.data.Setups
import com.istarvin.cloudstream.data.ThisDevice
import com.istarvin.cloudstream.player.MediaHub
import com.istarvin.cloudstream.player.PlayerActivity
import desktop.device.OnDeviceServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.io.File

class App : Application(), SingletonImageLoader.Factory {
    internal val updater by lazy { com.istarvin.cloudstream.update.AppUpdater(this, prefs, scope) }

    lateinit var prefs: Prefs
        private set
    lateinit var api: Api
        private set
    lateinit var cast: Cast
        private set
    lateinit var media: MediaHub
        private set
    lateinit var downloads: Downloads
        private set
    lateinit var downloadKeeper: DownloadKeeper
        private set
    lateinit var servers: Servers
        private set
    lateinit var setups: Setups
        private set

    /** For writes that must outlive the screen that started them (the last progress save of a closing player). */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var started = 0
    private var pendingStop: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        // One small DataStore read, so every screen starts with the paired server known.
        val (server, castPrefs, showNsfw) = runBlocking { Triple(prefs.server(), prefs.cast(), prefs.showNsfw()) }
        OnDeviceServer.vault = OnDeviceServer.Vault(SessionVault::seal, SessionVault::open)
        val thisDevice = ThisDevice(this, scope)
        api = Api(server, thisDevice::address).also { it.showNsfw = showNsfw }
        if (api.onDevice) thisDevice.use(true)
        cast = Cast(api, prefs, scope, if (isTv()) DeviceKind.TV else DeviceKind.PHONE, castPrefs, deviceName())
        // Android won't open the player from the background, where the socket only stays up for a remote session.
        cast.onPlay = { req -> if (started > 0) PlayerActivity.startCast(this, req) }
        downloads = Downloads(api, scope)
        downloadKeeper = DownloadKeeper(this, scope, thisDevice).also { it.start(inUse = api.onDevice) }
        setups = Setups(File(filesDir, "setups"), prefs, api, scope,
            // NSFW plugins count too, shown here or not.
            bind = { Api(it, thisDevice::address).also { own -> own.showNsfw = true } }, replacePluginSettings = thisDevice::replacePluginSettings)
        servers = Servers(api, prefs, cast, downloads, scope, runBlocking { prefs.servers() }, thisDevice, runBlocking { prefs.awayFrom() }, setups)
        media = MediaHub(this)
        media.onRemoteReleased = { if (started == 0) cast.stop() }
        media.start()
        registerActivityLifecycleCallbacks(Visibility())
    }

    /**
     * The casting socket is up while any screen of the app is visible (PiP included), and while this device controls
     * another's player, so its notification and the volume keys keep working with the app hidden.
     */
    private inner class Visibility : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (started++ == 0) {
                pendingStop?.cancel()
                downloads.setForeground(true)
                downloadKeeper.setVisible(true)
                cast.start()
                setups.check()
            }
        }

        override fun onActivityStopped(activity: Activity) {
            if (--started == 0) {
                downloadKeeper.setVisible(false)
                // Rotation and switching between screens stop one activity just before starting the next.
                pendingStop = scope.launch {
                    // A player that just closed still saves its position.
                    delay(1500)
                    if (started == 0) OnDeviceServer.sendChanges()
                    delay(3500)
                    if (started == 0) downloads.setForeground(false)
                    if (started == 0 && !media.holdsCast) cast.stop()
                }
            }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    private fun isTv(): Boolean =
        (getSystemService(UI_MODE_SERVICE) as? UiModeManager)?.currentModeType == Configuration.UI_MODE_TYPE_TELEVISION ||
            packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)

    /** The name the user gave the device in system settings, else its model, until they name it here. */
    private fun deviceName(): String {
        val named = runCatching { Settings.Global.getString(contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        if (!named.isNullOrBlank()) return named.take(60)
        val model = Build.MODEL.orEmpty()
        val maker = Build.MANUFACTURER.orEmpty().replaceFirstChar { it.uppercase() }
        return (if (model.startsWith(maker, ignoreCase = true)) model else "$maker $model").trim().ifEmpty { "Android" }.take(60)
    }

    // Posters load through the API's client: images the server proxies need the token too.
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { api.http })) }
        .crossfade(true)
        .build()
}

val Context.app: App get() = applicationContext as App
