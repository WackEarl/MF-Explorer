/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java.io.IOException

/**
 * The idle clients per authority. A pooled client is checked before it is handed out again: one
 * that lost its connection is only disconnected, one that does not answer is closed, and the
 * client released last is tried first. Without a usable pooled client a new one is created.
 */
internal class ClientPool<K : Any, C : Any>(
    private val isConnected: (C) -> Boolean,
    private val disconnect: (C) -> Unit,
    /** Whether the server still answers, e.g. to a NOOP. */
    private val isAlive: (C) -> Boolean,
    private val close: (C) -> Unit
) {
    private val clients = mutableMapOf<K, MutableList<C>>()

    @Throws(IOException::class)
    fun acquire(key: K, create: () -> C): C {
        while (true) {
            val client = poll(key) ?: break
            if (!isConnected(client)) {
                disconnect(client)
                continue
            }
            if (!isAlive(client)) {
                close(client)
                continue
            }
            return client
        }
        return create()
    }

    private fun poll(key: K): C? =
        synchronized(clients) {
            val pooledClients = clients[key] ?: return null
            pooledClients.removeLastOrNull().also {
                if (pooledClients.isEmpty()) {
                    clients -= key
                }
            }
        }

    fun release(key: K, client: C) {
        if (!isConnected(client)) {
            disconnect(client)
            return
        }
        // FIXME: Disconnect clients based on time.
        synchronized(clients) {
            clients.getOrPut(key) { mutableListOf() } += client
        }
    }

    /** Closes every idle client. Clients that are in use are not affected. */
    fun clear() {
        val pooled = synchronized(clients) {
            clients.values.flatten().also { clients.clear() }
        }
        pooled.forEach(close)
    }

    internal fun pooledCount(key: K): Int = synchronized(clients) { clients[key]?.size ?: 0 }
}
