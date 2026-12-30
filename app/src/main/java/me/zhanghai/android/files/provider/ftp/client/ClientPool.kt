/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * The idle clients per authority. A pooled client is checked before it is handed out again: one
 * that lost its connection is only disconnected, one that does not answer is closed, and the
 * client released last is tried first. Without a usable pooled client a new one is created.
 *
 * At most [maxIdlePerKey] idle clients are kept per authority, and a client that has been idle for
 * [idleTimeoutMillis] is closed, also when nobody asks for a client in the meantime.
 */
internal class ClientPool<K : Any, C : Any>(
    private val isConnected: (C) -> Boolean,
    private val disconnect: (C) -> Unit,
    /** Whether the server still answers, e.g. to a NOOP. */
    private val isAlive: (C) -> Boolean,
    private val close: (C) -> Unit,
    private val maxIdlePerKey: Int = DEFAULT_MAX_IDLE_PER_KEY,
    private val idleTimeoutMillis: Long = DEFAULT_IDLE_TIMEOUT_MILLIS,
    private val clock: () -> Long = System::nanoTime
) {
    private class Idle<C>(val client: C, val sinceNanos: Long)

    private val clients = mutableMapOf<K, MutableList<Idle<C>>>()

    private var eviction: ScheduledFuture<*>? = null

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

    private fun poll(key: K): C? {
        val expired = mutableListOf<C>()
        val client = synchronized(clients) {
            evictExpiredLocked(expired)
            val pooledClients = clients[key] ?: return@synchronized null
            pooledClients.removeLastOrNull()?.client.also {
                if (pooledClients.isEmpty()) {
                    clients -= key
                }
            }
        }
        expired.forEach(close)
        return client
    }

    fun release(key: K, client: C) {
        if (!isConnected(client)) {
            disconnect(client)
            return
        }
        val toClose = mutableListOf<C>()
        synchronized(clients) {
            evictExpiredLocked(toClose)
            val pooledClients = clients.getOrPut(key) { mutableListOf() }
            pooledClients += Idle(client, clock())
            while (pooledClients.size > maxIdlePerKey) {
                toClose += pooledClients.removeAt(0).client
            }
            scheduleEvictionLocked()
        }
        toClose.forEach(close)
    }

    /** Closes the clients that have been idle for at least [idleTimeoutMillis]. */
    fun evictExpired() {
        val expired = mutableListOf<C>()
        synchronized(clients) {
            evictExpiredLocked(expired)
            eviction?.cancel(false)
            eviction = null
            if (clients.isNotEmpty()) {
                scheduleEvictionLocked()
            }
        }
        expired.forEach(close)
    }

    private fun evictExpiredLocked(expired: MutableList<C>) {
        val now = clock()
        val iterator = clients.entries.iterator()
        while (iterator.hasNext()) {
            val pooledClients = iterator.next().value
            pooledClients.removeAll { idle ->
                (now - idle.sinceNanos >= TimeUnit.MILLISECONDS.toNanos(idleTimeoutMillis))
                    .also { if (it) expired += idle.client }
            }
            if (pooledClients.isEmpty()) {
                iterator.remove()
            }
        }
    }

    private fun scheduleEvictionLocked() {
        if (eviction?.isDone != false) {
            eviction = scheduler.schedule(
                { evictExpired() }, idleTimeoutMillis, TimeUnit.MILLISECONDS
            )
        }
    }

    /** Closes every idle client. Clients that are in use are not affected. */
    fun clear() {
        val pooled = synchronized(clients) {
            clients.values.flatten().also { clients.clear() }
        }
        pooled.forEach { close(it.client) }
    }

    internal fun pooledCount(key: K): Int = synchronized(clients) { clients[key]?.size ?: 0 }

    companion object {
        const val DEFAULT_MAX_IDLE_PER_KEY = 4
        const val DEFAULT_IDLE_TIMEOUT_MILLIS = 90_000L

        private val scheduler: ScheduledExecutorService by lazy {
            Executors.newSingleThreadScheduledExecutor { runnable ->
                Thread(runnable, "FtpClientPoolEviction").apply { isDaemon = true }
            }
        }
    }
}
