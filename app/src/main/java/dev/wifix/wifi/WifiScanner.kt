package dev.wifix.wifi

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Scansione Wi-Fi con API standard AOSP (WifiManager).
 * Nota: Android limita a 4 scansioni ogni 2 minuti in primo piano, a meno che
 * in Opzioni sviluppatore non disattivi "Limitazione scansione Wi-Fi".
 */
class WifiScanner(private val context: Context, private val scope: CoroutineScope) {

    private val wifi = context.getSystemService(WifiManager::class.java)

    private val _results = MutableStateFlow<List<AccessPoint>>(emptyList())
    val results: StateFlow<List<AccessPoint>> = _results

    /** false = Android ha rifiutato la scansione (throttling). */
    private val _lastScanAccepted = MutableStateFlow<Boolean?>(null)
    val lastScanAccepted: StateFlow<Boolean?> = _lastScanAccepted

    private val _lastUpdate = MutableStateFlow(0L)
    val lastUpdate: StateFlow<Long> = _lastUpdate

    /** Ultimi ScanResult grezzi per BSSID (servono a Wi-Fi RTT). */
    @Volatile var raw: Map<String, android.net.wifi.ScanResult> = emptyMap()
        private set

    private var job: Job? = null
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) = refresh()
    }

    val isWifiEnabled: Boolean get() = wifi.isWifiEnabled

    fun start(intervalSec: Int) {
        if (job != null) return
        if (!registered) {
            context.registerReceiver(
                receiver,
                IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION),
                Context.RECEIVER_NOT_EXPORTED,
            )
            registered = true
        }
        job = scope.launch {
            while (isActive) {
                scanNow()
                delay(intervalSec.coerceAtLeast(2) * 1000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        if (registered) {
            runCatching { context.unregisterReceiver(receiver) }
            registered = false
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun scanNow() {
        val accepted = try { wifi.startScan() } catch (ignored: SecurityException) { false }
        _lastScanAccepted.value = accepted
        refresh()
    }

    @SuppressLint("MissingPermission")
    fun refresh() {
        val list = try { wifi.scanResults ?: emptyList() } catch (ignored: SecurityException) { emptyList() }
        @Suppress("DEPRECATION")
        raw = list.associateBy { (it.BSSID ?: "").lowercase() }
        _results.value = list.map(WifiUtils::fromScanResult)
        _lastUpdate.value = System.currentTimeMillis()
    }
}
