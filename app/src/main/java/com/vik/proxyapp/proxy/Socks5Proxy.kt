package com.vik.proxyapp.proxy

import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.OutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.UnknownHostException
import java.util.concurrent.ExecutorService

class Socks5Proxy(
    private val upstream: Upstream,
    private val auth: () -> Credentials? = { null },
) : ProxyHandler {

    override fun handle(client: Socket, pool: ExecutorService, traffic: Traffic) {
        val input = DataInputStream(BufferedInputStream(client.getInputStream(), 8 * 1024))
        val out = client.getOutputStream()
        if (input.readUnsignedByte() != VERSION) return
        val methods = ByteArray(input.readUnsignedByte()).also(input::readFully).map { it.toInt() and 0xFF }
        val credentials = auth()
        val method = if (credentials == null) NO_AUTH else USER_PASS
        if (method !in methods) {
            out.write(byteArrayOf(VERSION.toByte(), 0xFF.toByte()))
            out.flush()
            return
        }
        out.write(byteArrayOf(VERSION.toByte(), method.toByte()))
        out.flush()
        if (credentials != null && !checkCredentials(input, out, credentials)) return

        if (input.readUnsignedByte() != VERSION) return
        val command = input.readUnsignedByte()
        input.readUnsignedByte()
        val host = readAddress(input) ?: return reply(out, 8)
        val port = input.readUnsignedShort()

        when (command) {
            CMD_CONNECT -> {
                val remote = try {
                    upstream.connect(host, port)
                } catch (_: UnknownHostException) {
                    return reply(out, 4)
                } catch (_: IOException) {
                    return reply(out, 5)
                }
                reply(out, 0, remote.localAddress, remote.localPort)
                Relay.run(pool, input, client, remote, traffic)
            }
            CMD_UDP -> {
                val relay = try {
                    UdpRelay(upstream, traffic, client.localAddress, client.inetAddress)
                } catch (_: IOException) {
                    return reply(out, 1)
                }
                reply(out, 0, client.localAddress, relay.port)
                relay.run(pool, client, input)
            }
            else -> reply(out, 7)
        }
    }

    private fun checkCredentials(input: DataInputStream, out: OutputStream, expected: Credentials): Boolean {
        if (input.readUnsignedByte() != 1) return false
        val user = String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.UTF_8)
        val password = String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.UTF_8)
        val ok = expected.matches(user, password)
        out.write(byteArrayOf(1, if (ok) 0 else 1))
        out.flush()
        return ok
    }

    private fun readAddress(input: DataInputStream): String? = when (input.readUnsignedByte()) {
        1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully)).hostAddress
        3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.ISO_8859_1)
        4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully)).hostAddress
        else -> null
    }

    private fun reply(out: OutputStream, code: Int, bound: InetAddress? = null, port: Int = 0) {
        try {
            out.write(byteArrayOf(VERSION.toByte(), code.toByte(), 0) + encodeAddress(InetSocketAddress(bound ?: ANY, port)))
            out.flush()
        } catch (_: IOException) {
        }
    }

    companion object {
        const val VERSION = 5
        const val NO_AUTH = 0
        const val USER_PASS = 2
        const val CMD_CONNECT = 1
        const val CMD_UDP = 3
        private val ANY: InetAddress = InetAddress.getByAddress(ByteArray(4))

        fun encodeAddress(address: InetSocketAddress): ByteArray {
            val ip = address.address
            val head = when (ip) {
                is Inet6Address -> byteArrayOf(4) + ip.address
                is Inet4Address -> byteArrayOf(1) + ip.address
                else -> byteArrayOf(1, 0, 0, 0, 0)
            }
            val port = address.port
            return head + byteArrayOf((port shr 8).toByte(), port.toByte())
        }
    }
}
