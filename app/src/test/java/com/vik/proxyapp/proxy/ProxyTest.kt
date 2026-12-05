package com.vik.proxyapp.proxy

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.DataInputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import kotlin.concurrent.thread

class ProxyTest {
    private lateinit var origin: ServerSocket
    private lateinit var engine: ProxyEngine
    private val traffic = Traffic()
    private val loopback = InetAddress.getLoopbackAddress()
    private var httpPort = 0
    private var socksPort = 0
    @Volatile private var lastRequest = ""

    @Before
    fun setUp() {
        origin = ServerSocket(0, 50, loopback)
        thread(isDaemon = true) {
            while (!origin.isClosed) {
                val s = try { origin.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    s.use {
                        val head = HttpHead.read(it.getInputStream())
                        lastRequest = head?.let { h -> "${h.method} ${h.target} ${h.header("Connection")}" } ?: ""
                        val body = "hello"
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
            }
        }
        engine = ProxyEngine(traffic) { true }
        httpPort = engine.listen(0, HttpProxy(DirectUpstream), loopback)
        socksPort = engine.listen(0, Socks5Proxy(DirectUpstream), loopback)
    }

    @After
    fun tearDown() {
        engine.stop()
        origin.close()
    }

    @Test
    fun httpProxyForwardsPlainRequest() {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(loopback, httpPort))
        val conn = URL("http://127.0.0.1:${origin.localPort}/a?b=1").openConnection(proxy)
        val text = conn.getInputStream().bufferedReader().readText()
        assertEquals("hello", text)
        assertEquals("GET /a?b=1 close", lastRequest)
        assertTrue(traffic.down.get() > 0)
    }

    @Test
    fun httpProxyTunnelsConnect() {
        Socket(loopback, httpPort).use { s ->
            val out = s.getOutputStream()
            out.write("CONNECT 127.0.0.1:${origin.localPort} HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            val input = s.getInputStream()
            val status = "HTTP/1.1 200 Connection Established\r\n\r\n"
            assertEquals(status, String(ByteArray(status.length).also(DataInputStream(input)::readFully)))
            out.write("GET /t HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            val response = input.bufferedReader().readText()
            assertTrue(response.endsWith("hello"))
            assertEquals("GET /t null", lastRequest)
        }
    }

    @Test
    fun httpProxyServesPac() {
        val text = URL("http://127.0.0.1:$httpPort/proxy.pac").openStream().bufferedReader().readText()
        assertTrue(text.contains("PROXY 127.0.0.1:$httpPort"))
    }

    @Test
    fun socksProxyConnectsByDomain() {
        Socket(loopback, socksPort).use { s ->
            val out = s.getOutputStream()
            val input = DataInputStream(s.getInputStream())
            out.write(byteArrayOf(5, 1, 0))
            assertEquals(5, input.readUnsignedByte())
            assertEquals(0, input.readUnsignedByte())
            val name = "localhost".toByteArray()
            val port = origin.localPort
            out.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name + byteArrayOf((port shr 8).toByte(), port.toByte()))
            val reply = ByteArray(10).also(input::readFully)
            assertEquals(0, reply[1].toInt())
            out.write("GET /s HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            assertTrue(input.bufferedReader().readText().endsWith("hello"))
        }
    }

    @Test
    fun socksRejectsBind() {
        Socket(loopback, socksPort).use { s ->
            val out = s.getOutputStream()
            val input = DataInputStream(s.getInputStream())
            out.write(byteArrayOf(5, 1, 0))
            input.readUnsignedShort()
            out.write(byteArrayOf(5, 2, 0, 1, 0, 0, 0, 0, 0, 0))
            val reply = ByteArray(10).also(input::readFully)
            assertEquals(7, reply[1].toInt())
        }
    }

    @Test
    fun parsesHostPortAndUrls() {
        assertEquals(HostPort("example.com", 443), HostPort.parse("example.com:443", 80))
        assertEquals(HostPort("example.com", 80), HostPort.parse("example.com", 80))
        assertEquals(HostPort("::1", 8080), HostPort.parse("[::1]:8080", 80))
        assertEquals(HostPort("::1", 80), HostPort.parse("::1", 80))
        assertNull(HostPort.parse("example.com:99999", 80))
        assertEquals(AbsoluteUrl("http", "a.com:81", "/x?y"), AbsoluteUrl.parse("http://u@a.com:81/x?y#z"))
        assertEquals(AbsoluteUrl("http", "a.com", "/?q"), AbsoluteUrl.parse("http://a.com?q"))
    }
}
