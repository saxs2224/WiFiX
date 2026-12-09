@file:OptIn(ExperimentalLayoutApi::class)

package dev.wifix.ui

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppViewModel
import dev.wifix.wifi.AccessPoint
import dev.wifix.wifi.ApFilter
import dev.wifix.wifi.WifiUtils

enum class SortBy(val label: String) { SIGNAL("Segnale"), SSID("SSID"), CHANNEL("Canale") }

@Composable
fun NetworksScreen(vm: AppViewModel) {
    val aps by vm.scanner.results.collectAsStateWithLifecycle()
    val accepted by vm.scanner.lastScanAccepted.collectAsStateWithLifecycle()
    val networks by vm.tracker.networks.collectAsStateWithLifecycle()
    val forced by vm.connector.net.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()

    var sort by rememberSaveable { mutableStateOf(SortBy.SIGNAL) }
    var details by remember { mutableStateOf<AccessPoint?>(null) }
    var connectTo by remember { mutableStateOf<AccessPoint?>(null) }
    var manual by remember { mutableStateOf(false) }

    val connected = networks.values.mapNotNull { it.bssid.ifBlank { null } }.toSet()
    val all = aps.distinctBy { it.bssid + it.frequency }
    val shown = all.filter { filter.matches(it) }.let { l ->
        when (sort) {
            SortBy.SIGNAL -> l.sortedByDescending { it.rssi }
            SortBy.SSID -> l.sortedWith(compareBy<AccessPoint> { it.ssid.lowercase() }.thenByDescending { it.rssi })
            SortBy.CHANNEL -> l.sortedWith(compareBy<AccessPoint> { it.frequency }.thenByDescending { it.rssi })
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SortBy.entries.forEach { s ->
                        FilterChip(selected = sort == s, onClick = { sort = s }, label = { Text("↓ ${s.label}") })
                    }
                }
                OutlinedButton(onClick = { manual = true }, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text("Connetti a un BSSID scritto a mano")
                }
                Text(
                    if (filter.active) "${shown.size} di ${all.size} AP (filtro attivo)" else "${all.size} AP visibili",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (accepted == false) {
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Warning, null, tint = MaterialTheme.colorScheme.tertiary)
                        Spacer(Modifier.width(6.dp))
                        Text(
                            "Android sta limitando le scansioni. Opzioni sviluppatore → disattiva \"Limitazione scansione Wi-Fi\".",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        items(shown, key = { it.bssid + it.frequency }) { ap ->
            ApRow(
                ap = ap,
                isConnected = ap.bssid in connected,
                isForced = forced?.bssid == ap.bssid,
                onClick = { details = ap },
            )
        }
    }

    details?.let { ap ->
        ApDetailsDialog(
            vm = vm,
            ap = ap,
            onDismiss = { details = null },
            onConnect = { details = null; connectTo = ap },
            onOnlyThis = { vm.setFilter(ApFilter(query = ap.ssid.ifBlank { ap.bssid }, exact = true)); details = null },
        )
    }
    connectTo?.let { ap -> ApConnectDialog(vm, ap) { connectTo = null } }
    if (manual) ApConnectDialog(vm, null) { manual = false }
}

@Composable
private fun ApRow(ap: AccessPoint, isConnected: Boolean, isForced: Boolean, onClick: () -> Unit) {
    val colors = if (isConnected) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
    else CardDefaults.cardColors()
    Card(
        colors = colors,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clickable(onClick = onClick),
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            SignalBars(ap.rssi)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        ap.displaySsid,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isForced) Icon(Icons.Filled.Link, "AP scelto", Modifier.padding(start = 4.dp))
                    if (isConnected) {
                        Text(
                            "  connesso",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Text(ap.bssid, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium)
                Text(
                    "ch ${ap.channel} · ${ap.band.label} · ${ap.widthMhz} MHz · ${ap.standard} · ${ap.security.label}" +
                        " · ${WifiUtils.formatDistance(ap.estDistanceM)}" + if (ap.rttCapable) " · RTT" else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                "${ap.rssi}\ndBm",
                style = MaterialTheme.typography.titleMedium,
                color = rssiColor(ap.rssi),
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
