package dev.wifix

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.wifix.data.AppSettings
import dev.wifix.data.SettingsStore
import dev.wifix.net.Diagnostics
import dev.wifix.net.DnsResult
import dev.wifix.net.HttpResult
import dev.wifix.net.PingStats
import dev.wifix.net.Throughput
import dev.wifix.data.EnterpriseProfile
import dev.wifix.data.ProfileStore
import dev.wifix.wifi.ApFilter
import dev.wifix.wifi.ConnState
import dev.wifix.wifi.ConnectRequest
import dev.wifix.wifi.WifiConnector
import dev.wifix.wifi.NetworkTracker
import dev.wifix.wifi.RttRanger
import dev.wifix.wifi.WifiNetState
import dev.wifix.wifi.WifiScanner
import dev.wifix.wifi.WifiUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class TestKind { FULL, PING, DNS_HTTP, SPEED }

data class TestState(
    val running: Boolean = false,
    val phase: String = "",
    val network: String = "",
    val snapshot: String = "",
    val startedAt: Long = 0,
    val pings: List<PingStats> = emptyList(),
    val livePing: List<Double> = emptyList(),
    val dns: DnsResult? = null,
    val http: HttpResult? = null,
    val download: Throughput? = null,
    val upload: Throughput? = null,
    val liveSpeed: List<Double> = emptyList(),
    val liveMbps: Double? = null,
    val errors: List<String> = emptyList(),
) {
    val hasResults: Boolean get() = pings.isNotEmpty() || dns != null || http != null || download != null || upload != null
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val settingsStore = SettingsStore(app)
    private val _settings = MutableStateFlow(settingsStore.load())
    val settings: StateFlow<AppSettings> = _settings

    val scanner = WifiScanner(app, viewModelScope)
    val tracker = NetworkTracker(app)
    val connector = WifiConnector(app)
    val profiles = ProfileStore(app)
    val rtt = RttRanger(app)

    /** Stato della misura RTT per il popup: bssid -> testo risultato (null = in corso). */
    private val _rttResult = MutableStateFlow<Map<String, String?>>(emptyMap())
    val rttResult: StateFlow<Map<String, String?>> = _rttResult

    fun measureRtt(bssid: String) {
        val sr = scanner.raw[bssid.lowercase()]
        if (sr == null) {
            _rttResult.update { it + (bssid to "AP non presente nell'ultima scansione") }
            return
        }
        _rttResult.update { it + (bssid to null) }
        viewModelScope.launch {
            val text = rtt.measure(sr).fold(
                onSuccess = { m ->
                    String.format(Locale.ITALY, "%.2f m ± %.2f m (%d misure, %d dBm)", m.distanceM, m.stdDevM, m.samples, m.rssi)
                },
                onFailure = { it.message ?: "Misura non riuscita" },
            )
            _rttResult.update { it + (bssid to text) }
        }
    }

    private val _filter = MutableStateFlow(settingsStore.loadFilter())
    val filter: StateFlow<ApFilter> = _filter
    fun setFilter(f: ApFilter) {
        _filter.value = f
        settingsStore.saveFilter(f)
    }

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message

    private val _test = MutableStateFlow(TestState())
    val test: StateFlow<TestState> = _test
    private var testJob: Job? = null

    private val _savedProfiles = MutableStateFlow(profiles.all())
    val savedProfiles: StateFlow<List<EnterpriseProfile>> = _savedProfiles

    private var started = false
    private var foreground = false

    private var lastRequest: ConnectRequest? = null
    private var lastAttemptAt = 0L
    private var retried = false
    private var connectJob: Job? = null

    init {
        viewModelScope.launch {
            connector.state.collect { st ->
                // Durante il collegamento niente scansioni nostre: interromperebbero quelle di Android.
                if (st is ConnState.Connecting) scanner.stop()
                else if (foreground && started) scanner.start(_settings.value.scanIntervalSec)

                // Fallimento immediato (es. Android stava ancora staccando la rete precedente):
                // un solo nuovo tentativo dopo una pausa.
                val req = lastRequest
                if (st is ConnState.Failed && req != null && !retried &&
                    System.currentTimeMillis() - lastAttemptAt < 8_000
                ) {
                    retried = true
                    AppLog.i("CONN", "fallimento immediato: nuovo tentativo tra 2,5 s")
                    _message.value = "Primo tentativo fallito, riprovo…"
                    connectJob = viewModelScope.launch {
                        delay(2_500)
                        lastAttemptAt = System.currentTimeMillis()
                        connector.connect(req)
                    }
                }
            }
        }
    }

    fun onPermissionsReady() {
        if (!started) {
            tracker.start()
            started = true
        }
        foreground = true
        if (connector.state.value !is ConnState.Connecting) scanner.start(_settings.value.scanIntervalSec)
    }

    fun onBackground() {
        foreground = false
        scanner.stop()
    }

    fun consumeMessage() {
        _message.value = null
    }

    fun toast(msg: String) {
        _message.value = msg
    }

    // ---------------- Connessione a un BSSID ----------------

    private val _savedPsk = MutableStateFlow(profiles.pskSsids())
    val savedPsk: StateFlow<List<String>> = _savedPsk

    fun connect(req: ConnectRequest, save: Boolean) {
        val p = req.enterprise
        if (save && p != null) {
            profiles.save(p)
            _savedProfiles.value = profiles.all()
        }
        if (save && req.security.needsPassphrase && req.networkName.isNotBlank()) {
            profiles.savePsk(req.networkName, req.passphrase)
            _savedPsk.value = profiles.pskSsids()
        }
        // Già su quell'AP con la connessione classica: Android ignorerebbe la richiesta.
        val system = tracker.primary()
        if (connector.net.value == null && system?.bssid == req.bssid.lowercase()) {
            AppLog.i("CONN", "già collegato a ${req.bssid} con la connessione classica: richiesta non inviata")
            _message.value = "Sei già collegato a ${req.bssid} con la connessione classica: " +
                "per i test usa la scheda Test (Connessione classica)."
            return
        }
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            if (connector.hasActiveRequest) {
                // Lascia ad Android il tempo di chiudere la richiesta precedente.
                connector.disconnect()
                delay(2_500)
            }
            lastRequest = req
            retried = false
            lastAttemptAt = System.currentTimeMillis()
            connector.connect(req)
            watchForSavedNetworkConflict(req)
        }
    }

    /**
     * Se SSID+sicurezza coincidono con una rete salvata nelle Impostazioni, Android riusa quella
     * (senza BSSID bloccato) e la richiesta dell'app resta appesa. Lo rileviamo e lo spieghiamo.
     */
    private fun watchForSavedNetworkConflict(req: ConnectRequest) {
        viewModelScope.launch {
            delay(20_000)
            val sys = tracker.primary()
            if (connector.state.value is ConnState.Connecting && lastRequest == req &&
                sys != null && sys.ssid == req.networkName && sys.bssid != req.bssid.lowercase()
            ) {
                AppLog.i("CONN", "conflitto con rete salvata: sistema su ${sys.bssid}, richiesto ${req.bssid} (soloBSSID=${req.ssid.isBlank()})")
                _message.value = if (req.ssid.isNotBlank()) {
                    "\"${req.networkName}\" sembra salvata nelle Impostazioni: Android usa quella e resta su ${sys.bssid}. " +
                        "Riprova attivando \"Rete salvata nelle Impostazioni\" nel dialogo."
                } else {
                    "Anche con il solo BSSID Android resta su ${sys.bssid}. Se l'AP lo consente scegli un'altra " +
                        "sicurezza (es. WPA2 invece di WPA3), altrimenti dimentica temporaneamente la rete."
                }
            }
        }
    }

    fun savedPassphrase(ssid: String): String = profiles.findPsk(ssid) ?: ""

    /**
     * La rete è salvata nelle Impostazioni? Android non lo dice alle app normali, quindi:
     * risposta già data dall'utente, altrimenti "sì" se il telefono è collegato a quella rete adesso.
     */
    fun guessSavedInSystem(ssid: String): Boolean =
        profiles.savedInSystem(ssid) ?: tracker.networks.value.values.any { !it.forced && it.ssid == ssid }

    fun rememberSavedInSystem(ssid: String, saved: Boolean) {
        if (ssid.isNotBlank()) profiles.setSavedInSystem(ssid, saved)
    }

    fun deletePsk(ssid: String) {
        profiles.deletePsk(ssid)
        _savedPsk.value = profiles.pskSsids()
    }

    fun disconnect() {
        connectJob?.cancel()
        lastRequest = null
        connector.disconnect()
    }

    fun deleteProfile(ssid: String) {
        profiles.delete(ssid)
        _savedProfiles.value = profiles.all()
    }

    // ---------------- Impostazioni ----------------

    fun updateSettings(s: AppSettings) {
        val intervalChanged = s.scanIntervalSec != _settings.value.scanIntervalSec
        _settings.value = s
        settingsStore.save(s)
        if (intervalChanged) {
            scanner.stop(); scanner.start(s.scanIntervalSec)
        }
    }

    fun wipeAll() {
        connector.disconnect()
        profiles.clear()
        _savedProfiles.value = emptyList()
        _savedPsk.value = emptyList()
        settingsStore.clear()
        _settings.value = AppSettings()
        _filter.value = ApFilter()
        tracker.clearLog()
        _test.value = TestState()
        _message.value = "Dati dell'app cancellati"
    }

    // ---------------- Test di connettività ----------------

    /** true = test sulla connessione classica del sistema anche se c'è un AP forzato. */
    private val _preferSystem = MutableStateFlow(false)
    val preferSystem: StateFlow<Boolean> = _preferSystem
    fun setPreferSystem(v: Boolean) { _preferSystem.value = v }

    /**
     * Rete su cui girano i test: la connessione classica di sistema (es. eduroam)
     * oppure l'AP scelto, se attivo e non hai chiesto il sistema.
     */
    fun testNetwork(): WifiNetState? {
        val forced = connector.net.value
        val system = tracker.networks.value.values.filter { it.network != forced?.network }
            .let { l -> l.firstOrNull { it.hasInternet } ?: l.firstOrNull() }
        return if (_preferSystem.value) system ?: forced else forced ?: system
    }

    fun cancelTest() {
        testJob?.cancel()
    }

    fun runTest(kind: TestKind) {
        if (testJob?.isActive == true) return
        val net = testNetwork()
        if (net == null) {
            _message.value = "Nessuna rete Wi-Fi connessa"
            return
        }
        val s = _settings.value
        testJob = viewModelScope.launch {
            AppLog.i("TEST", "avvio $kind su ${net.label}")
            _test.value = TestState(
                running = true,
                network = net.label,
                snapshot = snapshotOf(net),
                startedAt = System.currentTimeMillis(),
            )
            try {
                if (kind == TestKind.FULL || kind == TestKind.PING) runPings(net, s)
                if (kind == TestKind.FULL || kind == TestKind.DNS_HTTP) {
                    phase("DNS ${s.dnsHost}")
                    val d = Diagnostics.dns(net.network, s.dnsHost)
                    _test.update { it.copy(dns = d) }
                    phase("Latenza HTTP")
                    val h = Diagnostics.http(net.network, s.latencyUrl)
                    _test.update { it.copy(http = h) }
                }
                if (kind == TestKind.FULL || kind == TestKind.SPEED) {
                    phase("Download (${s.speedHost})")
                    _test.update { it.copy(liveSpeed = emptyList()) }
                    val dl = Diagnostics.download(net.network, s.downloadUrl, s.speedSeconds, s.streams, ::onSpeed)
                    _test.update { it.copy(download = dl, liveMbps = null) }
                    phase("Upload (${s.speedHost})")
                    _test.update { it.copy(liveSpeed = emptyList()) }
                    val ul = Diagnostics.upload(net.network, s.uploadUrl, s.speedSeconds, s.streams, ::onSpeed)
                    _test.update { it.copy(upload = ul, liveMbps = null) }
                }
            } catch (e: CancellationException) {
                _test.update { it.copy(errors = it.errors + "Test interrotto") }
                throw e
            } catch (e: Exception) {
                AppLog.i("TEST", "errore: ${e.javaClass.simpleName}: ${e.message}")
                _test.update { it.copy(errors = it.errors + (e.message ?: e.javaClass.simpleName)) }
            } finally {
                AppLog.i("TEST", "fine $kind")
                _test.update { it.copy(running = false, phase = "", liveMbps = null) }
            }
        }
    }

    private fun phase(p: String) = _test.update { it.copy(phase = p) }

    private fun onSpeed(mbps: Double) {
        _test.update { it.copy(liveMbps = mbps, liveSpeed = (it.liveSpeed + mbps).takeLast(80)) }
    }

    private suspend fun runPings(net: WifiNetState, s: AppSettings) {
        val targets = s.pingTargets.split(',', ';', ' ').map { it.trim() }.filter { it.isNotEmpty() }
        for (t in targets) {
            val host = if (t.equals("gateway", true)) net.gateway ?: continue else t
            phase("Ping $t")
            _test.update { it.copy(livePing = emptyList()) }
            val onRtt: (Double?) -> Unit = { rtt ->
                if (rtt != null) _test.update { it.copy(livePing = (it.livePing + rtt).takeLast(100)) }
            }
            val stats = try {
                val addr = Diagnostics.resolve(net.network, host)
                val ip = addr.hostAddress ?: host
                val icmp = if (s.useIcmp && tracker.isDefaultNetwork(net.network)) {
                    runCatching { Diagnostics.icmpPing(t, ip, s.pingCount, onRtt) }.getOrNull()
                } else null
                if (icmp != null && (icmp.received > 0 || icmp.sent > 0)) icmp
                else Diagnostics.tcpPing(net.network, t, addr, if (t.equals("gateway", true)) 80 else 443, s.pingCount, onRtt)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                PingStats(t, host, "-", 0, emptyList(), e.message ?: e.javaClass.simpleName)
            }
            _test.update { it.copy(pings = it.pings + stats) }
        }
    }

    private fun snapshotOf(net: WifiNetState): String {
        val i = net.wifiInfo
        return buildString {
            append("SSID: ").append(net.ssid.ifBlank { "?" }).append('\n')
            append("BSSID: ").append(net.bssid.ifBlank { "?" }).append('\n')
            if (i != null) {
                append("RSSI: ${i.rssi} dBm · ${i.frequency} MHz (ch ${WifiUtils.channelOf(i.frequency)})\n")
                append("Link: TX ${i.txLinkSpeedMbps} / RX ${i.rxLinkSpeedMbps} Mbps · ${WifiUtils.standardOf(i.wifiStandard)}\n")
            }
            append("IP: ").append(net.ipv4.joinToString()).append(" · GW: ").append(net.gateway ?: "?")
        }
    }

    fun report(): String {
        val t = _test.value
        val df = SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale.ITALY)
        fun f(d: Double?) = d?.let { String.format(Locale.ITALY, "%.1f", it) } ?: "-"
        return buildString {
            append("WiFix – report ").append(df.format(Date(t.startedAt))).append("\n\n")
            append(t.snapshot).append("\n\n")
            t.pings.forEach { p ->
                append("Ping ${p.target} (${p.address}, ${p.method}): ")
                if (p.error != null) append("errore: ${p.error}\n")
                else append("min/med/max ${f(p.min)}/${f(p.avg)}/${f(p.max)} ms · jitter ${f(p.jitter)} ms · perdita ${f(p.lossPct)}% (${p.received}/${p.sent})\n")
            }
            t.dns?.let { append("DNS ${it.host}: prima ${f(it.firstMs)} ms, migliore ${f(it.bestMs)} ms ${it.error ?: ""}\n") }
            t.http?.let { append("HTTP: prima ${f(it.firstMs)} ms, mediana ${f(it.medianMs)} ms (codice ${it.code ?: "-"}) ${it.error ?: ""}\n") }
            t.download?.let { append("Download: ${f(it.mbps)} Mbps (picco ${f(it.peakMbps)}) · ${it.bytes / 1_000_000} MB\n") }
            t.upload?.let { append("Upload: ${f(it.mbps)} Mbps (picco ${f(it.peakMbps)}) · ${it.bytes / 1_000_000} MB\n") }
            t.errors.forEach { append("! ").append(it).append('\n') }
        }
    }

    override fun onCleared() {
        connector.disconnect()
        scanner.stop()
        tracker.stop()
        super.onCleared()
    }
}
