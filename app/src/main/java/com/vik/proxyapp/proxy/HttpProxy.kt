package com.vik.proxyapp.proxy

import java.io.BufferedInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.ExecutorService

class HttpProxy(
    private val upstream: Upstream,
    private val auth: () -> Credentials? = { null },
    private val info: () -> String? = { null },
) : ProxyHandler {

    override fun handle(client: Socket, pool: ExecutorService, traffic: Traffic) {
        val input = BufferedInputStream(client.getInputStream(), 8 * 1024)
        val out = client.getOutputStream()
        val head = HttpHead.read(input) ?: return
        if (head.target.startsWith("/")) return serveLocal(client, head, out)
        val credentials = auth()
        if (credentials != null && !credentials.matchesBasic(head.header("Proxy-Authorization"))) {
            return respond(out, 407, "Proxy Authentication Required", extra = "Proxy-Authenticate: Basic realm=\"ProxyApp\"\r\n")
        }
        if (head.method == "CONNECT") {
            val target = HostPort.parse(head.target, 443) ?: return respond(out, 400, "Bad Request")
            val remote = open(target, out) ?: return
            out.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            out.flush()
            Relay.run(pool, input, client, remote, traffic)
            return
        }
        val url = AbsoluteUrl.parse(head.target) ?: return respond(out, 400, "Bad Request")
        if (url.scheme != "http") return respond(out, 400, "Bad Request")
        val target = HostPort.parse(url.authority, 80) ?: return respond(out, 400, "Bad Request")
        val remote = open(target, out) ?: return
        val remoteOut = remote.getOutputStream()
        remoteOut.write(head.forOrigin(url.path, url.authority))
        remoteOut.flush()
        Relay.run(pool, input, client, remote, traffic)
    }

    private fun open(target: HostPort, out: OutputStream): Socket? =
        try {
            upstream.connect(target.host, target.port)
        } catch (_: IOException) {
            respond(out, 502, "Bad Gateway")
            null
        }

    private fun serveLocal(client: Socket, head: HttpHead, out: OutputStream) {
        val path = head.target.substringBefore('?')
        val details = info()
        when {
            path == "/proxy.pac" || path == "/wpad.dat" -> {
                val host = client.localAddress.hostAddress
                val pac = "function FindProxyForURL(url, host) {\n" +
                    "  if (isPlainHostName(host) || host == \"localhost\" || host == \"127.0.0.1\") return \"DIRECT\";\n" +
                    "  return \"PROXY $host:${client.localPort}\";\n}\n"
                respond(out, 200, "OK", pac, "application/x-ns-proxy-autoconfig")
            }
            path == INFO_PATH && details != null -> respond(out, 200, "OK", details, "application/json")
            else -> respond(out, 200, "OK", "ProxyApp is running\n")
        }
    }

    private fun respond(
        out: OutputStream,
        code: Int,
        reason: String,
        body: String = "$code $reason\n",
        type: String = "text/plain",
        extra: String = "",
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $code $reason\r\n${extra}Content-Type: $type\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
        try {
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            out.write(bytes)
            out.flush()
        } catch (_: IOException) {
        }
    }

    companion object {
        const val INFO_PATH = "/proxyapp/info"
    }
}

data class AbsoluteUrl(val scheme: String, val authority: String, val path: String) {
    companion object {
        fun parse(value: String): AbsoluteUrl? {
            val sep = value.indexOf("://")
            if (sep <= 0) return null
            val scheme = value.substring(0, sep).lowercase()
            val rest = value.substring(sep + 3)
            val end = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }.let { if (it < 0) rest.length else it }
            val authority = rest.substring(0, end).substringAfterLast('@')
            if (authority.isEmpty()) return null
            val tail = rest.substring(end).substringBefore('#')
            val path = when {
                tail.isEmpty() -> "/"
                tail.startsWith("?") -> "/$tail"
                else -> tail
            }
            return AbsoluteUrl(scheme, authority, path)
        }
    }
}
