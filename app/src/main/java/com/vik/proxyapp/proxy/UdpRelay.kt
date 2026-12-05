package com.vik.proxyapp.proxy

import java.io.IOException
import java.io.InputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.ExecutorService

class UdpRelay(
    private val upstream: Upstream,
    private val traffic: Traffic,
    bindAddress: InetAddress,
    private val clientAddress: InetAddress,
) {
    private val clientSide = DatagramSocket(InetSocketAddress(bindAddress, 0))
    private val remoteSide: DatagramSocket = try {
        upstream.datagram()
    } catch (e: IOException) {
        clientSide.close()
        throw e
    }
    private val names = object : LinkedHashMap<String, InetAddress>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, InetAddress>?) = size > 64
    }

    @Volatile private var replyTo: InetSocketAddress? = null

    val port: Int get() = clientSide.localPort

    fun run(pool: ExecutorService, control: Socket, controlIn: InputStream) {
        control.soTimeout = 0
        pool.execute { fromClient() }
        pool.execute { fromRemote() }
        try {
            while (controlIn.read() >= 0) Unit
        } catch (_: IOException) {
        } finally {
            clientSide.closeQuietly()
            remoteSide.closeQuietly()
        }
    }

    private fun fromClient() {
        val buffer = ByteArray(MAX_PACKET)
        val packet = DatagramPacket(buffer, buffer.size)
        try {
            while (true) {
                packet.setData(buffer, 0, buffer.size)
                clientSide.receive(packet)
                if (packet.address != clientAddress) continue
                val parsed = parse(buffer, packet.length) ?: continue
                replyTo = InetSocketAddress(packet.address, packet.port)
                val target = try {
                    InetSocketAddress(lookup(parsed.host), parsed.port)
                } catch (_: IOException) {
                    continue
                }
                remoteSide.send(DatagramPacket(buffer, parsed.offset, packet.length - parsed.offset, target))
                traffic.up.addAndGet((packet.length - parsed.offset).toLong())
            }
        } catch (_: IOException) {
        } finally {
            clientSide.closeQuietly()
            remoteSide.closeQuietly()
        }
    }

    private fun fromRemote() {
        val buffer = ByteArray(MAX_PACKET)
        val packet = DatagramPacket(buffer, buffer.size)
        try {
            while (true) {
                packet.setData(buffer, 0, buffer.size)
                remoteSide.receive(packet)
                val target = replyTo ?: continue
                val head = Socks5Proxy.encodeAddress(InetSocketAddress(packet.address, packet.port))
                val data = ByteArray(3 + head.size + packet.length)
                head.copyInto(data, 3)
                System.arraycopy(buffer, 0, data, 3 + head.size, packet.length)
                clientSide.send(DatagramPacket(data, data.size, target))
                traffic.down.addAndGet(packet.length.toLong())
            }
        } catch (_: IOException) {
        } finally {
            clientSide.closeQuietly()
            remoteSide.closeQuietly()
        }
    }

    private fun lookup(host: String): InetAddress = synchronized(names) {
        names[host] ?: upstream.resolve(host).also { names[host] = it }
    }

    data class Header(val host: String, val port: Int, val offset: Int)

    companion object {
        private const val MAX_PACKET = 16 * 1024

        fun parse(data: ByteArray, length: Int): Header? {
            if (length < 10 || data[2].toInt() != 0) return null
            var i = 4
            val host = when (data[3].toInt()) {
                1 -> InetAddress.getByAddress(data.copyOfRange(i, i + 4)).hostAddress.also { i += 4 }
                4 -> {
                    if (length < 22) return null
                    InetAddress.getByAddress(data.copyOfRange(i, i + 16)).hostAddress.also { i += 16 }
                }
                3 -> {
                    val n = data[i].toInt() and 0xFF
                    if (length < i + 1 + n + 2) return null
                    String(data, i + 1, n, Charsets.ISO_8859_1).also { i += 1 + n }
                }
                else -> return null
            } ?: return null
            val port = ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            return Header(host, port, i + 2)
        }
    }
}
