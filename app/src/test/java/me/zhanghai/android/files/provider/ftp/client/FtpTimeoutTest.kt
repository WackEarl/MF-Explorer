/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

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
import java.net.URI
import kotlin.concurrent.thread

/** Architecture review B-1: an FTP server that never answers must not block a call forever. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpTimeoutTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
    }

    @Test
    fun aServerThatNeverAnswersTheGreetingFailsInsteadOfBlockingForever() {
        StallingServer().use { server ->
            val path = Paths.get(URI("ftp://u@127.0.0.1:${server.port}/x")) as Client.Path
            var failure: Throwable? = null
            val call = thread(isDaemon = true) {
                try {
                    Client.createDirectory(path)
                } catch (e: Throwable) {
                    failure = e
                }
            }

            call.join(45_000)

            val blocked = call.isAlive
            assertFalse("the call to a silent FTP server was still blocked after 45 s", blocked)
            assertTrue("expected an I/O failure, got $failure", failure is java.io.IOException)
        }
    }
}
