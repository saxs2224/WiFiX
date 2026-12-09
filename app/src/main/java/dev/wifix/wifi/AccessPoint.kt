package dev.wifix.wifi

import android.net.wifi.ScanResult
import android.os.SystemClock

enum class Band(val label: String) { B24("2.4 GHz"), B5("5 GHz"), B6("6 GHz"), OTHER("?") }

enum class Security(val label: String) {
    OPEN("Aperta"),
    OWE("OWE (Enhanced Open)"),
    WEP("WEP"),
    WPA("WPA-PSK"),
    WPA2("WPA2-PSK"),
    WPA3("WPA3-SAE"),
    WPA2_ENT("WPA2-Enterprise"),
    WPA3_ENT("WPA3-Enterprise");

    val isEnterprise: Boolean get() = this == WPA2_ENT || this == WPA3_ENT
    val needsPassphrase: Boolean get() = this == WPA || this == WPA2 || this == WPA3
}

data class AccessPoint(
    val ssid: String,
    val bssid: String,
    val rssi: Int,
    val frequency: Int,
    val centerFrequency: Int,
    val widthMhz: Int,
    val channel: Int,
    val band: Band,
    val security: Security,
    val capabilities: String,
    val standard: String,
    val ageMs: Long,
    val locallyAdministered: Boolean,
    /** L'AP risponde a Wi-Fi RTT (802.11mc/az): distanza misurabile con precisione. */
    val rttCapable: Boolean = false,
) {
    val displaySsid: String get() = ssid.ifBlank { "<nascosta>" }

    /** Distanza stimata (m) dal segnale con il modello di propagazione in spazio libero. */
    val estDistanceM: Double get() = WifiUtils.estimateDistance(frequency, rssi)
}

object WifiUtils {

    fun channelOf(freq: Int): Int = when {
        freq == 2484 -> 14
        freq in 2412..2472 -> (freq - 2407) / 5
        freq in 4900..5900 -> (freq - 5000) / 5
        freq in 5925..7125 -> (freq - 5950) / 5
        else -> -1
    }

    fun bandOf(freq: Int): Band = when {
        freq in 2400..2500 -> Band.B24
        freq in 4900..5900 -> Band.B5
        freq in 5925..7125 -> Band.B6
        else -> Band.OTHER
    }

    fun widthOf(cw: Int): Int = when (cw) {
        ScanResult.CHANNEL_WIDTH_20MHZ -> 20
        ScanResult.CHANNEL_WIDTH_40MHZ -> 40
        ScanResult.CHANNEL_WIDTH_80MHZ -> 80
        ScanResult.CHANNEL_WIDTH_160MHZ -> 160
        ScanResult.CHANNEL_WIDTH_80MHZ_PLUS_MHZ -> 160
        ScanResult.CHANNEL_WIDTH_320MHZ -> 320
        else -> 20
    }

    fun standardOf(std: Int): String = when (std) {
        ScanResult.WIFI_STANDARD_LEGACY -> "a/b/g"
        ScanResult.WIFI_STANDARD_11N -> "Wi-Fi 4 (n)"
        ScanResult.WIFI_STANDARD_11AC -> "Wi-Fi 5 (ac)"
        ScanResult.WIFI_STANDARD_11AX -> "Wi-Fi 6/6E (ax)"
        ScanResult.WIFI_STANDARD_11AD -> "WiGig (ad)"
        ScanResult.WIFI_STANDARD_11BE -> "Wi-Fi 7 (be)"
        else -> "?"
    }

    /** Interpreta la stringa capabilities, es. "[RSN-EAP/SHA1-CCMP][ESS]". */
    fun securityOf(capabilities: String): Security {
        val c = capabilities.uppercase()
        return when {
            c.contains("EAP") -> {
                val wpa3 = c.contains("SUITE_B") || c.contains("SUITE-B") ||
                    (c.contains("SHA256") && !c.contains("SHA1"))
                if (wpa3) Security.WPA3_ENT else Security.WPA2_ENT
            }
            c.contains("SAE") && !c.contains("PSK") -> Security.WPA3
            c.contains("PSK") -> if (c.contains("RSN") || c.contains("WPA2")) Security.WPA2 else Security.WPA
            c.contains("OWE") -> Security.OWE
            c.contains("WEP") -> Security.WEP
            else -> Security.OPEN
        }
    }

    fun isLocallyAdministered(bssid: String): Boolean {
        val first = bssid.take(2).toIntOrNull(16) ?: return false
        return first and 0x02 != 0
    }

    /** -55 o meglio = 4 tacche, ... */
    fun level(rssi: Int): Int = when {
        rssi >= -55 -> 4
        rssi >= -67 -> 3
        rssi >= -75 -> 2
        rssi >= -85 -> 1
        else -> 0
    }

    /** Free-space path loss: d = 10^((27.55 - 20·log10(f MHz) + |RSSI|) / 20). */
    fun estimateDistance(freqMhz: Int, rssi: Int): Double =
        Math.pow(10.0, (27.55 - 20 * Math.log10(freqMhz.toDouble()) + Math.abs(rssi)) / 20.0)

    fun formatDistance(m: Double): String = when {
        m < 10 -> String.format(java.util.Locale.ITALY, "~%.1f m", m)
        m < 1000 -> String.format(java.util.Locale.ITALY, "~%.0f m", m)
        else -> "> 1 km"
    }

    val BSSID_REGEX = Regex("^([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}$")

    @Suppress("DEPRECATION")
    fun fromScanResult(sr: ScanResult): AccessPoint {
        val width = widthOf(sr.channelWidth)
        val center = if (width > 20 && sr.centerFreq0 > 0) sr.centerFreq0 else sr.frequency
        val nowUs = SystemClock.elapsedRealtimeNanos() / 1000
        val bssid = (sr.BSSID ?: "").lowercase()
        return AccessPoint(
            ssid = sr.SSID ?: "",
            bssid = bssid,
            rssi = sr.level,
            frequency = sr.frequency,
            centerFrequency = center,
            widthMhz = width,
            channel = channelOf(sr.frequency),
            band = bandOf(sr.frequency),
            security = securityOf(sr.capabilities ?: ""),
            capabilities = sr.capabilities ?: "",
            standard = standardOf(sr.wifiStandard),
            ageMs = ((nowUs - sr.timestamp) / 1000).coerceAtLeast(0),
            locallyAdministered = isLocallyAdministered(bssid),
            rttCapable = sr.is80211mcResponder ||
                (android.os.Build.VERSION.SDK_INT >= 35 && sr.is80211azNtbResponder),
        )
    }

    /** "\"eduroam\"" -> "eduroam"; "<unknown ssid>" -> "" */
    fun cleanSsid(raw: String?): String {
        if (raw == null || raw == "<unknown ssid>") return ""
        return raw.removeSurrounding("\"")
    }
}

/** Gruppi di sicurezza per il filtro. */
enum class SecGroup(val label: String) {
    OPEN("Aperte/OWE"), PERSONAL("Personal (WPA/WPA2/WPA3)"), ENTERPRISE("Enterprise (802.1X)"), WEP("WEP");

    companion object {
        fun of(s: Security): SecGroup = when (s) {
            Security.OPEN, Security.OWE -> OPEN
            Security.WEP -> WEP
            Security.WPA, Security.WPA2, Security.WPA3 -> PERSONAL
            Security.WPA2_ENT, Security.WPA3_ENT -> ENTERPRISE
        }
    }
}

/** Filtro globale: vale per lista reti e grafico canali. */
data class ApFilter(
    val query: String = "",
    val exact: Boolean = false,
    val bands: Set<Band> = emptySet(),        // vuoto = tutte
    val security: Set<SecGroup> = emptySet(), // vuoto = tutte
    val minRssi: Int = -100,
) {
    val active: Boolean
        get() = query.isNotBlank() || bands.isNotEmpty() || security.isNotEmpty() || minRssi > -100

    fun matches(ap: AccessPoint): Boolean {
        if (bands.isNotEmpty() && ap.band !in bands) return false
        if (security.isNotEmpty() && SecGroup.of(ap.security) !in security) return false
        if (ap.rssi < minRssi) return false
        val q = query.trim()
        if (q.isEmpty()) return true
        return if (exact) {
            ap.ssid.equals(q, ignoreCase = true) || ap.bssid.equals(q, ignoreCase = true)
        } else {
            val bare = q.replace(":", "").replace("-", "")
            ap.ssid.contains(q, ignoreCase = true) ||
                (bare.isNotEmpty() && ap.bssid.replace(":", "").contains(bare, ignoreCase = true))
        }
    }

    /** Descrizione breve per la striscia "Filtro: …". */
    fun summary(): String = buildList {
        if (query.isNotBlank()) add(if (exact) "= \"${query.trim()}\"" else "\"${query.trim()}\"")
        if (bands.isNotEmpty()) add(bands.sortedBy { it.ordinal }.joinToString("/") { it.label })
        if (security.isNotEmpty()) add(security.sortedBy { it.ordinal }.joinToString("/") { it.label.substringBefore(" ") })
        if (minRssi > -100) add("≥ $minRssi dBm")
    }.joinToString(" · ")
}
