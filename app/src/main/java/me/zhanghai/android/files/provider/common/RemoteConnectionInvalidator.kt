/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.storage.Storage
import me.zhanghai.android.files.util.valueCompat
import java.util.concurrent.Executors
import me.zhanghai.android.files.provider.ftp.client.Client as FtpClient
import me.zhanghai.android.files.provider.sftp.client.Client as SftpClient
import me.zhanghai.android.files.provider.smb.client.Client as SmbClient
import me.zhanghai.android.files.provider.webdav.client.Client as WebDavClient

/**
 * Drops the cached SMB sessions, SFTP clients, idle FTP clients and WebDAV clients when the
 * default network is lost or replaced, and when a storage is edited or removed. Otherwise the
 * next call could keep using a connection of the old network, or one that was opened with the
 * old settings or credentials of a server.
 */
object RemoteConnectionInvalidator {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "RemoteConnectionInvalidator").apply { isDaemon = true }
    }

    @Volatile
    private var defaultNetwork: Network? = null

    private var lastStorages: List<Storage>? = null

    fun register(context: Context) {
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
        connectivityManager.registerDefaultNetworkCallback(
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val previous = defaultNetwork
                    defaultNetwork = network
                    // The first callback only reports the network that is already in use.
                    if (previous != null && previous != network) {
                        invalidateAsync()
                    }
                }

                override fun onLost(network: Network) {
                    if (defaultNetwork == network) {
                        defaultNetwork = null
                    }
                    invalidateAsync()
                }
            }
        )
        Settings.STORAGES.observeForever { storages -> onStoragesChanged(storages) }
    }

    @Synchronized
    internal fun onStoragesChanged(storages: List<Storage>) {
        val previous = lastStorages
        lastStorages = storages
        // Storages do not implement equals, so compare them by identity: a storage that was
        // edited or replaced is a new instance, while a renamed bookmark keeps its instance.
        if (previous != null && (
                previous.size != storages.size ||
                    previous.indices.any { previous[it] !== storages[it] }
                )
        ) {
            invalidateAsync()
        }
    }

    private fun invalidateAsync() {
        executor.execute { invalidate() }
    }

    @Volatile
    internal var invalidationCount = 0
        private set

    internal fun invalidate() {
        ++invalidationCount
        SmbClient.dropCachedSessions()
        SftpClient.dropCachedClients()
        FtpClient.dropIdleClients()
        WebDavClient.dropCachedClients()
    }
}
