package com.vik.proxyapp.client

import android.content.Context
import android.net.ConnectivityManager
import com.vik.proxyapp.Net
import com.vik.proxyapp.proxy.HostPort
import com.vik.proxyapp.proxy.HttpProxy
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ShareMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

sealed interface FindResult {
    data class Found(val pair: PairInfo) : FindResult
    data object NeedsKey : FindResult
    data class Failed(val message: String) : FindResult
}

object Discovery {
    private const val DEFAULT_PORT = 8080

    suspend fun find(context: Context, typed: String): FindResult = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val network = Net.wifiNetwork(cm) ?: return@withContext FindResult.Failed("Join the sharing phone's Wi-Fi first")
        val text = typed.trim().ifEmpty { Net.wifiGateway(cm) ?: "" }
        val target = HostPort.parse(text, DEFAULT_PORT) ?: return@withContext FindResult.Failed("Server not found")
        try {
            val url = URL("http", target.host, target.port, HttpProxy.INFO_PATH)
            val connection = network.openConnection(url) as HttpURLConnection
            connection.connectTimeout = 4000
            connection.readTimeout = 4000
            val body = try {
                if (connection.responseCode != 200) throw IOException("No ProxyApp server there")
                connection.inputStream.bufferedReader().readText()
            } finally {
                connection.disconnect()
            }
            val json = JSONObject(body)
            if (json.optString("app") != "proxyapp") throw IOException("No ProxyApp server there")
            if (json.optBoolean("auth")) return@withContext FindResult.NeedsKey
            FindResult.Found(
                PairInfo(
                    host = target.host,
                    httpPort = json.getInt("http"),
                    socksPort = json.getInt("socks"),
                    mode = ShareMode.of(json.optString("mode")),
                    key = null,
                ),
            )
        } catch (e: Exception) {
            FindResult.Failed("Server not found at ${target.host}:${target.port} (${e.message ?: e.javaClass.simpleName})")
        }
    }
}
