package com.vik.proxyapp.proxy

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicLong

object Relay {
    private const val BUFFER = 16 * 1024

    fun run(pool: ExecutorService, clientIn: InputStream, client: Socket, upstream: Socket, traffic: Traffic) {
        client.soTimeout = 0
        upstream.soTimeout = 0
        val upstreamOut = upstream.getOutputStream()
        pool.execute {
            try {
                copy(clientIn, upstreamOut, traffic.up)
                upstream.shutdownOutput()
            } catch (_: IOException) {
                client.closeQuietly()
                upstream.closeQuietly()
            }
        }
        try {
            copy(upstream.getInputStream(), client.getOutputStream(), traffic.down)
        } catch (_: IOException) {
        } finally {
            client.closeQuietly()
            upstream.closeQuietly()
        }
    }

    private fun copy(input: InputStream, output: OutputStream, counter: AtomicLong) {
        val buffer = ByteArray(BUFFER)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return
            output.write(buffer, 0, n)
            counter.addAndGet(n.toLong())
        }
    }
}
