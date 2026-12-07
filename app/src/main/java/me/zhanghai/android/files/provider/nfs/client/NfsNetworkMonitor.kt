/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.content.Context

/**
 * Drops idle NFS contexts when the default network is lost or replaced, so the next call mounts
 * on the current network instead of waiting out a timeout on a socket of the old one. Also lets
 * a call fail at once while there is no network at all. The process-wide [NfsNetworkWatcher]
 * wired to [Client].
 */
internal object NfsNetworkMonitor {
    private val watcher = NfsNetworkWatcher(object : NfsNetworkListener {
        override fun abortSessions(remainingAddresses: List<ByteArray>?) =
            Client.abortSessions(remainingAddresses)

        override fun onNetworkChanged() = Client.onNetworkChanged()

        override fun deletePendingNow() = Client.deletePendingNow()
    })

    /** See [NfsNetworkWatcher.isNetworkAvailable]. */
    val isNetworkAvailable: Boolean
        get() = watcher.isNetworkAvailable

    /** Starts watching; a second call replaces the first instead of adding callbacks. */
    fun register(context: Context) {
        watcher.start(context)
    }

    /** See [NfsNetworkWatcher.schedulePendingDeletes]. */
    fun schedulePendingDeletes() {
        watcher.schedulePendingDeletes()
    }
}
