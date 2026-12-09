@file:OptIn(ExperimentalLayoutApi::class)

package dev.wifix.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import dev.wifix.data.CertUtils
import dev.wifix.data.EapConfigParser
import dev.wifix.data.EnterpriseProfile
import dev.wifix.wifi.AccessPoint
import dev.wifix.wifi.ConnectRequest
import dev.wifix.wifi.Security
import dev.wifix.wifi.WifiUtils

@Composable
fun ConnectDialog(
    ap: AccessPoint?,
    initialSsid: String,
    initialBssid: String,
    savedProfile: EnterpriseProfile?,
    savedPassphrase: (String) -> String,
    guessSavedInSystem: (String) -> Boolean,
    onDismiss: () -> Unit,
    onConnect: (ConnectRequest, save: Boolean, savedInSystem: Boolean) -> Unit,
) {
    val ctx = LocalContext.current
    var ssid by remember { mutableStateOf(initialSsid) }
    var bssid by remember { mutableStateOf(initialBssid) }
    var security by remember { mutableStateOf(ap?.security ?: Security.WPA2_ENT) }
    var passphrase by remember { mutableStateOf(savedPassphrase(initialSsid)) }
    var profile by remember {
        mutableStateOf(
            (savedProfile ?: EnterpriseProfile(ssid = initialSsid)).let {
                if (ap?.security == Security.WPA3_ENT) it.copy(wpa3 = true) else it
            },
        )
    }
    var save by remember { mutableStateOf(true) }
    var savedInSystem by remember { mutableStateOf(initialSsid.isNotBlank() && guessSavedInSystem(initialSsid)) }
    var notes by remember { mutableStateOf<List<String>>(emptyList()) }

    fun readUri(uri: android.net.Uri?): ByteArray? =
        uri?.let { u -> runCatching { ctx.contentResolver.openInputStream(u)?.use { it.readBytes() } }.getOrNull() }

    val importEap = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val bytes = readUri(uri) ?: return@rememberLauncherForActivityResult
        notes = try {
            val r = EapConfigParser.parse(bytes, profile)
            profile = r.profile
            if (r.profile.ssid.isNotBlank() && ssid.isBlank()) ssid = r.profile.ssid
            listOf("Profilo importato.") + r.notes
        } catch (e: Exception) {
            listOf("Import non riuscito: ${e.message}")
        }
    }
    val importCa = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val bytes = readUri(uri) ?: return@rememberLauncherForActivityResult
        val certs = CertUtils.parseAny(bytes)
        notes = if (certs.isEmpty()) listOf("Il file non contiene certificati validi.")
        else {
            profile = profile.copy(caDer = certs); listOf("Caricati ${certs.size} certificati CA.")
        }
    }

    val bssidOk = WifiUtils.BSSID_REGEX.matches(bssid.trim())
    val enterprise = security.isEnterprise
    val missing = if (enterprise) profile.missing() else emptyList()
    val passOk = !security.needsPassphrase || passphrase.length in 8..63
    val canConnect = bssidOk && passOk && missing.isEmpty() && security != Security.WEP

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (ap != null) "Connetti a questo AP" else "Connetti a un BSSID") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (ap != null) {
                    InfoRow("Segnale", "${ap.rssi} dBm · ch ${ap.channel} · ${ap.band.label}")
                    InfoRow("Standard", ap.standard)
                    Text(
                        ap.capabilities,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedTextField(
                    value = ssid,
                    onValueChange = { ssid = it; profile = profile.copy(ssid = it) },
                    label = { Text("SSID") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                )
                OutlinedTextField(
                    value = bssid,
                    onValueChange = { bssid = it.trim() },
                    label = { Text("BSSID") },
                    placeholder = { Text("aa:bb:cc:dd:ee:ff") },
                    isError = bssid.isNotEmpty() && !bssidOk,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )

                if (ssid.isNotBlank()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text("Rete salvata nelle Impostazioni", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                if (savedInSystem) "Chiedo ad Android solo il BSSID, così non usa la rete salvata."
                                else "Richiesta normale con nome e BSSID.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = savedInSystem, onCheckedChange = { savedInSystem = it })
                    }
                }

                Text("Sicurezza", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Security.entries.filter { it != Security.WEP }.forEach { sec ->
                        FilterChip(selected = security == sec, onClick = { security = sec }, label = { Text(sec.label) })
                    }
                }

                if (security.needsPassphrase) {
                    SecretField("Password Wi-Fi (8–63 caratteri)", passphrase) { passphrase = it }
                    if (ap != null && ap.capabilities.contains("SAE") && ap.capabilities.contains("PSK")) {
                        Text(
                            "AP in modalità mista WPA2/WPA3: va bene sia WPA2-PSK sia WPA3-SAE.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                if (enterprise) {
                    EnterpriseForm(
                        profile = profile,
                        onChange = { profile = it },
                        onImportEap = { importEap.launch(arrayOf("*/*")) },
                        onImportCa = { importCa.launch(arrayOf("*/*")) },
                    )
                }
                if (enterprise || security.needsPassphrase) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = save, onCheckedChange = { save = it })
                        Text("Ricorda la password (cifrata sul telefono)", style = MaterialTheme.typography.bodySmall)
                    }
                }

                notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary) }
                if (missing.isNotEmpty()) {
                    Text(
                        "Mancano: ${missing.joinToString()}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    "Il telefono si sposta su questo AP solo per WiFix: le altre app restano sulla loro rete " +
                        "(o sui dati mobili) finché non premi Disconnetti. Conferma subito il dialogo di Android: " +
                        "se hai \"Disattiva Wi-Fi automaticamente\" attivo, GrapheneOS potrebbe spegnere il Wi-Fi durante il cambio.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = canConnect,
                onClick = {
                    val p = profile.copy(ssid = ssid, wpa3 = security == Security.WPA3_ENT)
                    val name = ssid.trim()
                    onConnect(
                        ConnectRequest(
                            ssid = if (savedInSystem) "" else name,
                            bssid = bssid.trim().lowercase(),
                            security = security,
                            passphrase = passphrase,
                            enterprise = if (enterprise) p else null,
                            networkName = name,
                        ),
                        save,
                        savedInSystem,
                    )
                },
            ) { Text("Connetti") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Annulla") } },
    )
}

@Composable
private fun EnterpriseForm(
    profile: EnterpriseProfile,
    onChange: (EnterpriseProfile) -> Unit,
    onImportEap: () -> Unit,
    onImportCa: () -> Unit,
) {
    HorizontalDivider(Modifier.padding(vertical = 10.dp))
    Text("802.1X / eduroam", style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = onImportEap) { Text("Importa .eap-config") }
        OutlinedButton(onClick = onImportCa) { Text("Carica certificato CA") }
    }

    Text("Metodo EAP", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("TTLS", "PEAP").forEach { m ->
            FilterChip(selected = profile.eap == m, onClick = { onChange(profile.copy(eap = m)) }, label = { Text(m) })
        }
    }
    Text("Fase 2", style = MaterialTheme.typography.labelLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("PAP", "MSCHAPV2", "MSCHAP", "GTC").forEach { m ->
            FilterChip(selected = profile.phase2 == m, onClick = { onChange(profile.copy(phase2 = m)) }, label = { Text(m) })
        }
    }

    OutlinedTextField(
        value = profile.identity,
        onValueChange = { onChange(profile.copy(identity = it)) },
        label = { Text("Identità (nome.cognome@ateneo.it)") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    SecretField("Password", profile.password) { onChange(profile.copy(password = it)) }
    OutlinedTextField(
        value = profile.anonymousIdentity,
        onValueChange = { onChange(profile.copy(anonymousIdentity = it)) },
        label = { Text("Identità anonima (anonymous@ateneo.it)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    OutlinedTextField(
        value = profile.domain,
        onValueChange = { onChange(profile.copy(domain = it)) },
        label = { Text("Dominio server (radius.ateneo.it)") },
        singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
    Text("Certificato CA", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
    Text(profile.caSummary(), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
}

@Composable
private fun SecretField(label: String, value: String, onChange: (String) -> Unit) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility, if (visible) "Nascondi" else "Mostra")
            }
        },
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
    )
}
