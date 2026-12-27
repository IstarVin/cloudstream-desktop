package desktop.device.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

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
            on == null || blocked -> "No network"
            wifiOnly() && WIFI.none(on::hasTransport) -> "No Wi-Fi"
            else -> null
        }
    }

    /** Follows the network from here on, for as long as the process lives. */
    fun watch() = manager.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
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
    })

    companion object {
        /** What counts as Wi-Fi. A cable does too: most TVs have one. */
        val WIFI = listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)
    }
}
