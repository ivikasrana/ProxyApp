package com.vik.proxyapp.proxy

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import kotlin.concurrent.thread

class PairingTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val credentials = Credentials(PairInfo.PAIR_USER, "secretkey1")
    private val traffic = Traffic()
    private lateinit var engine: ProxyEngine
    private lateinit var origin: ServerSocket
    private lateinit var echo: DatagramSocket
    private var httpPort = 0
    private var socksPort = 0

    @Before
    fun setUp() {
        origin = ServerSocket(0, 50, loopback)
        thread(isDaemon = true) {
            while (!origin.isClosed) {
                val s = try { origin.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) {
                    s.use {
                        HttpHead.read(it.getInputStream())
                        it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok".toByteArray())
                    }
                }
            }
        }
        echo = DatagramSocket(0, loopback)
        thread(isDaemon = true) {
            val buffer = ByteArray(2048)
            while (!echo.isClosed) {
                val p = DatagramPacket(buffer, buffer.size)
                try { echo.receive(p) } catch (_: Exception) { break }
                echo.send(DatagramPacket(p.data, p.length, p.socketAddress))
            }
        }
        engine = ProxyEngine(traffic) { true }
        val info = PairInfo.infoJson(ShareMode.VPN, 1, 2, true)
        httpPort = engine.listen(0, HttpProxy(DirectUpstream, { credentials }, { info }), loopback)
        socksPort = engine.listen(0, Socks5Proxy(DirectUpstream) { credentials }, loopback)
    }

    @After
    fun tearDown() {
        engine.stop()
        origin.close()
        echo.close()
    }

    private fun client(c: Credentials?) = Socks5Client({ InetSocketAddress(loopback, socksPort) }, c)

    @Test
    fun socksClientConnectsWithKey() {
        client(credentials).connect("127.0.0.1", origin.localPort).use { s ->
            s.getOutputStream().write("GET / HTTP/1.1\r\nHost: x\r\n\r\n".toByteArray())
            assertTrue(s.getInputStream().bufferedReader().readText().endsWith("ok"))
        }
    }

    @Test
    fun socksRejectsMissingOrWrongKey() {
        for (c in listOf(null, Credentials(PairInfo.PAIR_USER, "wrong"))) {
            try {
                client(c).connect("127.0.0.1", origin.localPort).close()
                fail("connected without a valid key")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun udpAssociateRelaysDatagrams() {
        val (control, relay) = client(credentials).associate()
        control.use {
            DatagramSocket(0, loopback).use { socket ->
                socket.soTimeout = 5000
                val payload = "ping".toByteArray()
                val packet = byteArrayOf(0, 0, 0) + Socks5Proxy.encodeAddress(InetSocketAddress(loopback, echo.localPort)) + payload
                socket.send(DatagramPacket(packet, packet.size, relay))
                val buffer = ByteArray(2048)
                val reply = DatagramPacket(buffer, buffer.size)
                socket.receive(reply)
                val header = UdpRelay.parse(buffer, reply.length)!!
                assertEquals(echo.localPort, header.port)
                assertArrayEquals(payload, buffer.copyOfRange(header.offset, reply.length))
            }
        }
    }

    @Test
    fun httpProxyNeedsKeyButInfoIsOpen() {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress(loopback, httpPort))
        val denied = URL("http://127.0.0.1:${origin.localPort}/").openConnection(proxy) as java.net.HttpURLConnection
        assertEquals(407, denied.responseCode)
        val allowed = URL("http://127.0.0.1:${origin.localPort}/").openConnection(proxy)
        allowed.setRequestProperty("Proxy-Authorization", credentials.basic())
        assertEquals("ok", allowed.getInputStream().bufferedReader().readText())
        val info = URL("http://127.0.0.1:$httpPort${HttpProxy.INFO_PATH}").openStream().bufferedReader().readText()
        assertTrue(info.contains("\"auth\":true"))
    }

    @Test
    fun pairUriRoundTrips() {
        val pair = PairInfo("192.168.43.1", 8080, 1080, ShareMode.PROXY, "abc&=key")
        assertEquals(pair, PairInfo.parseUri(pair.toUri()))
        val open = PairInfo("10.0.0.1", 8080, 1080, ShareMode.VPN, null)
        assertEquals(open, PairInfo.parseUri(open.toUri()))
        assertNull(PairInfo.parseUri("WIFI:T:WPA;S:x;P:y;;"))
        assertNull(PairInfo.parseUri("proxyapp://pair?h=1.2.3.4&p=0&s=1"))
    }

    @Test
    fun pairUriRejectsConfigInjection() {
        assertNull(PairInfo.parseUri("proxyapp://pair?h=1.2.3.4%27%0Aevil%3A%20x&p=8080&s=1080"))
        assertNull(PairInfo.parseUri("proxyapp://pair?h=1.2.3.4&p=8080&s=1080&k=a%27%0Ab"))
    }

    @Test
    fun credentialsCompareExactly() {
        assertTrue(credentials.matches(PairInfo.PAIR_USER, "secretkey1"))
        assertTrue(!credentials.matches(PairInfo.PAIR_USER, "secretkey2"))
        assertTrue(credentials.matchesBasic(credentials.basic()))
        assertTrue(!credentials.matchesBasic(Credentials(PairInfo.PAIR_USER, "x").basic()))
    }
}
