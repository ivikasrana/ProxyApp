package com.vik.proxyapp.client

import com.vik.proxyapp.proxy.ShareMode
import kotlinx.coroutines.flow.MutableStateFlow

data class ClientStatus(
    val running: Boolean = false,
    val server: String = "",
    val mode: ShareMode = ShareMode.VPN,
    val error: String? = null,
    val up: Long = 0,
    val down: Long = 0,
)

object ClientState {
    val status = MutableStateFlow(ClientStatus())
}
