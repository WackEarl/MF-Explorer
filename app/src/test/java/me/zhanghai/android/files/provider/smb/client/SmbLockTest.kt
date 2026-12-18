/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.smb.client

import java8.nio.file.Paths
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.StallingServer
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import kotlin.concurrent.thread

/** Architecture review B-1: an SMB server that does not answer must not block other servers. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SmbLockTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
    }

    private fun list(port: Int): Thread = thread(isDaemon = true) {
        try {
            Client.openDirectoryIterator(
                Paths.get(URI("smb://u@127.0.0.1:$port/share")) as Client.Path
            ).close()
        } catch (e: Throwable) {
            // Expected: the server does not speak SMB or refuses the connection.
        }
    }

    @Test
    fun aSilentServerDoesNotBlockCallsToAnotherServer() {
        val closedPort = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        StallingServer().use { server ->
            val stalled = list(server.port)
            assertTrue("the silent server did not get the connection", server.awaitAccepted(10_000))

            val other = list(closedPort)
            other.join(10_000)

            assertFalse("a call to another SMB server waited for the silent one", other.isAlive)
            // Let the stalled call end before the server goes away.
            stalled.join(70_000)
        }
    }
}
