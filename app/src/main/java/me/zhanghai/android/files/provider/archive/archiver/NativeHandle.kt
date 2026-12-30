/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.IOException

/**
 * Frees a native object exactly once, and never while a call is using it. [close] does not wait for
 * a running call (a read over the network can take long): the last one to finish frees the object.
 */
internal class NativeHandle(private val free: () -> Unit) {
    private var users = 0
    private var isClosed = false

    @Throws(IOException::class)
    fun <T> use(block: () -> T): T {
        synchronized(this) {
            if (isClosed) {
                throw IOException("The archive is closed")
            }
            ++users
        }
        try {
            return block()
        } finally {
            val isLast = synchronized(this) { --users == 0 && isClosed }
            if (isLast) {
                free()
            }
        }
    }

    fun close() {
        val isUnused = synchronized(this) {
            if (isClosed) {
                return
            }
            isClosed = true
            users == 0
        }
        if (isUnused) {
            free()
        }
    }
}
