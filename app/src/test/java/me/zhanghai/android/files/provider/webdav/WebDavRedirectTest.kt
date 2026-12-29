/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.IOException
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.webdav.client.Authentication
import me.zhanghai.android.files.provider.webdav.client.Authenticator
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The password follows redirects only within the configured server. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavRedirectTest {
    private val server = FakeWebDavServer()
    private val otherServer = FakeWebDavServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                PasswordAuthentication("secret")
        }
        server.requiresAuthentication = true
        otherServer.requiresAuthentication = true
    }

    @After
    fun tearDown() {
        server.close()
        otherServer.close()
    }

    @Test(timeout = TIMEOUT)
    fun thePasswordIsNotSentToAnotherPort() {
        server.redirects = mapOf("/a.txt" to "http://127.0.0.1:${otherServer.port}/a.txt")

        assertThrows(IOException::class.java) { readAttributes() }

        assertEquals(listOf("PROPFIND /a.txt"), otherServer.requests.toList())
        assertEquals(listOf<String?>(null), otherServer.authorizations.toList())
        assertTrue(server.authorizations.any { it != null })
    }

    @Test(timeout = TIMEOUT)
    fun thePasswordIsSentAfterARedirectOnTheSameServer() {
        server.redirects = mapOf("/a.txt" to "/b.txt")
        server.files["/b.txt"] = "content".toByteArray()

        readAttributes()

        assertEquals("PROPFIND /b.txt", server.requests.last())
        assertNotNull(server.authorizations.last())
    }

    private fun readAttributes() {
        server.path("/a.txt").readAttributes(BasicFileAttributes::class.java)
    }

    private companion object {
        const val TIMEOUT = 60_000L
    }
}
