package dev.wifix.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import java.net.Inet4Address
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Istantanea di una rete Wi-Fi attiva (di sistema o forzata dall'app). */
data class WifiNetState(
    val network: Network,
    val caps: NetworkCapabilities? = null,
    val lp: LinkProperties? = null,
    val forced: Boolean = false,
) {
    val wifiInfo: WifiInfo? get() = caps?.transportInfo as? WifiInfo
    val ssid: String get() = WifiUtils.cleanSsid(wifiInfo?.ssid)
    val bssid: String get() = wifiInfo?.bssid?.lowercase()?.takeIf { it != "02:00:00:00:00:00" } ?: ""
    val hasInternet: Boolean get() = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    val validated: Boolean get() = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    val gateway: String?
        get() = lp?.routes?.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress
            ?: lp?.routes?.firstOrNull { it.isDefaultRoute && it.hasGateway() }?.gateway?.hostAddress
    val ipv4: List<String>
        get() = lp?.linkAddresses?.filter { it.address is Inet4Address }?.map { "${it.address.hostAddress}/${it.prefixLength}" } ?: emptyList()
    val ipv6: List<String>
        get() = lp?.linkAddresses?.filter { it.address !is Inet4Address }?.map { "${it.address.hostAddress}/${it.prefixLength}" } ?: emptyList()
    val dns: List<String> get() = lp?.dnsServers?.mapNotNull { it.hostAddress } ?: emptyList()

    val label: String
        get() = buildString {
            append(ssid.ifBlank { "Wi-Fi" })
            if (bssid.isNotBlank()) append(" · ").append(bssid)
            if (forced) append(" (AP scelto)")
        }
}

data class RoamEvent(
    val time: Long,
    val ssid: String,
    val from: String?,
    val to: String?,
    val rssi: Int?,
    val freq: Int?,
)

/** Segue le reti Wi-Fi di sistema e registra i cambi di BSSID (roaming). */
class NetworkTracker(context: Context) {

    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private val _networks = MutableStateFlow<Map<Network, WifiNetState>>(emptyMap())
    val networks: StateFlow<Map<Network, WifiNetState>> = _networks

    private val _roamLog = MutableStateFlow<List<RoamEvent>>(emptyList())
    val roamLog: StateFlow<List<RoamEvent>> = _roamLog

    /** Storico RSSI della rete Wi-Fi di sistema (ultimi ~120 campioni). */
    private val _rssiHistory = MutableStateFlow<List<Int>>(emptyList())
    val rssiHistory: StateFlow<List<Int>> = _rssiHistory

    private val lastBssid = HashMap<Network, String>()
    private var registered = false

    private val callback = object : ConnectivityManager.NetworkCallback(
        ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
    ) {
        override fun onAvailable(network: Network) {
            _networks.update { it + (network to (it[network] ?: WifiNetState(network))) }
        }

        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val prev = _networks.value[network] ?: WifiNetState(network)
            val next = prev.copy(caps = caps)
            _networks.update { it + (network to next) }
            val info = next.wifiInfo ?: return
            val bssid = next.bssid
            if (next.hasInternet) {
                _rssiHistory.update { (it + info.rssi).takeLast(120) }
            }
            if (bssid.isNotBlank()) {
                val old = lastBssid[network]
                if (old != bssid) {
                    lastBssid[network] = bssid
                    log(RoamEvent(System.currentTimeMillis(), next.ssid, old, bssid, info.rssi, info.frequency))
                }
            }
        }

        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
            val prev = _networks.value[network] ?: WifiNetState(network)
            _networks.update { it + (network to prev.copy(lp = lp)) }
        }

        override fun onLost(network: Network) {
            val prev = _networks.value[network]
            _networks.update { it - network }
            val old = lastBssid.remove(network)
            if (prev != null) {
                log(RoamEvent(System.currentTimeMillis(), prev.ssid, old, null, null, null))
            }
        }
    }

    private fun log(e: RoamEvent) {
        _roamLog.update { (listOf(e) + it).take(200) }
    }

    fun clearLog() {
        _roamLog.value = emptyList()
    }

    fun start() {
        if (registered) return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(req, callback)
            registered = true
        } catch (ignored: Exception) {
        }
    }

    fun stop() {
        if (!registered) return
        runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
    }

    /** La rete Wi-Fi di sistema "principale" (quella con Internet), se c'è. */
    fun primary(): WifiNetState? {
        val all = _networks.value.values
        return all.firstOrNull { it.hasInternet } ?: all.firstOrNull()
    }

    fun isDefaultNetwork(network: Network): Boolean = cm.activeNetwork == network
}
