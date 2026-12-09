package dev.wifix.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.wifix.AppLog
import dev.wifix.AppViewModel
import dev.wifix.data.AppSettings

@Composable
fun SettingsScreen(vm: AppViewModel) {
    val saved by vm.settings.collectAsStateWithLifecycle()
    val profiles by vm.savedProfiles.collectAsStateWithLifecycle()
    val psk by vm.savedPsk.collectAsStateWithLifecycle()
    var s by remember(saved) { mutableStateOf(saved) }
    var libreBase by remember { mutableStateOf("") }
    var confirmWipe by remember { mutableStateOf(false) }
    val ctx = LocalContext.current

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {

        SectionCard("Profili 802.1X salvati") {
            if (profiles.isEmpty()) {
                Text(
                    "Nessuno. Si creano dal dialogo \"Connetti\" toccando un AP eduroam.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            profiles.forEach { p ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.weight(1f)) {
                        Text(p.ssid, style = MaterialTheme.typography.titleSmall)
                        Text(
                            "${p.eap}/${p.phase2} · ${p.identity}\n${p.domain}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    TextButton(onClick = { vm.deleteProfile(p.ssid) }) { Text("Elimina") }
                }
            }
        }

        SectionCard("Password reti Personal salvate") {
            if (psk.isEmpty()) Text("Nessuna.", style = MaterialTheme.typography.bodySmall)
            psk.forEach { ssid ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(ssid, modifier = Modifier.weight(1f))
                    TextButton(onClick = { vm.deletePsk(ssid) }) { Text("Elimina") }
                }
            }
        }

        SectionCard("Speed test") {
            Text(
                "Il server vede il tuo IP solo quando avvii un test. Per la massima privacy usa un server LibreSpeed tuo o dell'ateneo (anche in LAN).",
                style = MaterialTheme.typography.bodySmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
                OutlinedButton(onClick = { s = AppSettings.cloudflare(s) }) { Text("Cloudflare") }
                OutlinedButton(
                    onClick = { if (libreBase.isNotBlank()) s = AppSettings.libreSpeed(s, libreBase) },
                    enabled = libreBase.isNotBlank(),
                ) { Text("LibreSpeed") }
            }
            Field("URL base LibreSpeed (es. http://10.0.0.5)", libreBase) { libreBase = it }
            Field("URL download", s.downloadUrl) { s = s.copy(downloadUrl = it) }
            Field("URL upload (POST)", s.uploadUrl) { s = s.copy(uploadUrl = it) }
            Field("URL latenza HTTP", s.latencyUrl) { s = s.copy(latencyUrl = it) }
            NumField("Durata per fase (s)", s.speedSeconds) { s = s.copy(speedSeconds = it.coerceIn(3, 60)) }
            NumField("Flussi paralleli", s.streams) { s = s.copy(streams = it.coerceIn(1, 16)) }
        }

        SectionCard("Ping e DNS") {
            Field("Destinazioni (\"gateway\" = router)", s.pingTargets) { s = s.copy(pingTargets = it) }
            NumField("Pacchetti per destinazione", s.pingCount) { s = s.copy(pingCount = it.coerceIn(3, 200)) }
            Field("Host per test DNS", s.dnsHost) { s = s.copy(dnsHost = it) }
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text("Usa ICMP (altrimenti TCP)", modifier = Modifier.weight(1f))
                Switch(checked = s.useIcmp, onCheckedChange = { s = s.copy(useIcmp = it) })
            }
        }

        SectionCard("Scansione") {
            NumField("Intervallo scansione (s)", s.scanIntervalSec) { s = s.copy(scanIntervalSec = it.coerceIn(2, 300)) }
            TextButton(onClick = {
                runCatching { ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)) }
            }) { Text("Apri Opzioni sviluppatore (limitazione scansione)") }
        }

        Button(
            onClick = { vm.updateSettings(s); vm.toast("Impostazioni salvate") },
            enabled = s != saved,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) { Text("Salva impostazioni") }

        SectionCard("Registro diagnostico (versione di test)") {
            var preview by remember { mutableStateOf(AppLog.text().lines().takeLast(25).joinToString("\n")) }
            Text(
                "Annota connessioni, esiti dei test ed eventuali crash dell'app. Nessuna password. " +
                    "Resta sul telefono finché non lo condividi tu.",
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                preview.ifBlank { "(vuoto)" },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                modifier = Modifier.padding(vertical = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    ctx.getSystemService(ClipboardManager::class.java)
                        .setPrimaryClip(ClipData.newPlainText("WiFix log", AppLog.text()))
                    vm.toast("Registro copiato")
                }) { Text("Copia") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "WiFix – registro diagnostico")
                        putExtra(Intent.EXTRA_TEXT, AppLog.text())
                    }
                    ctx.startActivity(Intent.createChooser(send, "Condividi registro"))
                }) { Text("Condividi") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(onClick = {
                    preview = AppLog.text().lines().takeLast(25).joinToString("\n")
                }) { Text("Aggiorna") }
                TextButton(onClick = { AppLog.clear(); preview = "" }) { Text("Svuota") }
            }
        }

        SectionCard("Informazioni") {
            InfoRow("Versione", AppLog.version)
            InfoRow("Android", "${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            InfoRow("Dispositivo", android.os.Build.MODEL)
        }

        SectionCard("Privacy") {
            Text(
                "• Nessuna telemetria, statistica, pubblicità o crash report.\n" +
                    "• Nessuna libreria Google Play Services/Firebase: solo AndroidX open source.\n" +
                    "• La rete viene usata solo per i test che avvii tu, verso i server indicati sopra.\n" +
                    "• Le password dei profili sono cifrate con una chiave del Keystore hardware e non escono mai dal telefono.\n" +
                    "• Dati salvati solo in locale; backup cloud e trasferimento disattivati.\n" +
                    "• Il permesso Posizione è imposto da Android per leggere BSSID e scansioni: l'app non usa GPS.",
                style = MaterialTheme.typography.bodySmall,
            )
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            OutlinedButton(onClick = { confirmWipe = true }) { Text("Cancella tutti i dati dell'app") }
        }
    }

    if (confirmWipe) {
        AlertDialog(
            onDismissRequest = { confirmWipe = false },
            title = { Text("Cancellare i dati?") },
            text = { Text("Profili salvati (con le password), impostazioni, registro roaming e risultati verranno eliminati.") },
            confirmButton = { TextButton(onClick = { confirmWipe = false; vm.wipeAll() }) { Text("Cancella") } },
            dismissButton = { TextButton(onClick = { confirmWipe = false }) { Text("Annulla") } },
        )
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}

@Composable
private fun NumField(label: String, value: Int, onChange: (Int) -> Unit) {
    var text by remember(value) { mutableStateOf(value.toString()) }
    OutlinedTextField(
        value = text,
        onValueChange = { v ->
            text = v.filter { it.isDigit() }.take(4)
            text.toIntOrNull()?.let(onChange)
        },
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
    )
}
