@file:OptIn(ExperimentalLayoutApi::class)

package dev.wifix.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.style.TextOverflow
import dev.wifix.wifi.SecGroup
import dev.wifix.wifi.WifiUtils
import kotlin.math.roundToInt
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppViewModel
import dev.wifix.wifi.AccessPoint
import dev.wifix.wifi.ApFilter
import dev.wifix.wifi.Band

/** Pannello del filtro globale (vale per lista reti e grafico canali). */
@Composable
fun FilterDialog(vm: AppViewModel, onDismiss: () -> Unit) {
    val current by vm.filter.collectAsStateWithLifecycle()
    var f by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Filtro") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    value = f.query,
                    onValueChange = { f = f.copy(query = it) },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (f.query.isNotEmpty()) {
                            IconButton(onClick = { f = f.copy(query = "") }) { Icon(Icons.Filled.Clear, "Pulisci") }
                        }
                    },
                    label = { Text("Nome rete o BSSID") },
                    placeholder = { Text("eduroam, 60:38:e0…") },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = f.exact, onCheckedChange = { f = f.copy(exact = it) })
                    Text("Corrispondenza esatta (solo quel nome o quel BSSID)", style = MaterialTheme.typography.bodySmall)
                }

                Text("Bande", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(Band.B24, Band.B5, Band.B6).forEach { b ->
                        FilterChip(
                            selected = b in f.bands,
                            onClick = { f = f.copy(bands = if (b in f.bands) f.bands - b else f.bands + b) },
                            label = { Text(b.label) },
                        )
                    }
                }

                Text("Sicurezza", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecGroup.entries.forEach { g ->
                        FilterChip(
                            selected = g in f.security,
                            onClick = { f = f.copy(security = if (g in f.security) f.security - g else f.security + g) },
                            label = { Text(g.label) },
                        )
                    }
                }

                Text(
                    "Segnale minimo: " + if (f.minRssi <= -100) "nessuno" else "${f.minRssi} dBm",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(top = 8.dp),
                )
                Slider(
                    value = f.minRssi.toFloat(),
                    onValueChange = { f = f.copy(minRssi = it.roundToInt()) },
                    valueRange = -100f..-30f,
                    steps = 13,
                )
                Text(
                    "Nessuna banda o sicurezza selezionata = tutte. Il filtro vale per Reti e Canali e resta salvato.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = { TextButton(onClick = { vm.setFilter(f); onDismiss() }) { Text("Applica") } },
        dismissButton = {
            Row {
                TextButton(onClick = { vm.setFilter(ApFilter()); onDismiss() }) { Text("Azzera") }
                TextButton(onClick = onDismiss) { Text("Annulla") }
            }
        },
    )
}

/** Striscia sotto la barra in alto quando il filtro è attivo. */
@Composable
fun ActiveFilterStrip(vm: AppViewModel, onEdit: () -> Unit) {
    val f by vm.filter.collectAsStateWithLifecycle()
    if (!f.active) return
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onEdit),
    ) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.FilterList, null)
            Text(
                "Filtro: ${f.summary()}",
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            IconButton(onClick = { vm.setFilter(ApFilter()) }) { Icon(Icons.Filled.Clear, "Togli filtro") }
        }
    }
}

/** Popup con i dettagli di un AP (dalla lista o toccando il grafico). */
@Composable
fun ApDetailsDialog(vm: AppViewModel, ap: AccessPoint, onDismiss: () -> Unit, onConnect: () -> Unit, onOnlyThis: () -> Unit) {
    val rttResults by vm.rttResult.collectAsStateWithLifecycle()
    val hasRtt = rttResults.containsKey(ap.bssid)
    val rttText = rttResults[ap.bssid]
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(ap.displaySsid) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                SelectionContainer {
                    Column {
                        InfoRow("BSSID", ap.bssid)
                        InfoRow("Segnale", "${ap.rssi} dBm")
                        InfoRow("Distanza stimata", WifiUtils.formatDistance(ap.estDistanceM))
                        if (hasRtt) InfoRow("Distanza RTT", rttText ?: "misura in corso…")
                        InfoRow("Canale", "${ap.channel} · ${ap.band.label}")
                        InfoRow("Frequenza", "${ap.frequency} MHz")
                        InfoRow("Centro / larghezza", "${ap.centerFrequency} / ${ap.widthMhz} MHz")
                        InfoRow("Standard", ap.standard)
                        InfoRow("Sicurezza", ap.security.label)
                        InfoRow("Visto", "${ap.ageMs / 1000} s fa")
                        if (ap.locallyAdministered) InfoRow("MAC", "locale/virtuale")
                        Text(
                            ap.capabilities,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
                Text(
                    "La distanza stimata viene dal segnale (modello in spazio libero): muri e corpi la falsano molto.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp),
                )
                if (ap.rttCapable && vm.rtt.supported) {
                    TextButton(
                        onClick = { vm.measureRtt(ap.bssid) },
                        enabled = !(hasRtt && rttText == null),
                    ) { Text("Misura distanza precisa (RTT)") }
                }
                TextButton(onClick = onOnlyThis) { Text("Mostra solo questa rete") }
            }
        },
        confirmButton = { TextButton(onClick = onConnect, enabled = ap.ssid.isNotBlank()) { Text("Connetti a questo AP") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Chiudi") } },
    )
}

/** Dialogo di connessione già collegato al ViewModel. ap == null -> BSSID scritto a mano. */
@Composable
fun ApConnectDialog(vm: AppViewModel, ap: AccessPoint?, onDone: () -> Unit) {
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle()
    val ssid = ap?.ssid ?: "eduroam"
    ConnectDialog(
        ap = ap,
        initialSsid = ssid,
        initialBssid = ap?.bssid ?: "",
        savedProfile = profiles.firstOrNull { it.ssid == ssid },
        savedPassphrase = vm::savedPassphrase,
        guessSavedInSystem = vm::guessSavedInSystem,
        onDismiss = onDone,
        onConnect = { req, save, inSystem ->
            vm.rememberSavedInSystem(req.networkName, inSystem)
            vm.connect(req, save)
            onDone()
        },
    )
}
