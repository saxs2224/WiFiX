package dev.wifix.net

import android.net.Network
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PingStats(
    val target: String,
    val address: String,
    val method: String,
    val sent: Int,
    val rtts: List<Double>,
    val error: String? = null,
) {
    val received: Int get() = rtts.size
    val lossPct: Double get() = if (sent == 0) 100.0 else (sent - received) * 100.0 / sent
    val min: Double? get() = rtts.minOrNull()
    val max: Double? get() = rtts.maxOrNull()
    val avg: Double? get() = if (rtts.isEmpty()) null else rtts.average()
    /** Jitter = media delle differenze assolute tra RTT consecutivi (stile RFC 3550). */
    val jitter: Double?
        get() = if (rtts.size < 2) null else rtts.zipWithNext { a, b -> abs(b - a) }.average()
}

data class DnsResult(val host: String, val firstMs: Double, val bestMs: Double, val addresses: List<String>, val error: String? = null)

data class HttpResult(val url: String, val firstMs: Double?, val medianMs: Double?, val code: Int?, val error: String? = null)

data class Throughput(
    val mbps: Double,
    val peakMbps: Double,
    val bytes: Long,
    val seconds: Double,
    val samples: List<Double>,
    val errors: Int,
)

/**
 * Tutte le misure usano esplicitamente la [Network] scelta (forzata o di sistema),
 * così il traffico non scappa sulla rete mobile. Nessuna libreria esterna.
 */
object Diagnostics {

    private const val UA = "WiFix"

    suspend fun resolve(network: Network, host: String): InetAddress = withContext(Dispatchers.IO) {
        network.getAllByName(host).let { all -> all.firstOrNull { it is java.net.Inet4Address } ?: all.first() }
    }

    /** ICMP con /system/bin/ping (funziona senza root). Passa solo dalla rete di default del sistema. */
    suspend fun icmpPing(target: String, address: String, count: Int, onRtt: (Double?) -> Unit): PingStats =
        withContext(Dispatchers.IO) {
            val rtts = mutableListOf<Double>()
            val proc = ProcessBuilder("/system/bin/ping", "-n", "-c", count.toString(), "-i", "0.2", "-W", "2", address)
                .redirectErrorStream(true)
                .start()
            val timeRe = Regex("time[=<]([0-9.]+)")
            var transmitted = count
            val txRe = Regex("(\\d+) packets transmitted")
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        ensureActive()
                        timeRe.find(line)?.let { m ->
                            m.groupValues[1].toDoubleOrNull()?.let { rtts += it; onRtt(it) }
                        }
                        txRe.find(line)?.let { transmitted = it.groupValues[1].toInt() }
                    }
                }
                proc.waitFor()
            } finally {
                proc.destroy()
            }
            PingStats(target, address, "ICMP", transmitted, rtts)
        }

    /**
     * "Ping" TCP: misura il tempo di handshake (SYN -> SYN/ACK o RST).
     * Funziona su qualsiasi Network, anche quella forzata.
     */
    suspend fun tcpPing(network: Network, target: String, address: InetAddress, port: Int, count: Int, onRtt: (Double?) -> Unit): PingStats =
        withContext(Dispatchers.IO) {
            val rtts = mutableListOf<Double>()
            repeat(count) {
                ensureActive()
                val s = Socket()
                try {
                    network.bindSocket(s)
                    val t0 = System.nanoTime()
                    try {
                        s.connect(InetSocketAddress(address, port), 2000)
                        val ms = (System.nanoTime() - t0) / 1e6
                        rtts += ms; onRtt(ms)
                    } catch (e: ConnectException) {
                        // RST = l'host ha risposto (porta chiusa): l'RTT è comunque valido
                        if (e.message?.contains("ECONNREFUSED") == true) {
                            val ms = (System.nanoTime() - t0) / 1e6
                            rtts += ms; onRtt(ms)
                        } else onRtt(null)
                    } catch (ignored: IOException) {
                        onRtt(null)
                    }
                } finally {
                    runCatching { s.close() }
                }
                delay(200)
            }
            PingStats(target, address.hostAddress ?: target, "TCP:$port", count, rtts)
        }

    suspend fun dns(network: Network, host: String): DnsResult = withContext(Dispatchers.IO) {
        try {
            val times = mutableListOf<Double>()
            var addrs: List<String> = emptyList()
            repeat(3) {
                val t0 = System.nanoTime()
                val r = network.getAllByName(host)
                times += (System.nanoTime() - t0) / 1e6
                addrs = r.mapNotNull { it.hostAddress }
            }
            DnsResult(host, times.first(), times.min(), addrs)
        } catch (e: Exception) {
            DnsResult(host, 0.0, 0.0, emptyList(), e.message ?: e.javaClass.simpleName)
        }
    }

    /** Latenza HTTP: tempo fino al primo byte di risposta. La prima include DNS+TCP+TLS. */
    suspend fun http(network: Network, url: String, count: Int = 6): HttpResult = withContext(Dispatchers.IO) {
        val times = mutableListOf<Double>()
        var code: Int? = null
        try {
            repeat(count) {
                ensureActive()
                val c = network.openConnection(URL(url)) as HttpURLConnection
                try {
                    c.connectTimeout = 5000; c.readTimeout = 5000
                    c.useCaches = false
                    c.setRequestProperty("User-Agent", UA)
                    c.setRequestProperty("Cache-Control", "no-cache")
                    val t0 = System.nanoTime()
                    code = c.responseCode
                    times += (System.nanoTime() - t0) / 1e6
                    (if ((code ?: 500) < 400) c.inputStream else c.errorStream)?.use { it.readBytes() }
                } finally {
                    c.disconnect()
                }
            }
            val rest = times.drop(1).sorted()
            HttpResult(url, times.firstOrNull(), rest.getOrNull(rest.size / 2), code)
        } catch (e: Exception) {
            HttpResult(url, times.firstOrNull(), null, code, e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun download(network: Network, url: String, seconds: Int, streams: Int, onMbps: (Double) -> Unit): Throughput =
        transfer(seconds, streams, onMbps) { total, deadline, errors ->
            val buf = ByteArray(64 * 1024)
            while (System.nanoTime() < deadline && errors.get() < 20) {
                val c = network.openConnection(URL(url)) as HttpURLConnection
                try {
                    c.connectTimeout = 5000; c.readTimeout = 5000
                    c.useCaches = false
                    c.setRequestProperty("User-Agent", UA)
                    c.setRequestProperty("Accept-Encoding", "identity")
                    c.inputStream.use { ins ->
                        while (System.nanoTime() < deadline) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            total.addAndGet(n.toLong())
                        }
                    }
                } catch (ignored: IOException) {
                    errors.incrementAndGet(); Thread.sleep(300)
                } finally {
                    c.disconnect()
                }
            }
        }

    suspend fun upload(network: Network, url: String, seconds: Int, streams: Int, onMbps: (Double) -> Unit): Throughput {
        val payload = Random.nextBytes(64 * 1024) // dati casuali: non comprimibili
        val perRequest = 16L * 1024 * 1024
        return transfer(seconds, streams, onMbps) { total, deadline, errors ->
            while (System.nanoTime() < deadline && errors.get() < 20) {
                val c = network.openConnection(URL(url)) as HttpURLConnection
                var complete = false
                try {
                    c.connectTimeout = 5000; c.readTimeout = 8000
                    c.doOutput = true
                    c.requestMethod = "POST"
                    c.useCaches = false
                    c.setRequestProperty("User-Agent", UA)
                    c.setRequestProperty("Content-Type", "application/octet-stream")
                    c.setFixedLengthStreamingMode(perRequest)
                    c.outputStream.use { os ->
                        var sent = 0L
                        while (sent < perRequest && System.nanoTime() < deadline) {
                            val n = minOf(payload.size.toLong(), perRequest - sent).toInt()
                            os.write(payload, 0, n)
                            sent += n
                            total.addAndGet(n.toLong())
                        }
                        complete = sent == perRequest
                    }
                    if (complete) c.inputStream.use { it.readBytes() }
                } catch (ignored: IOException) {
                    // Interrompere a metà la POST alla scadenza genera un'eccezione: è normale
                    if (System.nanoTime() < deadline) { errors.incrementAndGet(); Thread.sleep(300) }
                } finally {
                    c.disconnect()
                }
            }
        }
    }

    /** Esegue N flussi paralleli, campiona ogni 250 ms, scarta il primo 25% (slow start TCP). */
    private suspend fun transfer(
        seconds: Int,
        streams: Int,
        onMbps: (Double) -> Unit,
        worker: (AtomicLong, Long, AtomicInteger) -> Unit,
    ): Throughput = coroutineScope {
        val total = AtomicLong(0)
        val errors = AtomicInteger(0)
        val start = System.nanoTime()
        val deadline = start + seconds * 1_000_000_000L
        val jobs = (1..streams.coerceIn(1, 16)).map {
            launch(Dispatchers.IO) { worker(total, deadline, errors) }
        }
        val samples = mutableListOf<Double>()
        var lastBytes = 0L
        var lastT = start
        while (isActive && jobs.any { it.isActive }) {
            delay(250)
            val now = System.nanoTime()
            val b = total.get()
            val dt = (now - lastT) / 1e9
            if (dt > 0) {
                val mbps = (b - lastBytes) * 8 / dt / 1e6
                samples += mbps
                onMbps(mbps)
            }
            lastBytes = b; lastT = now
        }
        val elapsed = (System.nanoTime() - start) / 1e9
        val stable = samples.drop(samples.size / 4)
        Throughput(
            mbps = if (stable.isNotEmpty()) stable.average() else total.get() * 8 / elapsed / 1e6,
            peakMbps = samples.maxOrNull() ?: 0.0,
            bytes = total.get(),
            seconds = elapsed,
            samples = samples,
            errors = errors.get(),
        )
    }
}
