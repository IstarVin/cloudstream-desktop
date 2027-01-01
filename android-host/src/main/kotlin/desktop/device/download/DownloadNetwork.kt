package desktop.device.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Whether downloads may use the network the device is on, and [changed] when the answer is another one. */
internal class DownloadNetwork(context: Context, private val wifiOnly: () -> Boolean, private val changed: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var network: NetworkCapabilities? = manager.getNetworkCapabilities(manager.activeNetwork)
    /** The system keeps this app off it, as it may do with one in the background. */
    @Volatile private var blocked = false

    /** Why not, null when they may. */
    fun hold(): String? {
        val on = network
        return when {
            on == null || blocked -> NO_NETWORK
            wifiOnly() && WIFI.none(on::hasTransport) -> NO_WIFI
            else -> null
        }
    }

    /** Follows the network from here on, for as long as the process lives. */
    fun watch() {
        follow(changed)
    }

    private fun follow(changed: () -> Unit) = object : ConnectivityManager.NetworkCallback() {
        private var last = hold()

        // What comes with each call is right; asking the manager from in here may get the state from before it.
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = now { this@DownloadNetwork.network = networkCapabilities }
        override fun onLost(network: Network) = now { this@DownloadNetwork.network = null }
        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) = now { this@DownloadNetwork.blocked = blocked }

        private fun now(update: () -> Unit) {
            update()
            val why = hold()
            if (why != last) { last = why; changed() }
        }
    }.also(manager::registerDefaultNetworkCallback)

    companion object {
        const val NO_NETWORK = "No network"
        const val NO_WIFI = "No Wi-Fi"

        /** Whether downloads may use the network the device is on, first as it is now and then each time that changes. */
        fun fits(context: Context, wifiOnly: Boolean): Flow<Boolean> = callbackFlow {
            val network = DownloadNetwork(context, { wifiOnly }) {}
            val callback = network.follow { trySend(network.hold() == null) }
            trySend(network.hold() == null)
            awaitClose { network.manager.unregisterNetworkCallback(callback) }
        }.distinctUntilChanged()

        /** What counts as Wi-Fi. A cable does too: most TVs have one. */
        val WIFI = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
