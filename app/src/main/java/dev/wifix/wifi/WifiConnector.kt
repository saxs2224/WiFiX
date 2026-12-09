package dev.wifix.wifi

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiEnterpriseConfig
import android.net.wifi.WifiNetworkSpecifier
import dev.wifix.AppLog
import dev.wifix.data.EnterpriseProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

data class ConnectRequest(
    /** SSID inviato ad Android: vuoto = richiesta "solo BSSID" (per reti già salvate nel sistema). */
    val ssid: String,
    val bssid: String,
    val security: Security,
    val passphrase: String = "",
    val enterprise: EnterpriseProfile? = null,
    /** Nome reale della rete, per messaggi e controlli. */
    val networkName: String = ssid,
)

sealed interface ConnState {
    data object Idle : ConnState
    data class Connecting(val target: String) : ConnState
    data class Connected(val target: String) : ConnState
    data class Failed(val reason: String) : ConnState
    data class Lost(val target: String) : ConnState
}

/**
 * Collega il telefono a un BSSID preciso con WifiNetworkSpecifier (API pubblica AOSP).
 *
 * - Android si associa ESATTAMENTE a quell'AP: niente roaming verso altri BSSID.
 * - La rete è riservata a WiFix: i test passano da lì, le altre app no.
 * - La prima volta il sistema mostra un dialogo di conferma.
 * - Resta attiva finché l'app è aperta o finché premi "Disconnetti".
 */
class WifiConnector(context: Context) {

    private val cm = context.getSystemService(ConnectivityManager::class.java)

    private val _state = MutableStateFlow<ConnState>(ConnState.Idle)
    val state: StateFlow<ConnState> = _state

    private val _net = MutableStateFlow<WifiNetState?>(null)
    val net: StateFlow<WifiNetState?> = _net

    private var callback: ConnectivityManager.NetworkCallback? = null

    /** true se c'è una richiesta aperta (in corso o connessa). */
    val hasActiveRequest: Boolean get() = callback != null

    fun connect(req: ConnectRequest) {
        release()
        val target = "${req.networkName.ifBlank { "?" }} · ${req.bssid.lowercase()}" +
            if (req.ssid.isBlank()) " (solo BSSID)" else ""

        AppLog.i(
            "CONN",
            "richiesta $target · sicurezza=${req.security}" +
                (req.enterprise?.let { " eap=${it.eap}/${it.phase2} ca=${it.caDer.size} dominio=${it.domain}" } ?: ""),
        )
        val specifier = try {
            buildSpecifier(req)
        } catch (e: Exception) {
            AppLog.i("CONN", "configurazione non valida: ${e.message}")
            _state.value = ConnState.Failed(e.message ?: e.javaClass.simpleName)
            return
        }

        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()

        val cb = object : ConnectivityManager.NetworkCallback(
            ConnectivityManager.NetworkCallback.FLAG_INCLUDE_LOCATION_INFO,
        ) {
            override fun onAvailable(network: Network) {
                AppLog.i("CONN", "disponibile: $network")
                _net.value = WifiNetState(network, forced = true)
                _state.value = ConnState.Connected(target)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val prev = _net.value?.bssid
                _net.update { (it ?: WifiNetState(network, forced = true)).copy(caps = caps) }
                val now = _net.value
                if (now != null && now.bssid.isNotBlank() && now.bssid != prev) {
                    AppLog.i("CONN", "associato a ${now.bssid} (${now.wifiInfo?.rssi} dBm, ${now.wifiInfo?.frequency} MHz)")
                }
            }

            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                _net.update { (it ?: WifiNetState(network, forced = true)).copy(lp = lp) }
            }

            override fun onUnavailable() {
                AppLog.i("CONN", "non disponibile (onUnavailable)")
                callback = null
                _net.value = null
                _state.value = ConnState.Failed(
                    "Connessione non riuscita: AP fuori portata, credenziali o certificato errati, " +
                        "richiesta annullata/scaduta (60 s) oppure Wi-Fi spento da \"Disattiva Wi-Fi automaticamente\".",
                )
            }

            override fun onLost(network: Network) {
                AppLog.i("CONN", "persa: $network")
                _net.value = null
                _state.value = ConnState.Lost(target)
            }
        }

        _state.value = ConnState.Connecting(target)
        try {
            cm.requestNetwork(request, cb, 60_000)
            callback = cb
        } catch (e: Exception) {
            AppLog.i("CONN", "requestNetwork rifiutata: ${e.message}")
            _state.value = ConnState.Failed(e.message ?: "Richiesta rifiutata dal sistema")
        }
    }

    /** Chiude la connessione forzata: il telefono torna alla sua rete normale. */
    fun disconnect() {
        if (callback != null) AppLog.i("CONN", "disconnessione richiesta dall'utente")
        release()
        _state.value = ConnState.Idle
    }

    private fun release() {
        callback?.let { runCatching { cm.unregisterNetworkCallback(it) } }
        callback = null
        _net.value = null
    }

    private fun buildSpecifier(req: ConnectRequest): WifiNetworkSpecifier {
        require(WifiUtils.BSSID_REGEX.matches(req.bssid)) { "BSSID non valido (formato aa:bb:cc:dd:ee:ff)" }
        val b = WifiNetworkSpecifier.Builder()
        if (req.ssid.isNotBlank()) b.setSsid(req.ssid)
        b.setBssid(MacAddress.fromString(req.bssid.lowercase()))
        when (req.security) {
            Security.OPEN -> Unit
            Security.OWE -> b.setIsEnhancedOpen(true)
            Security.WPA, Security.WPA2 -> b.setWpa2Passphrase(req.passphrase)
            Security.WPA3 -> b.setWpa3Passphrase(req.passphrase)
            Security.WPA2_ENT -> b.setWpa2EnterpriseConfig(enterpriseConfig(req.enterprise))
            Security.WPA3_ENT -> b.setWpa3EnterpriseStandardModeConfig(enterpriseConfig(req.enterprise))
            Security.WEP -> throw IllegalArgumentException("WEP non è supportato da Android per questa funzione")
        }
        return b.build()
    }

    private fun enterpriseConfig(p: EnterpriseProfile?): WifiEnterpriseConfig {
        requireNotNull(p) { "Manca il profilo Enterprise" }
        val missing = p.missing()
        // Con TTLS/PAP la password viaggia nel tunnel TLS: senza CA e dominio un AP falso potrebbe rubarla.
        require(missing.isEmpty()) { "Mancano: ${missing.joinToString()}" }
        val c = WifiEnterpriseConfig()
        c.eapMethod = if (p.eap == "PEAP") WifiEnterpriseConfig.Eap.PEAP else WifiEnterpriseConfig.Eap.TTLS
        c.phase2Method = when (p.phase2) {
            "MSCHAPV2" -> WifiEnterpriseConfig.Phase2.MSCHAPV2
            "MSCHAP" -> WifiEnterpriseConfig.Phase2.MSCHAP
            "GTC" -> WifiEnterpriseConfig.Phase2.GTC
            else -> WifiEnterpriseConfig.Phase2.PAP
        }
        c.identity = p.identity.trim()
        c.password = p.password
        if (p.anonymousIdentity.isNotBlank()) c.anonymousIdentity = p.anonymousIdentity.trim()
        c.domainSuffixMatch = p.domain.trim()
        c.caCertificates = p.caCertificates().toTypedArray()
        return c
    }
}
