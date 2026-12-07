/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import me.zhanghai.android.files.util.LogRedaction

/** What the network events change in the NFS client. */
internal interface NfsNetworkListener {
    /** Ends the sessions that ran over a lost network, see [Client.abortSessions]. */
    fun abortSessions(remainingAddresses: List<ByteArray>?)

    /** The default network was lost or replaced. */
    fun onNetworkChanged()

    /** Runs the deletes that waited for the server, see [Client.deletePendingNow]. */
    fun deletePendingNow()
}

/**
 * Watches the default network and hands the events to [listener], one at a time and in order,
 * on workers of its own. The only owner of the callbacks and of the worker threads: [start]
 * registers them, [stop] unregisters them and ends the threads.
 *
 * [workerName] and [deleterName] name the threads.
 */
internal class NfsNetworkWatcher(
    private val listener: NfsNetworkListener,
    workerName: String = "NfsNetworkMonitor",
    deleterName: String = "NfsPendingDeletes"
) {
    private companion object {
        private const val TAG = "NfsNetworkMonitor"
    }

    // Unknown until started: never block calls on that.
    @Volatile
    private var state = NetworkState(true)

    @Volatile
    private var connectivityManager: ConnectivityManager? = null

    /** Guarded by this. */
    private var callbacks: List<ConnectivityManager.NetworkCallback> = emptyList()

    /**
     * Retiring a context can block on its lock or on libnfs, and the callbacks of every app
     * component share one ConnectivityThread. One worker keeps that thread free and the
     * network events in order.
     */
    private val worker = Worker(workerName)

    /**
     * Pending deletes can wait for a mount and an RPC. Their own worker, so they do not hold up
     * the next network event.
     */
    private val deleter = Worker(deleterName)

    private val pendingDeletesScheduled = AtomicBoolean()

    /**
     * False only while Android reports no default network. A missed or late callback must not
     * keep calls failing once a network is back (rc2 finding B3), so an offline state is checked
     * against the active network before a call is failed for it.
     */
    val isNetworkAvailable: Boolean
        get() {
            val state = state
            if (state.isAvailable) {
                return true
            }
            val active = try {
                connectivityManager?.activeNetwork
            } catch (e: SecurityException) {
                Log.w(TAG, "Cannot read the active network", LogRedaction.copyForLog(e))
                return true
            }
            if (state.confirm(active)) {
                Log.i(TAG, "A network is active although no callback said so")
                onNetworkChanged(available = true)
            }
            return state.isAvailable
        }

    /** Registers the network callbacks. Replaces an earlier [start] instead of adding to it. */
    @Synchronized
    fun start(context: Context) {
        stop()
        worker.open()
        deleter.open()
        val connectivityManager = context.getSystemService(ConnectivityManager::class.java)
            ?: return
        val newState = try {
            NetworkState(connectivityManager.activeNetwork != null)
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot read the active network", LogRedaction.copyForLog(e))
            return
        }
        state = newState
        this.connectivityManager = connectivityManager
        val defaultCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (newState.onAvailable(network)) {
                    Log.i(TAG, "Default network changed, dropping idle NFS contexts")
                    onNetworkChanged(available = true)
                }
            }

            override fun onLost(network: Network) {
                if (newState.onLost(network)) {
                    Log.i(TAG, "Default network lost, dropping idle NFS contexts")
                    onNetworkChanged(available = false, lost = network)
                }
            }
        }
        try {
            connectivityManager.registerDefaultNetworkCallback(defaultCallback)
        } catch (e: RuntimeException) {
            // SecurityException or too many callbacks: keep the old behavior.
            Log.w(TAG, "Cannot watch the default network", LogRedaction.copyForLog(e))
            this.connectivityManager = null
            state = NetworkState(true)
            return
        }
        callbacks = listOf(defaultCallback)
        // A network that is not the default one can carry a session too, e.g. a NAS on a
        // Wi-Fi without internet while mobile data is the default network. Its loss ends
        // only the sessions bound to it.
        val otherCallback = object : ConnectivityManager.NetworkCallback() {
            override fun onLost(network: Network) {
                worker.execute { abortSessionsOf(network) }
            }
        }
        try {
            connectivityManager.registerNetworkCallback(
                NetworkRequest.Builder()
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build(),
                otherCallback
            )
            callbacks = listOf(defaultCallback, otherCallback)
        } catch (e: RuntimeException) {
            // Sessions on a lost non-default network then wait for the RPC timeout as before.
            Log.w(TAG, "Cannot watch all networks", LogRedaction.copyForLog(e))
        }
    }

    /**
     * Unregisters the callbacks and ends the worker threads once their queued events are done.
     * Calls fail or succeed without a network check from now on, until the next [start].
     */
    @Synchronized
    fun stop() {
        val connectivityManager = connectivityManager
        if (connectivityManager != null) {
            for (callback in callbacks) {
                try {
                    connectivityManager.unregisterNetworkCallback(callback)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Cannot stop watching the network", LogRedaction.copyForLog(e))
                }
            }
        }
        callbacks = emptyList()
        this.connectivityManager = null
        state = NetworkState(true)
        worker.close()
        deleter.close()
        pendingDeletesScheduled.set(false)
    }

    /**
     * Local addresses of the networks that are up, without [lost], or null if they cannot be
     * read. The lost network can still be listed right after its onLost.
     */
    private fun remainingAddresses(lost: Network?): List<ByteArray>? {
        val connectivityManager = connectivityManager ?: return null
        return try {
            @Suppress("DEPRECATION")
            connectivityManager.allNetworks
                .filter { it != lost }
                .flatMap { network ->
                    connectivityManager.getLinkProperties(network)?.linkAddresses.orEmpty()
                        .map { it.address.address }
                }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot read the remaining networks", LogRedaction.copyForLog(e))
            null
        }
    }

    /** Ends the sessions that ran over [lost]. Runs on [worker]. */
    private fun abortSessionsOf(lost: Network?) {
        try {
            listener.abortSessions(remainingAddresses(lost))
        } catch (e: RuntimeException) {
            Log.e(TAG, "Ending the NFS sessions of a lost network failed", LogRedaction.copyForLog(e))
        }
    }

    private fun onNetworkChanged(available: Boolean, lost: Network? = null) {
        worker.execute {
            if (!available) {
                // First, so that a destroy below does not wait for a dead socket either.
                abortSessionsOf(lost)
            }
            try {
                listener.onNetworkChanged()
            } catch (e: RuntimeException) {
                Log.e(TAG, "Handling a network change failed", LogRedaction.copyForLog(e))
            }
            if (available) {
                // Partial files of a copy that lost the connection go now, on the new network,
                // not only with the next call on that server (rc2 finding B5a).
                schedulePendingDeletes()
            }
        }
    }

    /**
     * Runs [NfsNetworkListener.deletePendingNow] on its own worker. Also for a delete that was
     * deferred after the network had already come back, which no network event would run any
     * more. Requests while one is queued are merged.
     */
    fun schedulePendingDeletes() {
        if (!pendingDeletesScheduled.compareAndSet(false, true)) {
            return
        }
        val queued = deleter.execute {
            pendingDeletesScheduled.set(false)
            try {
                listener.deletePendingNow()
            } catch (e: RuntimeException) {
                Log.e(TAG, "Running pending NFS deletes failed", LogRedaction.copyForLog(e))
            }
        }
        if (!queued) {
            pendingDeletesScheduled.set(false)
        }
    }

    /**
     * One thread that runs its tasks in order. The thread is created by the first task and
     * ends when idle, so a process that no longer gets network events holds none; [close] ends
     * it right away. A closed worker drops tasks until [open].
     */
    private class Worker(private val name: String) {
        private var executor: ExecutorService? = null
        private var closed = false

        @Synchronized
        fun execute(task: Runnable): Boolean {
            if (closed) {
                return false
            }
            val executor = executor ?: newExecutor().also { executor = it }
            return try {
                executor.execute(task)
                true
            } catch (e: RejectedExecutionException) {
                false
            }
        }

        @Synchronized
        fun open() {
            closed = false
        }

        /** Queued tasks still run, then the thread ends. */
        @Synchronized
        fun close() {
            closed = true
            executor?.shutdown()
            executor = null
        }

        private fun newExecutor(): ExecutorService =
            // No core thread and one maximum: with an unbounded queue that is a single thread
            // that is only there while there is work.
            ThreadPoolExecutor(
                0, 1, IDLE_SECONDS, TimeUnit.SECONDS, LinkedBlockingQueue()
            ) { runnable -> Thread(runnable, name).apply { isDaemon = true } }

        private companion object {
            private const val IDLE_SECONDS = 10L
        }
    }
}
