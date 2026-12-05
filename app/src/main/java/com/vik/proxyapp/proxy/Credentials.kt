package com.vik.proxyapp.proxy

import java.security.MessageDigest
import java.util.Base64

data class Credentials(val user: String, val password: String) {
    fun basic(): String = "Basic " + Base64.getEncoder().encodeToString("$user:$password".toByteArray(Charsets.UTF_8))

    fun matches(otherUser: String, otherPassword: String): Boolean =
        sameBytes(user, otherUser) and sameBytes(password, otherPassword)

    fun matchesBasic(header: String?): Boolean {
        if (header == null || !header.startsWith("Basic ", ignoreCase = true)) return false
        val decoded = try {
            String(Base64.getDecoder().decode(header.substring(6).trim()), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) {
            return false
        }
        return sameBytes(decoded, "$user:$password")
    }

    private fun sameBytes(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}
