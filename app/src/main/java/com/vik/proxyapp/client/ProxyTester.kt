package com.vik.proxyapp.client

import android.content.Context
import android.net.ConnectivityManager
import com.vik.proxyapp.Net
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.Socks5Client
import com.vik.proxyapp.proxy.Socks5Proxy
import com.vik.proxyapp.proxy.UdpRelay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object ProxyTester {
    private const val TIMEOUT_MS = 8000

    suspend fun test(context: Context, pair: PairInfo): String = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = Net.wifiNetwork(cm) ?: return@withContext "Not connected to Wi-Fi"
        val client = Socks5Client(
            { InetSocketAddress(InetAddress.getByName(pair.host), pair.socksPort) },
            pair.credentials,
        ) { Socket().also(network::bindSocket) }
        listOf(
            "Web (HTTP)" to { http(client) },
            "Secure web (HTTPS)" to { https(client) },
            "Games and calls (UDP)" to { udp(client) { DatagramSocket().also(network::bindSocket) } },
        ).joinToString("\n") { (name, check) ->
            val result = try {
                check()
            } catch (e: Exception) {
                "failed (${e.message ?: e.javaClass.simpleName})"
            }
            "$name: $result"
        }
    }

    private fun http(client: Socks5Client): String =
        client.connect("connectivitycheck.gstatic.com", 80).use { s ->
            s.soTimeout = TIMEOUT_MS
            request(s, "connectivitycheck.gstatic.com")
        }

    private fun https(client: Socks5Client): String =
        client.connect("www.google.com", 443).use { raw ->
            raw.soTimeout = TIMEOUT_MS
            val ssl = (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, "www.google.com", 443, true) as SSLSocket
            ssl.use {
                it.startHandshake()
                request(it, "www.google.com")
            }
        }

    private fun request(socket: Socket, host: String): String {
        socket.getOutputStream().apply {
            write("GET /generate_204 HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray())
            flush()
        }
        val line = socket.getInputStream().bufferedReader().readLine() ?: throw IOException("No reply")
        val code = line.split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Bad reply")
        return if (code in 200..399) "OK" else "failed ($code)"
    }

    private fun udp(client: Socks5Client, newSocket: () -> DatagramSocket): String {
        val (control, relay) = client.associate()
        control.use {
            newSocket().use { socket ->
                socket.soTimeout = TIMEOUT_MS
                val query = dnsQuery("google.com")
                val packet = byteArrayOf(0, 0, 0) + Socks5Proxy.encodeAddress(InetSocketAddress(InetAddress.getByName("8.8.8.8"), 53)) + query
                socket.send(DatagramPacket(packet, packet.size, relay))
                val buffer = ByteArray(2048)
                val reply = DatagramPacket(buffer, buffer.size)
                socket.receive(reply)
                val header = UdpRelay.parse(buffer, reply.length) ?: throw IOException("Bad reply")
                val ok = reply.length > header.offset + 2 && buffer[header.offset] == query[0] && buffer[header.offset + 1] == query[1]
                return if (ok) "OK" else "failed (bad answer)"
            }
        }
    }

    private fun dnsQuery(name: String): ByteArray {
        val labels = name.split('.').flatMap { listOf(it.length.toByte()) + it.toByteArray().toList() }
        return byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0) + labels.toByteArray() + byteArrayOf(0, 0, 1, 0, 1)
    }
}
