package com.vik.proxyapp

import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.Socket

data class LocalAddress(val iface: String, val ip: String)

object Net {
    private val mobilePrefixes = listOf("rmnet", "ccmni", "v4-", "clat", "wwan", "pdp", "seth", "tun", "dummy", "lo")

    @Suppress("DEPRECATION")
    private fun networks(cm: ConnectivityManager): List<Network> = cm.allNetworks.toList()

    private fun hasTransport(cm: ConnectivityManager, network: Network, transport: Int): Boolean =
        cm.getNetworkCapabilities(network)?.hasTransport(transport) == true

    private const val CACHE_TTL_MS = 2_000L

    private class CellularSnapshot(val interfaces: Set<String>, val addresses: Set<InetAddress>, val at: Long)

    private class WifiSnapshot(val network: Network, val at: Long)

    @Volatile private var cellularSnapshot: CellularSnapshot? = null
    @Volatile private var wifiSnapshot: WifiSnapshot? = null

    private fun cellular(cm: ConnectivityManager): CellularSnapshot {
        val now = SystemClock.elapsedRealtime()
        cellularSnapshot?.takeIf { now - it.at < CACHE_TTL_MS }?.let { return it }
        val properties = networks(cm)
            .filter { hasTransport(cm, it, NetworkCapabilities.TRANSPORT_CELLULAR) }
            .mapNotNull { cm.getLinkProperties(it) }
        val snapshot = CellularSnapshot(
            interfaces = properties.mapNotNull { it.interfaceName }.toSet(),
            addresses = properties.flatMap { p -> p.linkAddresses.map { it.address } }.toSet(),
            at = now,
        )
        cellularSnapshot = snapshot
        return snapshot
    }

    fun cellularInterfaces(cm: ConnectivityManager): Set<String> = cellular(cm).interfaces

    private fun cellularAddresses(cm: ConnectivityManager): Set<InetAddress> = cellular(cm).addresses

    private fun isMobileName(name: String, cellular: Set<String>): Boolean =
        name in cellular || mobilePrefixes.any { name.startsWith(it) }

    fun localAddresses(cm: ConnectivityManager): List<LocalAddress> {
        val cellular = cellularInterfaces(cm)
        val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        return interfaces
            .filter { it.isUp && !it.isLoopback && !isMobileName(it.name, cellular) }
            .flatMap { ni ->
                ni.inetAddresses.toList().filterIsInstance<Inet4Address>().map { LocalAddress(ni.name, it.hostAddress ?: "") }
            }
            .filter { it.ip.isNotEmpty() }
            .sortedBy { it.iface }
    }

    fun isPrivate(address: InetAddress): Boolean =
        address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress ||
            (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC)

    fun isLanClient(cm: ConnectivityManager, socket: Socket): Boolean {
        val remote = socket.inetAddress ?: return false
        if (!isPrivate(remote)) return false
        val local = socket.localAddress ?: return false
        if (local.isLoopbackAddress) return true
        if (local in cellularAddresses(cm)) return false
        val name = NetworkInterface.getByInetAddress(local)?.name ?: return false
        return !isMobileName(name, cellularInterfaces(cm))
    }

    fun wifiNetwork(cm: ConnectivityManager): Network? {
        val now = SystemClock.elapsedRealtime()
        wifiSnapshot?.takeIf { now - it.at < CACHE_TTL_MS }?.let { return it.network }
        val network = networks(cm).firstOrNull {
            hasTransport(cm, it, NetworkCapabilities.TRANSPORT_WIFI) && !hasTransport(cm, it, NetworkCapabilities.TRANSPORT_VPN)
        }
        wifiSnapshot = network?.let { WifiSnapshot(it, now) }
        return network
    }

    fun wifiGateway(cm: ConnectivityManager): String? {
        val lp = wifiNetwork(cm)?.let { cm.getLinkProperties(it) } ?: return null
        val gateway = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
        val dhcp = if (Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress else null
        return (gateway ?: dhcp)?.hostAddress
    }
}
