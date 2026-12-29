/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.IOException
import java8.nio.file.Path
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.webdav.client.Authentication
import me.zhanghai.android.files.provider.webdav.client.Authenticator
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A folder whose rename fails must not be replaced by an empty copy and then deleted. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavFolderMoveTest {
    private val server = FakeWebDavServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getAuthentication(authority: Authority): Authentication =
                NoneAuthentication
        }
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun aRefusedFolderMoveFails() {
        server.move = FakeWebDavServer.Move.REFUSE

        assertThrows(IOException::class.java) { moveFolder() }

        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aFolderMoveWithALostConnectionFails() {
        server.move = FakeWebDavServer.Move.DROP

        assertThrows(IOException::class.java) { moveFolder() }

        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aFolderIsMovedByRenamingIt() {
        moveFolder()

        assertTrue(server.requests.toString(), "MOVE /src/" in server.requests)
        assertNothingCopiedOrDeleted()
    }

    @Test
    fun aRefusedFileMoveStillFallsBackToCopying() {
        server.move = FakeWebDavServer.Move.REFUSE

        server.path("/a.txt").moveTo(server.path("/b.txt"))

        val changes = server.requests.filterNot { it.startsWith("PROPFIND ") }
        assertEquals(
            listOf("MOVE /a.txt", "GET /a.txt", "PUT /b.txt", "DELETE /a.txt"), changes
        )
    }

    private fun moveFolder() {
        server.path("/src").moveTo(server.path("/dst"))
    }

    private fun assertNothingCopiedOrDeleted() {
        val requests = server.requests
        assertTrue(
            requests.toString(),
            requests.none { it.startsWith("MKCOL ") || it.startsWith("DELETE ") }
        )
    }
}
