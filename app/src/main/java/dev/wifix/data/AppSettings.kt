package dev.wifix.data

import android.content.Context

data class AppSettings(
    val downloadUrl: String = CF_DOWN,
    val uploadUrl: String = CF_UP,
    val latencyUrl: String = CF_LAT,
    val pingTargets: String = "gateway, 1.1.1.1, 9.9.9.9",
    val pingCount: Int = 20,
    val dnsHost: String = "example.com",
    val speedSeconds: Int = 10,
    val streams: Int = 4,
    val scanIntervalSec: Int = 10,
    val useIcmp: Boolean = true,
) {
    val speedHost: String get() = runCatching { java.net.URI(downloadUrl).host }.getOrNull() ?: "?"

    companion object {
        const val CF_DOWN = "https://speed.cloudflare.com/__down?bytes=50000000"
        const val CF_UP = "https://speed.cloudflare.com/__up"
        const val CF_LAT = "https://speed.cloudflare.com/__down?bytes=0"

        /** Server LibreSpeed (self-hosted, es. sulla LAN dell'università). */
        fun libreSpeed(s: AppSettings, base: String): AppSettings {
            val b = base.trim().trimEnd('/')
            return s.copy(
                downloadUrl = "$b/backend/garbage.php?ckSize=100",
                uploadUrl = "$b/backend/empty.php",
                latencyUrl = "$b/backend/empty.php",
            )
        }

        fun cloudflare(s: AppSettings) = s.copy(downloadUrl = CF_DOWN, uploadUrl = CF_UP, latencyUrl = CF_LAT)
    }
}

class SettingsStore(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun load(): AppSettings {
        val d = AppSettings()
        return AppSettings(
            downloadUrl = p.getString("down", d.downloadUrl) ?: d.downloadUrl,
            uploadUrl = p.getString("up", d.uploadUrl) ?: d.uploadUrl,
            latencyUrl = p.getString("lat", d.latencyUrl) ?: d.latencyUrl,
            pingTargets = p.getString("targets", d.pingTargets) ?: d.pingTargets,
            pingCount = p.getInt("pingCount", d.pingCount),
            dnsHost = p.getString("dns", d.dnsHost) ?: d.dnsHost,
            speedSeconds = p.getInt("speedSec", d.speedSeconds),
            streams = p.getInt("streams", d.streams),
            scanIntervalSec = p.getInt("scanInt", d.scanIntervalSec),
            useIcmp = p.getBoolean("icmp", d.useIcmp),
        )
    }

    fun save(s: AppSettings) {
        p.edit()
            .putString("down", s.downloadUrl)
            .putString("up", s.uploadUrl)
            .putString("lat", s.latencyUrl)
            .putString("targets", s.pingTargets)
            .putInt("pingCount", s.pingCount)
            .putString("dns", s.dnsHost)
            .putInt("speedSec", s.speedSeconds)
            .putInt("streams", s.streams)
            .putInt("scanInt", s.scanIntervalSec)
            .putBoolean("icmp", s.useIcmp)
            .apply()
    }

    fun loadFilter(): dev.wifix.wifi.ApFilter = dev.wifix.wifi.ApFilter(
        query = p.getString("f_query", "") ?: "",
        exact = p.getBoolean("f_exact", false),
        bands = (p.getStringSet("f_bands", emptySet()) ?: emptySet())
            .mapNotNull { n -> dev.wifix.wifi.Band.entries.firstOrNull { it.name == n } }.toSet(),
        security = (p.getStringSet("f_sec", emptySet()) ?: emptySet())
            .mapNotNull { n -> dev.wifix.wifi.SecGroup.entries.firstOrNull { it.name == n } }.toSet(),
        minRssi = p.getInt("f_min", -100),
    )

    fun saveFilter(f: dev.wifix.wifi.ApFilter) {
        p.edit()
            .putString("f_query", f.query)
            .putBoolean("f_exact", f.exact)
            .putStringSet("f_bands", f.bands.map { it.name }.toSet())
            .putStringSet("f_sec", f.security.map { it.name }.toSet())
            .putInt("f_min", f.minRssi)
            .apply()
    }

    fun clear() = p.edit().clear().apply()
}
