package com.vik.proxyapp.proxy

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class Traffic {
    val up = AtomicLong()
    val down = AtomicLong()
    val active = AtomicInteger()
    val total = AtomicLong()
    val clients = ConcurrentHashMap<String, Long>()

    fun recentClients(windowMs: Long): List<String> {
        val cutoff = System.currentTimeMillis() - windowMs
        clients.entries.removeIf { it.value < cutoff }
        return clients.keys.sorted()
    }
}
