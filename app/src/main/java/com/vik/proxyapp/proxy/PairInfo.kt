package com.vik.proxyapp.proxy

import java.net.URLDecoder
import java.net.URLEncoder

enum class ShareMode(val id: String) {
    VPN("vpn"),
    PROXY("proxy");

    companion object {
        fun of(id: String?): ShareMode = entries.firstOrNull { it.id == id } ?: VPN
    }
}

data class PairInfo(
    val host: String,
    val httpPort: Int,
    val socksPort: Int,
    val mode: ShareMode,
    val key: String?,
) {
    val credentials: Credentials? get() = key?.let { Credentials(PAIR_USER, it) }

    fun toUri(): String {
        val keyPart = key?.let { "&k=" + URLEncoder.encode(it, "UTF-8") } ?: ""
        return "$SCHEME?h=$host&p=$httpPort&s=$socksPort&m=${mode.id}$keyPart"
    }

    companion object {
        const val PAIR_USER = "proxyapp"
        private const val SCHEME = "proxyapp://pair"

        fun parseUri(text: String): PairInfo? {
            if (!text.startsWith("$SCHEME?")) return null
            val params = text.substringAfter('?').split('&').mapNotNull { part ->
                val eq = part.indexOf('=')
                if (eq <= 0) null else part.substring(0, eq) to URLDecoder.decode(part.substring(eq + 1), "UTF-8")
            }.toMap()
            val host = params["h"]?.takeIf { HOST_PATTERN.matches(it) } ?: return null
            val http = params["p"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val socks = params["s"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            val key = params["k"]?.takeIf { it.isNotEmpty() }
            if (key != null && !KEY_PATTERN.matches(key)) return null
            return PairInfo(host, http, socks, ShareMode.of(params["m"]), key)
        }

        private val HOST_PATTERN = Regex("[A-Za-z0-9._:\\-]{1,253}")
        private val KEY_PATTERN = Regex("[^'\\p{Cntrl}]{1,64}")

        fun infoJson(mode: ShareMode, httpPort: Int, socksPort: Int, auth: Boolean): String =
            "{\"app\":\"proxyapp\",\"mode\":\"${mode.id}\",\"http\":$httpPort,\"socks\":$socksPort,\"auth\":$auth}"
    }
}
