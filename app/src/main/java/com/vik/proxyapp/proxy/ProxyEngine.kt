package com.vik.proxyapp.proxy

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

fun interface ProxyHandler {
    fun handle(client: Socket, pool: ExecutorService, traffic: Traffic)
}

class ProxyEngine(
    private val traffic: Traffic,
    private val maxConnections: Int = 256,
    private val allow: (Socket) -> Boolean,
) {
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "proxy").apply { isDaemon = true } }
    private val servers = CopyOnWriteArrayList<ServerSocket>()
    private val sockets = ConcurrentHashMap.newKeySet<Socket>()

    fun listen(port: Int, handler: ProxyHandler, bindAddress: InetAddress? = null): Int {
        val server = ServerSocket()
        server.reuseAddress = true
        server.bind(InetSocketAddress(bindAddress, port), 128)
        servers += server
        pool.execute { acceptLoop(server, handler) }
        return server.localPort
    }

    fun stop() {
        servers.forEach { it.closeQuietly() }
        servers.clear()
        sockets.forEach { it.closeQuietly() }
        sockets.clear()
        pool.shutdownNow()
    }

    private fun acceptLoop(server: ServerSocket, handler: ProxyHandler) {
        while (!server.isClosed) {
            val client = try {
                server.accept()
            } catch (_: IOException) {
                return
            }
            val allowed = try {
                allow(client)
            } catch (_: Exception) {
                false
            }
            if (!allowed || sockets.size >= maxConnections) {
                client.closeQuietly()
                continue
            }
            sockets += client
            try {
                pool.execute { serve(client, handler) }
            } catch (_: RejectedExecutionException) {
                client.closeQuietly()
                return
            }
        }
    }

    private fun serve(client: Socket, handler: ProxyHandler) {
        traffic.active.incrementAndGet()
        traffic.total.incrementAndGet()
        client.inetAddress?.hostAddress?.let { traffic.clients[it] = System.currentTimeMillis() }
        try {
            client.tcpNoDelay = true
            client.soTimeout = HANDSHAKE_TIMEOUT_MS
            handler.handle(client, pool, traffic)
        } catch (_: Exception) {
        } finally {
            client.closeQuietly()
            sockets -= client
            traffic.active.decrementAndGet()
        }
    }

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 30_000
    }
}
