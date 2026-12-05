package com.vik.proxyapp

import android.content.Context
import androidx.core.content.edit
import com.vik.proxyapp.proxy.PairInfo
import com.vik.proxyapp.proxy.ShareMode
import java.security.SecureRandom

class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("proxyapp", Context.MODE_PRIVATE)

    var httpPort: Int
        get() = sp.getInt("httpPort", 8080)
        set(value) = sp.edit { putInt("httpPort", value) }

    var socksPort: Int
        get() = sp.getInt("socksPort", 1080)
        set(value) = sp.edit { putInt("socksPort", value) }

    var useCellular: Boolean
        get() = sp.getBoolean("useCellular", true)
        set(value) = sp.edit { putBoolean("useCellular", value) }

    var localHotspot: Boolean
        get() = sp.getBoolean("localHotspot", false)
        set(value) = sp.edit { putBoolean("localHotspot", value) }

    var shareMode: ShareMode
        get() = ShareMode.of(sp.getString("shareMode", null))
        set(value) = sp.edit { putString("shareMode", value.id) }

    var requirePairing: Boolean
        get() = sp.getBoolean("requirePairing", false)
        set(value) = sp.edit { putBoolean("requirePairing", value) }

    val pairKey: String
        get() = sp.getString("pairKey", null) ?: newKey().also { key -> sp.edit { putString("pairKey", key) } }

    fun resetPairKey() = sp.edit { putString("pairKey", newKey()) }

    var paired: PairInfo?
        get() = sp.getString("paired", null)?.let(PairInfo::parseUri)
        set(value) = sp.edit { putString("paired", value?.toUri()) }

    var lastAddress: String
        get() = sp.getString("lastAddress", "") ?: ""
        set(value) = sp.edit { putString("lastAddress", value) }

    private fun newKey(): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        val random = SecureRandom()
        return (1..10).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }
}
