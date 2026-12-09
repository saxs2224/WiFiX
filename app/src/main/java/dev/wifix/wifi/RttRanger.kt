package dev.wifix.wifi

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.ScanResult
import android.net.wifi.rtt.RangingRequest
import android.net.wifi.rtt.RangingResult
import android.net.wifi.rtt.RangingResultCallback
import android.net.wifi.rtt.WifiRttManager
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

data class RttMeasure(val distanceM: Double, val stdDevM: Double, val rssi: Int, val samples: Int)

/** Misura di distanza con Wi-Fi RTT (802.11mc/az): API pubblica AOSP, tutto in locale. */
class RttRanger(private val context: Context) {

    private val rtt: WifiRttManager? =
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_RTT))
            context.getSystemService(WifiRttManager::class.java) else null

    val supported: Boolean get() = rtt != null

    /** Ripete la misura [rounds] volte e fa la media dei risultati validi. */
    suspend fun measure(sr: ScanResult, rounds: Int = 5): Result<RttMeasure> = runCatching {
        val mgr = rtt ?: error("Wi-Fi RTT non supportato da questo telefono")
        check(mgr.isAvailable) { "Wi-Fi RTT non disponibile ora (Wi-Fi e Posizione devono essere attivi)" }
        val ok = mutableListOf<RangingResult>()
        repeat(rounds) {
            val r = withTimeoutOrNull(5_000) { once(mgr, sr) }
            if (r != null && r.status == RangingResult.STATUS_SUCCESS) ok += r
        }
        check(ok.isNotEmpty()) { "Nessuna risposta RTT valida dall'AP" }
        RttMeasure(
            distanceM = ok.map { it.distanceMm }.average() / 1000.0,
            stdDevM = ok.map { it.distanceStdDevMm }.average() / 1000.0,
            rssi = ok.map { it.rssi }.average().toInt(),
            samples = ok.size,
        )
    }

    @SuppressLint("MissingPermission")
    private suspend fun once(mgr: WifiRttManager, sr: ScanResult): RangingResult? =
        suspendCancellableCoroutine { cont ->
            val req = RangingRequest.Builder().addAccessPoint(sr).build()
            mgr.startRanging(req, context.mainExecutor, object : RangingResultCallback() {
                override fun onRangingResults(results: MutableList<RangingResult>) {
                    if (cont.isActive) cont.resume(results.firstOrNull())
                }

                override fun onRangingFailure(code: Int) {
                    if (cont.isActive) cont.resume(null)
                }
            })
        }
}
