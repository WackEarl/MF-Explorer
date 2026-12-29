/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.testing.TestFileSystem
import java.io.IOException
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpMoveTest {
    private val server = FakeFtpServer()
    private val local = TestFileSystem("test-local")

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.files["/d/a.txt"] = "content".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun moveKeepsTheCopyWhenTheReplyToTheDeleteIsLost() {
        local.directory("/dst")
        // A listing while the file is being deleted fills the attribute cache again.
        server.onDelete = { server.path("/d").newDirectoryStream().close() }
        server.dropDeleteReply = true

        server.path("/d/a.txt").moveTo(local.path("/dst/a.txt"))

        assertEquals("content", local.content("/dst/a.txt"))
        assertFalse("/d/a.txt" in server.files)
        assertEquals(1, server.commands.count { it.startsWith("DELE ") })
    }

    @Test
    fun aRefusedFolderMoveFailsWithoutCopying() {
        server.directories += listOf("/d", "/d/folder")
        server.files["/d/folder/b.txt"] = "content".toByteArray()
        server.onRename = { _, _ -> FakeFtpServer.Rename.REFUSE }

        assertThrows(IOException::class.java) {
            server.path("/d/folder").moveTo(server.path("/d/renamed"))
        }

        val commands = server.commands.toList()
        assertTrue(commands.toString(), commands.any { it.startsWith("RNTO ") })
        assertTrue(
            commands.toString(),
            commands.none { it.startsWith("MKD ") || it.startsWith("RMD ") }
        )
    }
}
