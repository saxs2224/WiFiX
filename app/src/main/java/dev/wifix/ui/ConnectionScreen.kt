package dev.wifix.ui

import android.net.wifi.WifiInfo
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppViewModel
import dev.wifix.wifi.ConnState
import dev.wifix.wifi.WifiNetState
import dev.wifix.wifi.WifiUtils
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ConnectionScreen(vm: AppViewModel) {
    val networks by vm.tracker.networks.collectAsStateWithLifecycle()
    val roam by vm.tracker.roamLog.collectAsStateWithLifecycle()
    val rssi by vm.tracker.rssiHistory.collectAsStateWithLifecycle()
    val state by vm.connector.state.collectAsStateWithLifecycle()
    val forced by vm.connector.net.collectAsStateWithLifecycle()
    val tf = SimpleDateFormat("HH:mm:ss", Locale.ITALY)

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(vertical = 8.dp)) {
        if (state !is ConnState.Idle) {
            item {
                val (title, detail) = when (val st = state) {
                    is ConnState.Connecting -> "Connessione in corso…" to st.target
                    is ConnState.Connected -> "Connesso all'AP scelto" to st.target
                    is ConnState.Failed -> "Connessione non riuscita" to st.reason
                    is ConnState.Lost -> "Connessione persa" to st.target
                    ConnState.Idle -> "" to ""
                }
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = if (state is ConnState.Failed) MaterialTheme.colorScheme.errorContainer
                        else MaterialTheme.colorScheme.tertiaryContainer,
                    ),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Column(Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.Lock, null)
                            Spacer(Modifier.width(12.dp))
                            Text(title, style = MaterialTheme.typography.titleMedium)
                        }
                        Text(
                            detail,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.End) {
                            Button(onClick = vm::disconnect) {
                                Icon(Icons.Filled.LinkOff, null)
                                Spacer(Modifier.width(6.dp))
                                Text(if (state is ConnState.Connected || state is ConnState.Connecting) "Disconnetti" else "Chiudi")
                            }
                        }
                    }
                }
            }
        }
        forced?.let { f -> item { NetworkCard(f) } }

        if (networks.isEmpty() && forced == null) {
            item {
                SectionCard("Wi-Fi") { Text("Nessuna rete Wi-Fi connessa.") }
            }
        }

        items(networks.values.filter { it.network != forced?.network }.sortedByDescending { it.hasInternet }, key = { it.network.toString() }) { n ->
            NetworkCard(n)
        }

        if (rssi.size > 1) {
            item {
                SectionCard("Segnale (ultimi ${rssi.size} campioni)") {
                    Sparkline(rssi.map { it.toDouble() }, color = rssiColor(rssi.last()))
                    InfoRow("Attuale / min / max", "${rssi.last()} / ${rssi.min()} / ${rssi.max()} dBm")
                }
            }
        }

        item {
            SectionCard("Registro roaming (cambi di AP)") {
                if (roam.isEmpty()) Text("Nessun evento ancora.", style = MaterialTheme.typography.bodySmall)
                roam.take(50).forEach { e ->
                    val what = when {
                        e.to == null -> "disconnesso da ${e.from ?: "?"}"
                        e.from == null -> "→ ${e.to}"
                        else -> "${e.from} → ${e.to}"
                    }
                    val extra = if (e.freq != null) " · ch ${WifiUtils.channelOf(e.freq)} · ${e.rssi} dBm" else ""
                    Text(
                        "${tf.format(Date(e.time))}  ${e.ssid}  $what$extra",
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 2.dp),
                    )
                }
                if (roam.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = vm.tracker::clearLog) { Text("Svuota") }
                    }
                }
            }
        }
    }
}

@Composable
private fun NetworkCard(n: WifiNetState) {
    val i = n.wifiInfo
    SectionCard(
        when {
            n.forced -> "AP scelto (connessione di prova)"
            n.hasInternet -> "Wi-Fi di sistema"
            else -> "Wi-Fi (senza Internet)"
        },
    ) {
        InfoRow("SSID", n.ssid.ifBlank { "?" })
        InfoRow("BSSID", n.bssid.ifBlank { "? (serve il permesso posizione)" })
        if (i != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 6.dp)) {
                SignalBars(i.rssi)
                Spacer(Modifier.width(12.dp))
                Text("${i.rssi} dBm", style = MaterialTheme.typography.headlineMedium, color = rssiColor(i.rssi))
            }
            InfoRow("Canale", "${WifiUtils.channelOf(i.frequency)} · ${WifiUtils.bandOf(i.frequency).label}")
            InfoRow("Frequenza", "${i.frequency} MHz")
            InfoRow("Standard", WifiUtils.standardOf(i.wifiStandard))
            InfoRow("Link TX / RX", "${i.txLinkSpeedMbps} / ${i.rxLinkSpeedMbps} Mbps")
            InfoRow("Max TX / RX", "${i.maxSupportedTxLinkSpeedMbps} / ${i.maxSupportedRxLinkSpeedMbps} Mbps")
            InfoRow("Distanza stimata", WifiUtils.formatDistance(WifiUtils.estimateDistance(i.frequency, i.rssi)))
            InfoRow("Sicurezza", securityName(i.currentSecurityType))
        }
        InfoRow("Internet verificato", if (n.validated) "sì" else "no")
        n.ipv4.forEach { InfoRow("IPv4", it) }
        n.ipv6.take(3).forEach { InfoRow("IPv6", it) }
        InfoRow("Gateway", n.gateway ?: "–")
        n.dns.forEach { InfoRow("DNS", it) }
        n.lp?.privateDnsServerName?.let { InfoRow("DNS privato", it) }
        n.lp?.let { InfoRow("Interfaccia", "${it.interfaceName ?: "?"} · MTU ${it.mtu}") }
    }
}

private fun securityName(t: Int): String = when (t) {
    WifiInfo.SECURITY_TYPE_OPEN -> "Aperta"
    WifiInfo.SECURITY_TYPE_WEP -> "WEP"
    WifiInfo.SECURITY_TYPE_PSK -> "WPA2-PSK"
    WifiInfo.SECURITY_TYPE_SAE -> "WPA3-SAE"
    WifiInfo.SECURITY_TYPE_OWE -> "OWE"
    WifiInfo.SECURITY_TYPE_EAP -> "WPA2-Enterprise"
    WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE -> "WPA3-Enterprise"
    WifiInfo.SECURITY_TYPE_EAP_WPA3_ENTERPRISE_192_BIT -> "WPA3-Enterprise 192-bit"
    WifiInfo.SECURITY_TYPE_PASSPOINT_R1_R2 -> "Passpoint R1/R2"
    WifiInfo.SECURITY_TYPE_PASSPOINT_R3 -> "Passpoint R3"
    else -> "Sconosciuta ($t)"
}
