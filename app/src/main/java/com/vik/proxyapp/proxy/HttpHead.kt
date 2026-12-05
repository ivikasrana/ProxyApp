package com.vik.proxyapp.proxy

import java.io.ByteArrayOutputStream
import java.io.InputStream

class HttpHead(
    val method: String,
    val target: String,
    val version: String,
    val headers: List<Pair<String, String>>,
) {
    fun header(name: String): String? = headers.firstOrNull { it.first.equals(name, ignoreCase = true) }?.second

    fun forOrigin(path: String, hostHeader: String): ByteArray {
        val upgrade = header("Upgrade") != null
        val skip = if (upgrade) PROXY_HEADERS else PROXY_HEADERS + HOP_HEADERS
        val text = StringBuilder()
        text.append(method).append(' ').append(path).append(' ').append(version).append("\r\n")
        if (header("Host") == null) text.append("Host: ").append(hostHeader).append("\r\n")
        for ((name, value) in headers) {
            if (name.lowercase() in skip) continue
            text.append(name).append(": ").append(value).append("\r\n")
        }
        if (!upgrade) text.append("Connection: close\r\n")
        text.append("\r\n")
        return text.toString().toByteArray(Charsets.ISO_8859_1)
    }

    companion object {
        private const val LIMIT = 64 * 1024
        private val PROXY_HEADERS = setOf("proxy-connection", "proxy-authorization")
        private val HOP_HEADERS = setOf("connection", "keep-alive")

        fun read(input: InputStream): HttpHead? {
            val bytes = ByteArrayOutputStream()
            var state = 0
            while (state < 4) {
                val b = input.read()
                if (b < 0) return null
                bytes.write(b)
                if (bytes.size() > LIMIT) return null
                state = when {
                    b == '\r'.code && (state == 0 || state == 2) -> state + 1
                    b == '\n'.code && (state == 1 || state == 3) -> state + 1
                    b == '\r'.code -> 1
                    else -> 0
                }
            }
            return parse(bytes.toString(Charsets.ISO_8859_1.name()))
        }

        fun parse(text: String): HttpHead? {
            val lines = text.split("\r\n").filter { it.isNotEmpty() }
            val parts = lines.firstOrNull()?.split(' ')?.filter { it.isNotEmpty() } ?: return null
            if (parts.size != 3) return null
            val headers = lines.drop(1).mapNotNull { line ->
                val colon = line.indexOf(':')
                if (colon <= 0) null else line.substring(0, colon).trim() to line.substring(colon + 1).trim()
            }
            return HttpHead(parts[0].uppercase(), parts[1], parts[2], headers)
        }
    }
}
