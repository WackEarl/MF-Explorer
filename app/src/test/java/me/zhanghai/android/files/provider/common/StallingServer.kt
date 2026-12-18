/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A local server that accepts connections and then neither answers nor closes them. */
class StallingServer : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val accepted = CountDownLatch(1)
    private val sockets = mutableListOf<Socket>()

    val port: Int
        get() = server.localPort

    init {
        Thread {
            try {
                while (true) {
                    val socket = server.accept()
                    synchronized(sockets) { sockets += socket }
                    accepted.countDown()
                }
            } catch (e: Exception) {
                // Closed.
            }
        }.apply { isDaemon = true }.start()
    }

    fun awaitAccepted(timeoutMillis: Long): Boolean =
        accepted.await(timeoutMillis, TimeUnit.MILLISECONDS)

    override fun close() {
        server.close()
        synchronized(sockets) { sockets.forEach { it.close() } }
    }
}
