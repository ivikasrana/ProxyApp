package com.vik.proxyapp.client

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import com.vik.proxyapp.Net
import com.vik.proxyapp.Prefs
import com.vik.proxyapp.R
import com.vik.proxyapp.proxy.HttpProxy
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ProxyEngine
import com.vik.proxyapp.proxy.ShareMode
import com.vik.proxyapp.proxy.Socks5Client
import com.vik.proxyapp.proxy.Traffic
import com.vik.proxyapp.proxy.closeQuietly
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

class ClientVpnService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var cm: ConnectivityManager
    private var tun: ParcelFileDescriptor? = null
    private var engine: ProxyEngine? = null
    private var tunnelRunning = false
    private var processBound = false
    private var ticker: Job? = null

    override fun onCreate() {
        super.onCreate()
        cm = getSystemService(ConnectivityManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            teardown(null)
            stopSelf()
            return START_NOT_STICKY
        }
        val pair = Prefs(this).paired
        if (pair == null) {
            fail("Pair with a server first")
            return START_NOT_STICKY
        }
        teardown(null)
        if (Net.wifiNetwork(cm) == null) {
            fail("Connect to the sharing phone's Wi-Fi first")
            return START_NOT_STICKY
        }
        try {
            if (modeFor(pair) == ShareMode.VPN) startTunnel(pair) else startProxy(pair)
        } catch (e: Exception) {
            fail("Cannot connect: ${e.message}")
        }
        return START_NOT_STICKY
    }

    private fun baseBuilder(): Builder = Builder()
        .setSession(getString(R.string.app_name))
        .addDisallowedApplication(packageName)

    private fun startProxy(pair: PairInfo) {
        val traffic = Traffic()
        val upstream = Socks5Client(
            { InetSocketAddress(InetAddress.getByName(pair.host), pair.socksPort) },
            pair.credentials,
        ) { Socket().also { s -> (Net.wifiNetwork(cm) ?: throw IOException("Wi-Fi lost")).bindSocket(s) } }
        val local = ProxyEngine(traffic, MAX_CONNECTIONS) { it.inetAddress.isLoopbackAddress }
        engine = local
        val localPort = local.listen(0, HttpProxy(upstream), InetAddress.getByName(LOOPBACK))
        val builder = baseBuilder()
            .addAddress(PROXY_TUN_ADDRESS, 32)
            .addRoute(PROXY_TUN_ROUTE, 32)
        if (Build.VERSION.SDK_INT >= 29) {
            builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, localPort, listOf("localhost", LOOPBACK)))
        }
        tun = builder.establish() ?: throw IOException("VPN permission was not granted")
        publish(pair, ShareMode.PROXY) { traffic.up.get() to traffic.down.get() }
    }

    private fun startTunnel(pair: PairInfo) {
        val wifi = Net.wifiNetwork(cm) ?: throw IOException("Wi-Fi lost")
        processBound = cm.bindProcessToNetwork(wifi)
        val builder = baseBuilder()
            .setMtu(TUNNEL_MTU)
            .addAddress(TUNNEL_V4, 32)
            .addRoute("0.0.0.0", 0)
            .addAddress(TUNNEL_V6, 128)
            .addRoute("::", 0)
            .addDnsServer(TUNNEL_DNS)
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        val pfd = builder.establish() ?: throw IOException("VPN permission was not granted")
        tun = pfd
        val config = File(filesDir, "tunnel.yml")
        config.writeText(tunnelConfig(pair))
        if (!TProxy.TProxyStartService(config.absolutePath, pfd.fd)) throw IOException("Tunnel did not start")
        tunnelRunning = true
        publish(pair, ShareMode.VPN) {
            val stats = TProxy.TProxyGetStats()
            if (stats == null || stats.size < 4) 0L to 0L else stats[1] to stats[3]
        }
    }

    private fun tunnelConfig(pair: PairInfo): String {
        val auth = pair.credentials?.let { "  username: '${it.user}'\n  password: '${it.password}'\n" } ?: ""
        return "tunnel:\n" +
            "  mtu: $TUNNEL_MTU\n" +
            "  ipv4: $TUNNEL_V4\n" +
            "  ipv6: '$TUNNEL_V6'\n" +
            "socks5:\n" +
            "  port: ${pair.socksPort}\n" +
            "  address: '${pair.host}'\n" +
            "  udp: 'udp'\n" +
            auth +
            "mapdns:\n" +
            "  address: $TUNNEL_DNS\n" +
            "  port: 53\n" +
            "  network: 100.64.0.0\n" +
            "  netmask: 255.192.0.0\n" +
            "  cache-size: 2048\n" +
            "misc:\n" +
            "  tcp-buffer-size: 16384\n" +
            "  udp-recv-buffer-size: 131072\n" +
            "  max-session-count: 512\n" +
            "  log-level: error\n"
    }

    private fun publish(pair: PairInfo, mode: ShareMode, counters: () -> Pair<Long, Long>) {
        val server = "${pair.host}:${pair.socksPort}"
        ticker = scope.launch {
            while (isActive) {
                val (up, down) = counters()
                ClientState.status.value = ClientStatus(running = true, server = server, mode = mode, up = up, down = down)
                delay(1000)
            }
        }
    }

    private fun fail(message: String) {
        teardown(message)
        stopSelf()
    }

    @Synchronized
    private fun teardown(error: String?) {
        ticker?.cancel()
        ticker = null
        if (tunnelRunning) {
            TProxy.TProxyStopService()
            tunnelRunning = false
        }
        engine?.stop()
        engine = null
        tun?.closeQuietly()
        tun = null
        if (processBound) {
            cm.bindProcessToNetwork(null)
            processBound = false
        }
        ClientState.status.value = ClientStatus(error = error)
    }

    override fun onRevoke() {
        teardown(null)
        stopSelf()
    }

    override fun onDestroy() {
        if (tun != null) teardown(null)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val ACTION_STOP = "com.vik.proxyapp.STOP_CLIENT"
        private const val LOOPBACK = "127.0.0.1"
        private const val PROXY_TUN_ADDRESS = "10.215.173.1"
        private const val PROXY_TUN_ROUTE = "10.215.173.2"
        private const val TUNNEL_V4 = "198.18.0.1"
        private const val TUNNEL_V6 = "fc00::1"
        private const val TUNNEL_DNS = "198.18.0.2"
        private const val TUNNEL_MTU = 8500
        private const val MAX_CONNECTIONS = 128

        fun modeFor(pair: PairInfo): ShareMode =
            if (Build.VERSION.SDK_INT < 29) ShareMode.VPN else pair.mode

        fun start(context: Context) {
            context.startService(Intent(context, ClientVpnService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ClientVpnService::class.java).setAction(ACTION_STOP))
        }
    }
}
