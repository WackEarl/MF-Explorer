/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.util.concurrent.ConcurrentHashMap

/**
 * One lock per key, so that connecting to a server that does not answer only holds up callers of
 * that server and not callers of every other server.
 */
internal class AuthorityLocks<K : Any> {
    internal class Entry {
        var users = 0
    }

    private val entries = ConcurrentHashMap<K, Entry>()

    inline fun <T> withLock(key: K, block: () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            return synchronized(entry, block)
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) {
                    entries.remove(key, entry)
                }
            }
        }
    }
}
