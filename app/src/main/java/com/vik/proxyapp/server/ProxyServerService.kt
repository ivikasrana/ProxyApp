package com.vik.proxyapp.server

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.vik.proxyapp.MainActivity
import com.vik.proxyapp.Net
import com.vik.proxyapp.Prefs
import com.vik.proxyapp.R
import com.vik.proxyapp.proxy.Credentials
import com.vik.proxyapp.proxy.HttpProxy
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ProxyEngine
import com.vik.proxyapp.proxy.ShareMode
import com.vik.proxyapp.proxy.Socks5Proxy
import com.vik.proxyapp.proxy.Traffic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.IOException

class ProxyServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val traffic = Traffic()
    private lateinit var cm: ConnectivityManager
    private var engine: ProxyEngine? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null
    private var cellularCallback: ConnectivityManager.NetworkCallback? = null
    private var reservation: WifiManager.LocalOnlyHotspotReservation? = null
    private var lastNotice = ""

    @Volatile private var cellular: Network? = null
    @Volatile private var hotspot: HotspotInfo? = null
    @Volatile private var hotspotError: String? = null
    @Volatile private var info: String? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        cm = getSystemService(ConnectivityManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (engine == null) begin()
        return START_NOT_STICKY
    }

    private fun begin() {
        createChannel()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification("Starting"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        val prefs = Prefs(this)
        if (prefs.useCellular) requestCellular()
        val useCellular = prefs.useCellular
        val upstream = NetworkUpstream { if (useCellular) cellular else null }
        val mode = prefs.shareMode
        val credentials = if (prefs.requirePairing) Credentials(PairInfo.PAIR_USER, prefs.pairKey) else null
        val e = ProxyEngine(traffic, MAX_CONNECTIONS) { Net.isLanClient(cm, it) }
        val httpPort: Int
        val socksPort: Int
        try {
            httpPort = e.listen(prefs.httpPort, HttpProxy(upstream, { credentials }, { info }))
            socksPort = e.listen(prefs.socksPort, Socks5Proxy(upstream) { credentials })
            info = PairInfo.infoJson(mode, httpPort, socksPort, credentials != null)
        } catch (ex: IOException) {
            e.stop()
            ServerState.status.value = ServerStatus(error = "Cannot open port: ${ex.message}")
            stopSelf()
            return
        }
        engine = e
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ProxyApp:server")
            .apply { acquire() }
        // Keeps Wi-Fi out of power save while the screen is locked (phone joined to a router with the PC).
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(wifiLockMode(), "ProxyApp:server")
            .apply {
                setReferenceCounted(false)
                acquire()
            }
        if (prefs.localHotspot) startHotspot()
        scope.launch {
            while (isActive) {
                publish(httpPort, socksPort, mode, credentials?.password)
                delay(1000)
            }
        }
    }

    private fun publish(httpPort: Int, socksPort: Int, mode: ShareMode, pairKey: String?) {
        val addresses = Net.localAddresses(cm)
        val clients = traffic.recentClients(CLIENT_WINDOW_MS)
        ServerState.status.value = ServerStatus(
            running = true,
            httpPort = httpPort,
            socksPort = socksPort,
            mode = mode,
            pairKey = pairKey,
            addresses = addresses,
            cellular = cellular != null,
            hotspot = hotspot,
            hotspotError = hotspotError,
            active = traffic.active.get(),
            total = traffic.total.get(),
            up = traffic.up.get(),
            down = traffic.down.get(),
            clients = clients,
        )
        val ip = addresses.firstOrNull()?.ip
        val text = (if (ip == null) "Waiting for hotspot" else "HTTP $ip:$httpPort") + " · ${clients.size} clients"
        if (text != lastNotice) {
            lastNotice = text
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
        }
    }

    private fun requestCellular() {
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                cellular = network
            }

            override fun onLost(network: Network) {
                if (cellular == network) cellular = null
            }
        }
        try {
            cm.requestNetwork(request, callback)
            cellularCallback = callback
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    private fun startHotspot() {
        val wifi = applicationContext.getSystemService(WifiManager::class.java)
        try {
            wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
                override fun onStarted(res: WifiManager.LocalOnlyHotspotReservation) {
                    reservation = res
                    hotspot = hotspotInfo(res)
                    hotspotError = null
                }

                override fun onStopped() {
                    hotspot = null
                    hotspotError = "Local hotspot stopped"
                }

                override fun onFailed(reason: Int) {
                    hotspot = null
                    hotspotError = when (reason) {
                        ERROR_NO_CHANNEL -> "Local hotspot failed: no free channel"
                        ERROR_INCOMPATIBLE_MODE -> "Local hotspot failed: turn off the system hotspot first"
                        ERROR_TETHERING_DISALLOWED -> "Local hotspot is blocked on this phone"
                        else -> "Local hotspot failed"
                    }
                }
            }, Handler(Looper.getMainLooper()))
        } catch (e: Exception) {
            hotspotError = "Local hotspot failed: ${e.message}"
        }
    }

    @Suppress("DEPRECATION")
    private fun hotspotInfo(res: WifiManager.LocalOnlyHotspotReservation): HotspotInfo {
        if (Build.VERSION.SDK_INT >= 30) {
            val config = res.softApConfiguration
            val ssid = if (Build.VERSION.SDK_INT >= 33) config.wifiSsid?.toString() else config.ssid
            return HotspotInfo(ssid.orEmpty().removeSurrounding("\""), config.passphrase.orEmpty())
        }
        val config = res.wifiConfiguration
        return HotspotInfo(config?.SSID.orEmpty().removeSurrounding("\""), config?.preSharedKey.orEmpty().removeSurrounding("\""))
    }

    override fun onDestroy() {
        scope.cancel()
        engine?.stop()
        engine = null
        reservation?.close()
        reservation = null
        cellularCallback?.let {
            try {
                cm.unregisterNetworkCallback(it)
            } catch (_: Exception) {
            }
        }
        cellularCallback = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wifiLock?.takeIf { it.isHeld }?.release()
        val error = ServerState.status.value.error.takeIf { !ServerState.status.value.running }
        ServerState.status.value = ServerStatus(error = error)
        super.onDestroy()
    }

    @Suppress("DEPRECATION")
    private fun wifiLockMode(): Int =
        if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Proxy server", NotificationManager.IMPORTANCE_LOW)
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ProxyServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Sharing internet")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val ACTION_STOP = "com.vik.proxyapp.STOP_SERVER"
        private const val CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        private const val CLIENT_WINDOW_MS = 5 * 60_000L
        private const val MAX_CONNECTIONS = 256

        fun start(context: Context) {
            ServerState.status.value = ServerStatus()
            ContextCompat.startForegroundService(context, Intent(context, ProxyServerService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ProxyServerService::class.java).setAction(ACTION_STOP))
        }
    }
}
