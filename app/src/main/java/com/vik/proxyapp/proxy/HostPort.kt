package com.vik.proxyapp.proxy

data class HostPort(val host: String, val port: Int) {
    companion object {
        fun parse(value: String, defaultPort: Int): HostPort? {
            val text = value.trim()
            if (text.isEmpty()) return null
            if (text.startsWith("[")) {
                val end = text.indexOf(']')
                if (end < 0) return null
                val rest = text.substring(end + 1)
                val port = when {
                    rest.isEmpty() -> defaultPort
                    rest.startsWith(":") -> rest.substring(1).toIntOrNull() ?: return null
                    else -> return null
                }
                return of(text.substring(1, end), port)
            }
            val colon = text.lastIndexOf(':')
            if (colon < 0 || text.indexOf(':') != colon) return of(text, defaultPort)
            val port = text.substring(colon + 1).toIntOrNull() ?: return null
            return of(text.substring(0, colon), port)
        }

        private fun of(host: String, port: Int): HostPort? =
            if (host.isEmpty() || port !in 1..65535) null else HostPort(host, port)
    }
}
