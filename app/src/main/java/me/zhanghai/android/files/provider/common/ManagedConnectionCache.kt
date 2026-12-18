/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.channels.SeekableByteChannel
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Caches remote connections by key with reference-counted leases.
 *
 * Connections are created outside the lock of the cache, under a lock per key, so that creating a
 * connection to a server that does not answer only holds up callers of that server and not callers
 * of every other server.
 *
 * Calling [dropAll] removes all entries from the cache and immediately closes idle connections,
 * while connections that are currently in use stay open until their last active [Lease] is closed.
 */
internal class ManagedConnectionCache<K : Any, V : Any>(
    private val isOpen: (V) -> Boolean,
    private val close: (V) -> Unit
) {
    internal class Entry<V : Any>(
        val value: V,
        var activeCount: Int = 0,
        var retired: Boolean = false
    )

    inner class Lease internal constructor(private val entry: Entry<V>) : AutoCloseable {
        val value: V
            get() = entry.value

        private val released = AtomicBoolean(false)

        override fun close() {
            if (released.compareAndSet(false, true)) {
                release(entry)
            }
        }
    }

    private val entries = mutableMapOf<K, Entry<V>>()

    private val keyLocks = AuthorityLocks<K>()

    fun acquire(key: K, create: () -> V): Lease = keyLocks.withLock(key) {
        var staleToClose: V? = null
        val existing = try {
            synchronized(entries) {
                val cached = entries[key]
                when {
                    cached == null -> null
                    isOpen(cached.value) -> {
                        cached.activeCount += 1
                        cached
                    }
                    else -> {
                        entries -= key
                        cached.retired = true
                        if (cached.activeCount == 0) {
                            staleToClose = cached.value
                        }
                        null
                    }
                }
            }
        } finally {
            staleToClose?.let(close)
        }
        if (existing != null) {
            return@withLock Lease(existing)
        }
        // Outside the lock of the entries: another key can be looked up and created meanwhile.
        val created = Entry(create(), activeCount = 1)
        synchronized(entries) {
            entries[key] = created
        }
        Lease(created)
    }

    inline fun <R> use(key: K, noinline create: () -> V, block: (V) -> R): R =
        acquire(key, create).use { block(it.value) }

    fun dropAll() {
        val idleToClose = synchronized(entries) {
            val dropped = entries.values.toList()
            entries.clear()
            dropped.mapNotNull { entry ->
                entry.retired = true
                if (entry.activeCount == 0) entry.value else null
            }
        }
        idleToClose.forEach(close)
    }

    private fun release(entry: Entry<V>) {
        val shouldClose = synchronized(entries) {
            entry.activeCount -= 1
            entry.retired && entry.activeCount == 0
        }
        if (shouldClose) {
            close(entry.value)
        }
    }
}

internal class ReleasingSeekableByteChannel(
    private val delegate: SeekableByteChannel,
    private val onClose: () -> Unit
) : SeekableByteChannel by delegate {
    private val closed = AtomicBoolean(false)

    override fun close() {
        try {
            delegate.close()
        } finally {
            if (closed.compareAndSet(false, true)) {
                onClose()
            }
        }
    }
}
