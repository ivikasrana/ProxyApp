package com.vik.proxyapp.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vik.proxyapp.Prefs
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ShareMode
import com.vik.proxyapp.server.ProxyServerService
import com.vik.proxyapp.server.ServerState
import com.vik.proxyapp.server.ServerStatus

@Composable
fun ServerScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val status by ServerState.status.collectAsState()
    var httpPort by remember { mutableStateOf(prefs.httpPort.toString()) }
    var socksPort by remember { mutableStateOf(prefs.socksPort.toString()) }
    var mode by remember { mutableStateOf(prefs.shareMode) }
    var requirePairing by remember { mutableStateOf(prefs.requirePairing) }
    var useCellular by remember { mutableStateOf(prefs.useCellular) }
    var localHotspot by remember { mutableStateOf(prefs.localHotspot) }
    var formError by remember { mutableStateOf<String?>(null) }

    // Notifications (foreground service) and, on Android 17+, local network access - asked together.
    val startLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        ProxyServerService.start(context)
    }
    val hotspotPermission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.NEARBY_WIFI_DEVICES else Manifest.permission.ACCESS_FINE_LOCATION
    val hotspotLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        localHotspot = granted
        prefs.localHotspot = granted
    }

    fun start() {
        val http = parsePort(httpPort)
        val socks = parsePort(socksPort)
        formError = when {
            http == null -> "Enter a valid HTTP port"
            socks == null -> "Enter a valid SOCKS5 port"
            socks == http -> "Ports must be different"
            else -> null
        }
        if (formError != null || http == null || socks == null) return
        prefs.httpPort = http
        prefs.socksPort = socks
        prefs.shareMode = mode
        prefs.requirePairing = requirePairing
        prefs.useCellular = useCellular
        prefs.localHotspot = localHotspot
        val missing = buildList {
            if (Build.VERSION.SDK_INT >= 33 && !granted(context, Manifest.permission.POST_NOTIFICATIONS)) {
                add(Manifest.permission.POST_NOTIFICATIONS)
            }
            if (!LocalNetwork.granted(context)) add(LocalNetwork.PERMISSION)
        }
        if (missing.isNotEmpty()) startLauncher.launch(missing.toTypedArray()) else ProxyServerService.start(context)
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LocalNetworkCard()
        BatteryCard()
        if (status.running) {
            Button(onClick = { ProxyServerService.stop(context) }, Modifier.fillMaxWidth()) { Text("Stop sharing") }
            RunningInfo(status)
        } else {
            Button(onClick = ::start, Modifier.fillMaxWidth()) { Text("Start sharing") }
            (formError ?: status.error)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            InfoCard("Mode for paired phones") {
                ShareMode.entries.forEach { option ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = mode == option, onClick = { mode = option }).padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = mode == option, onClick = { mode = option })
                        Text(modeLabel(option))
                    }
                }
            }
            InfoCard("Settings") {
                SwitchRow("Only paired devices", requirePairing) { requirePairing = it }
                SwitchRow("Always use mobile data", useCellular) { useCellular = it }
                SwitchRow("Create own Wi-Fi (if hotspot is blocked)", localHotspot) { on ->
                    if (on && !granted(context, hotspotPermission)) {
                        hotspotLauncher.launch(hotspotPermission)
                    } else {
                        localHotspot = on
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PortField("HTTP port", httpPort, true, Modifier.weight(1f)) { httpPort = it }
                    PortField("SOCKS5 port", socksPort, true, Modifier.weight(1f)) { socksPort = it }
                }
            }
        }
        OutlinedButton(onClick = { openHotspotSettings(context) }, Modifier.fillMaxWidth()) { Text("Open hotspot settings") }
        InfoCard("How to connect") {
            Text(
                "1. Turn on the hotspot (or \"Create own Wi-Fi\") and start sharing.\n" +
                    "2. Join this Wi-Fi on the other device.\n" +
                    "3. Phone with ProxyApp: open \"Use internet\", tap Find server or scan the pairing code, then Connect.\n" +
                    "4. Other devices: Wi-Fi settings > Proxy > Manual, enter the address and HTTP port shown above.",
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/** Without this exemption Doze and OEM battery managers stop the server once the screen locks. */
@Composable
private fun BatteryCard() {
    val context = LocalContext.current
    var unrestricted by remember { mutableStateOf(isUnrestricted(context)) }
    LifecycleResumeEffect(Unit) {
        unrestricted = isUnrestricted(context)
        onPauseOrDispose { }
    }
    if (unrestricted) return
    InfoCard("Keep sharing when the screen is locked") {
        Text(
            "Battery optimization is on for ProxyApp, so the phone may stop the server when it locks. " +
                "Allow it to run unrestricted. On Xiaomi, Samsung, Oppo or Vivo also set Battery to \"No restrictions\" in App info.",
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { requestUnrestricted(context) }) { Text("Allow") }
            OutlinedButton(onClick = { openAppInfo(context) }) { Text("App info") }
        }
    }
}

private fun isUnrestricted(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

@android.annotation.SuppressLint("BatteryLife")
private fun requestUnrestricted(context: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        openAppInfo(context)
    }
}

private fun openAppInfo(context: Context) {
    try {
        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")))
    } catch (_: ActivityNotFoundException) {
    }
}

@Composable
private fun RunningInfo(status: ServerStatus) {
    val first = status.addresses.firstOrNull()
    if (first != null) {
        InfoCard("Pair a phone") {
            val pair = PairInfo(first.ip, status.httpPort, status.socksPort, status.mode, status.pairKey)
            Text(
                "Scan with ProxyApp on the other phone · ${modeLabel(status.mode)}",
                Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                QrImage(pair.toUri(), 200.dp)
            }
        }
    }
    InfoCard("Proxy address") {
        if (status.addresses.isEmpty()) {
            Text("Waiting for hotspot Wi-Fi…", Modifier.padding(top = 6.dp), color = MaterialTheme.colorScheme.error)
        }
        status.addresses.forEach { address ->
            InfoRow("HTTP (${address.iface})", "${address.ip}:${status.httpPort}")
            InfoRow("SOCKS5 (${address.iface})", "${address.ip}:${status.socksPort}")
        }
        status.pairKey?.let {
            InfoRow("Username", PairInfo.PAIR_USER)
            InfoRow("Password", it)
        }
    }
    status.hotspot?.let { hotspot ->
        InfoCard("Wi-Fi to join") {
            InfoRow("Name", hotspot.ssid)
            InfoRow("Password", hotspot.password)
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
                QrImage(wifiQr(hotspot.ssid, hotspot.password), 200.dp)
            }
        }
    }
    status.hotspotError?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    InfoCard("Traffic") {
        InfoRow("Upstream", if (status.cellular) "Mobile data" else "Default network")
        InfoRow("Devices", status.clients.size.toString())
        status.clients.forEach { InfoRow("", it) }
        InfoRow("Open connections", status.active.toString())
        InfoRow("Total connections", status.total.toString())
        InfoRow("Sent", formatBytes(status.up))
        InfoRow("Received", formatBytes(status.down))
    }
}

@Composable
private fun SwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(value = checked, onValueChange = onChange).padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = null)
    }
}

private fun granted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

private fun openHotspotSettings(context: Context) {
    val tether = Intent().setComponent(ComponentName("com.android.settings", "com.android.settings.TetherSettings"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(tether)
    } catch (_: ActivityNotFoundException) {
        context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: SecurityException) {
        context.startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
