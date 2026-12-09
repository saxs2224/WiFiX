@file:OptIn(ExperimentalLayoutApi::class)

package dev.wifix.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppViewModel
import dev.wifix.TestKind
import dev.wifix.net.Throughput

@Composable
fun TestScreen(vm: AppViewModel) {
    val t by vm.test.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val networks by vm.tracker.networks.collectAsStateWithLifecycle()
    val forced by vm.connector.net.collectAsStateWithLifecycle()
    val preferSystem by vm.preferSystem.collectAsStateWithLifecycle()
    val ctx = LocalContext.current
    val system = networks.values.filter { it.network != forced?.network }
        .let { l -> l.firstOrNull { it.hasInternet } ?: l.firstOrNull() }
    val target = if (preferSystem) system ?: forced else forced ?: system

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        item {
            SectionCard("Rete in test") {
                if (forced != null && system != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !preferSystem,
                            onClick = { vm.setPreferSystem(false) },
                            label = { Text("AP scelto") },
                            enabled = !t.running,
                        )
                        FilterChip(
                            selected = preferSystem,
                            onClick = { vm.setPreferSystem(true) },
                            label = { Text("Connessione classica") },
                            enabled = !t.running,
                        )
                    }
                } else {
                    Text(
                        if (forced != null) "AP scelto (connessione di prova)" else "Connessione classica del sistema",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                Text(target?.label ?: "Nessuna rete Wi-Fi connessa", fontFamily = FontFamily.Monospace)
                target?.wifiInfo?.let { Text("${it.rssi} dBm · ${it.frequency} MHz", style = MaterialTheme.typography.bodySmall) }
                Text(
                    "Ping: ${s.pingTargets} · Speed test: ${s.speedHost}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                if (t.running) {
                    Button(onClick = vm::cancelTest, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Filled.Stop, null); Spacer(Modifier.width(8.dp)); Text("Ferma")
                    }
                    Text(t.phase, modifier = Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                } else {
                    Button(
                        onClick = { vm.runTest(TestKind.FULL) },
                        enabled = target != null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Icon(Icons.Filled.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Test completo") }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { vm.runTest(TestKind.PING) }, enabled = target != null) { Text("Ping / jitter") }
                        FilledTonalButton(onClick = { vm.runTest(TestKind.DNS_HTTP) }, enabled = target != null) { Text("DNS / HTTP") }
                        FilledTonalButton(onClick = { vm.runTest(TestKind.SPEED) }, enabled = target != null) { Text("Velocità") }
                    }
                }
            }
        }

        if (t.running && t.liveMbps != null) {
            item {
                SectionCard("In corso") {
                    Text("${fmt(t.liveMbps)} Mbps", style = MaterialTheme.typography.displaySmall)
                    Sparkline(t.liveSpeed, minY = 0.0)
                }
            }
        } else if (t.running && t.livePing.isNotEmpty()) {
            item {
                SectionCard("In corso") {
                    Text("${fmt(t.livePing.last())} ms", style = MaterialTheme.typography.displaySmall)
                    Sparkline(t.livePing, minY = 0.0)
                }
            }
        }

        if (t.pings.isNotEmpty()) {
            item {
                SectionCard("Latenza") {
                    t.pings.forEach { p ->
                        Text("${p.target}  (${p.address}, ${p.method})", style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(top = 6.dp))
                        if (p.error != null) {
                            Text(p.error, color = MaterialTheme.colorScheme.error)
                        } else {
                            InfoRow("min / medio / max", "${fmt(p.min)} / ${fmt(p.avg)} / ${fmt(p.max)} ms")
                            InfoRow("jitter", "${fmt(p.jitter)} ms")
                            InfoRow("perdita", "${fmt(p.lossPct)} % (${p.received}/${p.sent})")
                        }
                    }
                }
            }
        }

        if (t.dns != null || t.http != null) {
            item {
                SectionCard("DNS e HTTP") {
                    t.dns?.let { d ->
                        if (d.error != null) Text("DNS: ${d.error}", color = MaterialTheme.colorScheme.error)
                        else {
                            InfoRow("DNS ${d.host} (prima / migliore)", "${fmt(d.firstMs)} / ${fmt(d.bestMs)} ms")
                            d.addresses.take(3).forEach { InfoRow("", it) }
                        }
                    }
                    t.http?.let { h ->
                        InfoRow("HTTP primo (DNS+TCP+TLS)", "${fmt(h.firstMs)} ms")
                        InfoRow("HTTP mediana (connessione riusata)", "${fmt(h.medianMs)} ms")
                        InfoRow("Codice risposta", "${h.code ?: "–"}")
                        h.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    }
                }
            }
        }

        if (t.download != null || t.upload != null) {
            item {
                SectionCard("Velocità") {
                    t.download?.let { SpeedBlock("Download", it) }
                    t.upload?.let { SpeedBlock("Upload", it) }
                }
            }
        }

        if (t.errors.isNotEmpty()) {
            item {
                SectionCard("Messaggi") { t.errors.forEach { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        }

        if (t.hasResults && !t.running) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(onClick = {
                        val cm = ctx.getSystemService(ClipboardManager::class.java)
                        cm.setPrimaryClip(ClipData.newPlainText("WiFix", vm.report()))
                    }) { Icon(Icons.Filled.ContentCopy, null); Spacer(Modifier.width(6.dp)); Text("Copia") }
                    OutlinedButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, vm.report())
                        }
                        ctx.startActivity(Intent.createChooser(send, "Condividi report"))
                    }) { Icon(Icons.Filled.Share, null); Spacer(Modifier.width(6.dp)); Text("Condividi") }
                }
            }
        }
    }
}

@Composable
private fun SpeedBlock(label: String, r: Throughput) {
    Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))
    Text("${fmt(r.mbps)} Mbps", style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
    InfoRow("picco", "${fmt(r.peakMbps)} Mbps")
    InfoRow("dati / durata", "${r.bytes / 1_000_000} MB / ${fmt(r.seconds)} s")
    if (r.errors > 0) InfoRow("errori di rete", "${r.errors}")
    Sparkline(r.samples, minY = 0.0)
}
