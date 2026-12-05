package com.vik.proxyapp.proxy

import java.io.Closeable
import java.io.IOException
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

interface Upstream {
    fun connect(host: String, port: Int): Socket
    fun resolve(host: String): InetAddress = InetAddress.getByName(host)
    fun datagram(): DatagramSocket = DatagramSocket()
}

object DirectUpstream : Upstream {
    override fun connect(host: String, port: Int): Socket =
        connectFirst(InetAddress.getAllByName(host), port) { Socket() }
}

const val CONNECT_TIMEOUT_MS = 15_000

fun connectFirst(addresses: Array<InetAddress>, port: Int, newSocket: () -> Socket): Socket {
    var last: IOException? = null
    for (address in addresses.sortedBy { if (it is Inet4Address) 0 else 1 }) {
        val socket = newSocket()
        try {
            socket.connect(InetSocketAddress(address, port), CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            return socket
        } catch (e: IOException) {
            socket.closeQuietly()
            last = e
        }
    }
    throw last ?: IOException("No address for host")
}

fun Closeable.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
    }
}
