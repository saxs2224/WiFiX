@file:OptIn(ExperimentalMaterial3Api::class)

package dev.wifix

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.LinkOff
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.wifix.ui.ActiveFilterStrip
import dev.wifix.ui.ChannelsScreen
import dev.wifix.ui.FilterDialog
import dev.wifix.ui.ConnectionScreen
import dev.wifix.ui.NetworksScreen
import dev.wifix.ui.SettingsScreen
import dev.wifix.ui.TestScreen
import dev.wifix.ui.AppTheme
import dev.wifix.wifi.ConnState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { AppTheme { App() } }
    }
}

/** label = barra in basso (corta, una riga); title = barra in alto. */
private enum class Tab(val label: String, val title: String, val icon: ImageVector) {
    NETWORKS("Reti", "Reti Wi-Fi", Icons.Filled.Wifi),
    CHANNELS("Canali", "Canali", Icons.Filled.BarChart),
    CONNECTION("Stato", "Connessione", Icons.Filled.Router),
    TEST("Test", "Test di connettività", Icons.Filled.Speed),
    SETTINGS("Opzioni", "Opzioni", Icons.Filled.Settings),
}

private val PERMISSIONS = arrayOf(
    Manifest.permission.ACCESS_FINE_LOCATION,
    Manifest.permission.ACCESS_COARSE_LOCATION,
    Manifest.permission.NEARBY_WIFI_DEVICES,
)

private fun hasPermissions(ctx: Context) =
    PERMISSIONS.all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

@Composable
private fun App(vm: AppViewModel = viewModel()) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasPermissions(ctx)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions(ctx)
    }

    // Avvia/ferma la scansione con il ciclo di vita (niente scansioni in background)
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, granted) {
        val obs = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> if (granted) vm.onPermissionsReady()
                Lifecycle.Event.ON_STOP -> vm.onBackground()
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    if (!granted) {
        PermissionScreen { launcher.launch(PERMISSIONS) }
        return
    }

    var tab by rememberSaveable { mutableStateOf(Tab.NETWORKS) }
    val snackbar = remember { SnackbarHostState() }
    val message by vm.message.collectAsStateWithLifecycle()
    val conn by vm.connector.state.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    var showFilter by remember { mutableStateOf(false) }

    LaunchedEffect(message) {
        message?.let { snackbar.showSnackbar(it); vm.consumeMessage() }
    }
    LaunchedEffect(conn) {
        when (val c = conn) {
            is ConnState.Connected -> snackbar.showSnackbar("Connesso a ${c.target}")
            is ConnState.Failed -> snackbar.showSnackbar(c.reason)
            is ConnState.Lost -> snackbar.showSnackbar("Connessione persa: ${c.target}")
            else -> Unit
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(tab.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                actions = {
                    IconButton(onClick = { showFilter = true }) {
                        BadgedBox(badge = { if (filter.active) Badge() }) {
                            Icon(Icons.Filled.FilterList, "Filtro")
                        }
                    }
                    if (conn is ConnState.Connected || conn is ConnState.Connecting) {
                        IconButton(onClick = vm::disconnect) { Icon(Icons.Filled.LinkOff, "Disconnetti dall'AP scelto") }
                    }
                    if (tab == Tab.NETWORKS || tab == Tab.CHANNELS) {
                        IconButton(onClick = { vm.scanner.scanNow() }) { Icon(Icons.Filled.Refresh, "Scansiona") }
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                Tab.entries.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = { tab = t },
                        icon = { Icon(t.icon, null) },
                        label = { Text(t.label, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip) },
                        alwaysShowLabel = true,
                    )
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        if (showFilter) FilterDialog(vm) { showFilter = false }
        Column(Modifier.padding(padding).fillMaxSize()) {
            ActiveFilterStrip(vm) { showFilter = true }
            StatusBanners()
            Box(Modifier.weight(1f)) {
                when (tab) {
                    Tab.NETWORKS -> NetworksScreen(vm)
                    Tab.CHANNELS -> ChannelsScreen(vm)
                    Tab.CONNECTION -> ConnectionScreen(vm)
                    Tab.TEST -> TestScreen(vm)
                    Tab.SETTINGS -> SettingsScreen(vm)
                }
            }
        }
    }
}

/** Avvisi se Wi-Fi o Posizione sono spenti (Android non restituisce scansioni/BSSID senza). */
@Composable
private fun StatusBanners() {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }
    val locOn = remember(tick) { ctx.getSystemService(LocationManager::class.java).isLocationEnabled }
    val wifiOn = remember(tick) { ctx.getSystemService(WifiManager::class.java).isWifiEnabled }

    if (!wifiOn) Banner("Il Wi-Fi è spento.", "Attiva") { ctx.startActivity(Intent(Settings.Panel.ACTION_WIFI)) }
    if (!locOn) Banner(
        "La Posizione è spenta: Android non mostra le reti né il BSSID senza. L'app non usa il GPS.",
        "Attiva",
    ) { ctx.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
}

@Composable
private fun Banner(text: String, action: String, onClick: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        Column(Modifier.padding(12.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = onClick, modifier = Modifier.align(Alignment.End)) { Text(action) }
        }
    }
}

@Composable
private fun PermissionScreen(onRequest: () -> Unit) {
    Scaffold { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().padding(32.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Filled.NetworkCheck, null, Modifier.padding(8.dp))
            Text("WiFix", style = MaterialTheme.typography.headlineMedium)
            Text(
                "Per vedere gli access point e il loro BSSID Android richiede i permessi \"Dispositivi nelle vicinanze\" " +
                    "e \"Posizione precisa\". L'app non legge mai la tua posizione e non invia dati a nessuno.",
                textAlign = TextAlign.Center,
            )
            Button(onClick = onRequest) { Text("Concedi permessi") }
        }
    }
}
