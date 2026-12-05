package com.vik.proxyapp.server

import com.vik.proxyapp.LocalAddress
import com.vik.proxyapp.proxy.ShareMode
import kotlinx.coroutines.flow.MutableStateFlow

data class HotspotInfo(val ssid: String, val password: String)

data class ServerStatus(
    val running: Boolean = false,
    val httpPort: Int = 0,
    val socksPort: Int = 0,
    val mode: ShareMode = ShareMode.VPN,
    val pairKey: String? = null,
    val addresses: List<LocalAddress> = emptyList(),
    val cellular: Boolean = false,
    val hotspot: HotspotInfo? = null,
    val hotspotError: String? = null,
    val error: String? = null,
    val active: Int = 0,
    val total: Long = 0,
    val up: Long = 0,
    val down: Long = 0,
    val clients: List<String> = emptyList(),
)

object ServerState {
    val status = MutableStateFlow(ServerStatus())
}
