package cz.rpicore.app.core.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/** Sleduje sítě telefonu a hlásí změny [EndpointManager]u (Wi-Fi → LTE → zpět, VPN Tailscale). */
class NetworkMonitor(context: Context, private val onChange: (NetState) -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val nets = mutableMapOf<Network, NetworkCapabilities>()
    private var last: NetState? = null

    private val cb = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            synchronized(nets) { nets[network] = caps }; publish()
        }
        override fun onLost(network: Network) {
            synchronized(nets) { nets.remove(network) }; publish()
        }
    }

    fun start() {
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(req, cb)
        publish()
    }

    fun current(): NetState = synchronized(nets) {
        val caps = nets.values
        NetState(
            connected = caps.isNotEmpty() || cm.activeNetwork != null,
            hasLan = caps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } ||
                cm.getNetworkCapabilities(cm.activeNetwork)?.let { it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) } == true,
            vpn = caps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) },
            // připojená, ale nefunkční Wi-Fi nic nemění: internet jde dál přes data
            mobile = caps.any { it.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) } && caps.none {
                (it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            },
        )
    }

    private fun publish() {
        val s = current()
        if (s != last) { last = s; onChange(s) }
    }
}
