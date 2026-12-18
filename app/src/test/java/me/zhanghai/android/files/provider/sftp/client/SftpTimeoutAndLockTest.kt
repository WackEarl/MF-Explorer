/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.sftp.client

import java8.nio.file.Paths
import net.schmizz.sshj.sftp.FileAttributes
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

/**
 * Architecture review B-1: an SFTP server that never answers must not block a call forever, and
 * must not block calls to other servers either.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SftpTimeoutAndLockTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority) = PasswordAuthentication("pw")
        }
    }

    private fun path(port: Int) = Paths.get(URI("sftp://u@127.0.0.1:$port/x")) as Client.Path

    private fun mkdir(port: Int): Thread = thread(isDaemon = true) {
        try {
            Client.mkdir(path(port), FileAttributes.EMPTY)
        } catch (e: Throwable) {
            // Expected: the server does not speak SSH or refuses the connection.
        }
    }

    @Test
    fun aServerThatNeverAnswersFailsInsteadOfBlockingForever() {
        StallingServer().use { server ->
            val call = mkdir(server.port)

            call.join(45_000)

            assertFalse("the call to a silent SFTP server was still blocked after 45 s", call.isAlive)
        }
    }

    @Test
    fun aSilentServerDoesNotBlockCallsToAnotherServer() {
        val closedPort = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        StallingServer().use { server ->
            val stalled = mkdir(server.port)
            assertTrue("the silent server did not get the connection", server.awaitAccepted(10_000))

            val other = mkdir(closedPort)
            other.join(10_000)

            assertFalse(
                "a call to another SFTP server waited for the silent one", other.isAlive
            )
            stalled.join(45_000)
        }
    }
}
