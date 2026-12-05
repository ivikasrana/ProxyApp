package com.vik.proxyapp.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.vik.proxyapp.Prefs
import com.vik.proxyapp.client.ClientState
import com.vik.proxyapp.client.ClientVpnService
import com.vik.proxyapp.client.Discovery
import com.vik.proxyapp.client.FindResult
import com.vik.proxyapp.client.ProxyTester
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ShareMode
import kotlinx.coroutines.launch

@Composable
fun ClientScreen() {
    val context = LocalContext.current
    val prefs = remember { Prefs(context) }
    val scope = rememberCoroutineScope()
    val status by ClientState.status.collectAsState()
    var pair by remember { mutableStateOf(prefs.paired) }
    var address by remember { mutableStateOf(prefs.lastAddress) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }

    fun save(found: PairInfo) {
        prefs.paired = found
        pair = found
        message = "Paired with ${found.host}"
    }

    fun find() {
        prefs.lastAddress = address
        busy = true
        message = "Looking for the server…"
        scope.launch {
            message = when (val result = Discovery.find(context, address)) {
                is FindResult.Found -> {
                    save(result.pair)
                    "Paired with ${result.pair.host}"
                }
                FindResult.NeedsKey -> "This server only allows paired phones. Scan its QR code."
                is FindResult.Failed -> result.message
            }
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (pair == null) find()
    }

    val cameraLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else message = "Camera permission is needed to scan"
    }
    val vpnLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) ClientVpnService.start(context) else message = "VPN permission is needed"
    }

    if (scanning) {
        QrScanner(
            onResult = { text ->
                scanning = false
                val found = PairInfo.parseUri(text)
                if (found != null) save(found) else message = "This is not a ProxyApp code"
            },
            onClose = { scanning = false },
        )
        return
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        LocalNetworkCard()
        InfoCard("Server") {
            val current = pair
            if (current == null) {
                Text("Not paired", Modifier.padding(top = 6.dp))
            } else {
                InfoRow("Address", current.host)
                InfoRow("Mode", modeLabel(ClientVpnService.modeFor(current)))
                InfoRow("Ports", "HTTP ${current.httpPort} · SOCKS5 ${current.socksPort}")
                if (current.key != null) InfoRow("Pairing key", "saved")
            }
        }

        if (status.running) {
            Button(onClick = { ClientVpnService.stop(context) }, Modifier.fillMaxWidth()) { Text("Disconnect") }
            InfoCard("Connected") {
                InfoRow("Server", status.server)
                InfoRow("Mode", modeLabel(status.mode))
                InfoRow("Sent", formatBytes(status.up))
                InfoRow("Received", formatBytes(status.down))
            }
        } else {
            Button(
                onClick = {
                    message = null
                    val consent = VpnService.prepare(context)
                    if (consent != null) vpnLauncher.launch(consent) else ClientVpnService.start(context)
                },
                enabled = pair != null,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Connect") }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = ::find, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Find server") }
                OutlinedButton(
                    onClick = {
                        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                        if (granted) scanning = true else cameraLauncher.launch(Manifest.permission.CAMERA)
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Scan QR code") }
            }
            OutlinedTextField(
                value = address,
                onValueChange = { address = it.trim() },
                label = { Text("Server address (optional)") },
                placeholder = { Text("Found automatically") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        OutlinedButton(
            onClick = {
                val current = pair ?: return@OutlinedButton
                busy = true
                message = "Testing…"
                scope.launch {
                    message = ProxyTester.test(context, current)
                    busy = false
                }
            },
            enabled = pair != null && !busy,
            modifier = Modifier.fillMaxWidth(),
        ) { Text("Test connection") }

        (message ?: status.error)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
    }
}

fun modeLabel(mode: ShareMode): String = when (mode) {
    ShareMode.VPN -> "VPN (all apps)"
    ShareMode.PROXY -> "Proxy (browsers and most apps)"
}
