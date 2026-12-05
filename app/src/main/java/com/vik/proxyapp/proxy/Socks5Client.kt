package com.vik.proxyapp.proxy

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

class Socks5Client(
    private val server: () -> InetSocketAddress,
    private val credentials: Credentials?,
    private val newSocket: () -> Socket = { Socket() },
) : Upstream {

    override fun connect(host: String, port: Int): Socket = open(Socks5Proxy.CMD_CONNECT, host, port).first

    fun associate(): Pair<Socket, InetSocketAddress> = open(Socks5Proxy.CMD_UDP, "0.0.0.0", 0)

    private fun open(command: Int, host: String, port: Int): Pair<Socket, InetSocketAddress> {
        val socket = newSocket()
        try {
            val target = server()
            socket.connect(target, CONNECT_TIMEOUT_MS)
            socket.tcpNoDelay = true
            socket.soTimeout = CONNECT_TIMEOUT_MS
            val bound = handshake(socket, command, host, port)
            socket.soTimeout = 0
            val address = if (bound.address.isAnyLocalAddress) InetSocketAddress(target.address, bound.port) else bound
            return socket to address
        } catch (e: IOException) {
            socket.closeQuietly()
            throw e
        }
    }

    private fun handshake(socket: Socket, command: Int, host: String, port: Int): InetSocketAddress {
        val input = DataInputStream(socket.getInputStream())
        val out = socket.getOutputStream()
        out.write(if (credentials == null) byteArrayOf(5, 1, 0) else byteArrayOf(5, 2, 0, 2))
        out.flush()
        if (input.readUnsignedByte() != 5) throw IOException("Not a SOCKS5 server")
        when (input.readUnsignedByte()) {
            Socks5Proxy.NO_AUTH -> Unit
            Socks5Proxy.USER_PASS -> {
                val c = credentials ?: throw IOException("Pairing needed")
                val user = c.user.toByteArray(Charsets.UTF_8)
                val password = c.password.toByteArray(Charsets.UTF_8)
                out.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(password.size.toByte()) + password)
                out.flush()
                input.readUnsignedByte()
                if (input.readUnsignedByte() != 0) throw IOException("Wrong pairing key")
            }
            else -> throw IOException("Pairing needed")
        }
        val name = host.toByteArray(Charsets.ISO_8859_1)
        if (name.size > 255) throw IOException("Host name too long")
        out.write(byteArrayOf(5, command.toByte(), 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        input.readUnsignedByte()
        val code = input.readUnsignedByte()
        input.readUnsignedByte()
        val address = when (input.readUnsignedByte()) {
            1 -> InetAddress.getByAddress(ByteArray(4).also(input::readFully))
            4 -> InetAddress.getByAddress(ByteArray(16).also(input::readFully))
            3 -> {
                val name = String(ByteArray(input.readUnsignedByte()).also(input::readFully), Charsets.ISO_8859_1)
                InetAddress.getByAddress(name, ByteArray(4))
            }
            else -> throw IOException("Bad server reply")
        }
        val boundPort = input.readUnsignedShort()
        if (code != 0) throw IOException("Server could not connect (code $code)")
        return InetSocketAddress(address, boundPort)
    }
}
