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

    fun acquire(key: K, create: () -> V): Lease {
        var staleToClose: V? = null
        val entry = try {
            synchronized(entries) {
                val existing = entries[key]
                if (existing != null) {
                    if (isOpen(existing.value)) {
                        existing.activeCount += 1
                        return@synchronized existing
                    }
                    entries -= key
                    existing.retired = true
                    if (existing.activeCount == 0) {
                        staleToClose = existing.value
                    }
                }
                val created = Entry(create(), activeCount = 1)
                entries[key] = created
                created
            }
        } finally {
            staleToClose?.let(close)
        }
        return Lease(entry)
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
