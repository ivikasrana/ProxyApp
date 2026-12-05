package com.vik.proxyapp.server

import android.net.Network
import com.vik.proxyapp.proxy.DirectUpstream
import com.vik.proxyapp.proxy.Upstream
import com.vik.proxyapp.proxy.connectFirst
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket

class NetworkUpstream(private val network: () -> Network?) : Upstream {
    override fun connect(host: String, port: Int): Socket {
        val net = network() ?: return DirectUpstream.connect(host, port)
        return connectFirst(net.getAllByName(host), port) { Socket().also(net::bindSocket) }
    }

    override fun resolve(host: String): InetAddress =
        network()?.getByName(host) ?: InetAddress.getByName(host)

    override fun datagram(): DatagramSocket =
        DatagramSocket().also { socket -> network()?.bindSocket(socket) }
}
