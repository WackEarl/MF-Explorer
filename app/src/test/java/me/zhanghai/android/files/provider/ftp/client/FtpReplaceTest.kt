/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.LinkOption
import java8.nio.file.StandardCopyOption
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.moveTo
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

/** Replacing a file on the same server, see FtpCopyMove. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpReplaceTest {
    private val server = FakeFtpServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.files[SOURCE] = "new".toByteArray()
        server.files[TARGET] = "old".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun failedUploadKeepsTheOldTarget() {
        server.uploadReply = "452 Out of space"

        assertThrows(IOException::class.java) { copy() }

        assertUnchanged()
    }

    @Test
    fun abortedDownloadKeepsTheOldTarget() {
        server.downloadLimit = 1
        server.downloadReply = FakeFtpServer.TRANSFER_ABORTED

        assertThrows(IOException::class.java) { copy() }

        assertUnchanged()
    }

    @Test
    fun copyReplacesByRenaming() {
        copy()

        assertEquals("new", content(TARGET))
        assertEquals("new", content(SOURCE))
        assertNoTemporaryFile()
        assertFalse("DELE $TARGET" in server.commands)
    }

    @Test
    fun moveReplacesByRenaming() {
        move()

        assertMoved()
        assertFalse("DELE $TARGET" in server.commands)
    }

    @Test
    fun copyMovesTheTargetAsideIfTheServerDoesNotReplace() {
        server.refuseRenameOntoExisting = true

        copy()

        assertEquals("new", content(TARGET))
        assertNoTemporaryFile()
    }

    @Test
    fun moveMovesTheTargetAsideIfTheServerDoesNotReplace() {
        server.refuseRenameOntoExisting = true

        move()

        assertMoved()
        assertFalse(server.commands.any { it.startsWith("RETR ") })
    }

    @Test
    fun atomicMoveReplacesIfTheServerDoesNotReplace() {
        server.refuseRenameOntoExisting = true

        move(StandardCopyOption.ATOMIC_MOVE)

        assertMoved()
    }

    @Test
    fun copyKeepsTheOldTargetIfEveryRenameIsRefused() {
        server.onRename = { _, _ -> FakeFtpServer.Rename.REFUSE }

        assertThrows(IOException::class.java) { copy() }

        assertUnchanged()
    }

    @Test
    fun copyPutsTheOldTargetBackIfTheSecondRenameIsRefused() {
        server.refuseRenameOntoExisting = true
        val renamesOntoTarget = AtomicInteger()
        server.onRename = { _, to ->
            if (to == TARGET && renamesOntoTarget.incrementAndGet() == 2) {
                FakeFtpServer.Rename.REFUSE
            } else {
                FakeFtpServer.Rename.PERFORM
            }
        }

        assertThrows(IOException::class.java) { copy() }

        assertUnchanged()
    }

    @Test
    fun moveKeepsBothIfTheReplyToTheSecondRenameIsLost() {
        server.refuseRenameOntoExisting = true
        val renamesOntoTarget = AtomicInteger()
        server.onRename = { _, to ->
            if (to == TARGET && renamesOntoTarget.incrementAndGet() == 2) {
                FakeFtpServer.Rename.PERFORM_AND_DROP_REPLY
            } else {
                FakeFtpServer.Rename.PERFORM
            }
        }

        assertThrows(IOException::class.java) { move() }

        val contents = server.files.values.map { it.decodeToString() }
        assertTrue("new" in contents)
        assertTrue("old" in contents)
    }

    @Test
    fun moveNeverLosesTheSourceIfTheReplyToMovingAsideIsLost() {
        server.refuseRenameOntoExisting = true
        val renamesOfTarget = AtomicInteger()
        server.onRename = { from, _ ->
            if (from == TARGET && renamesOfTarget.incrementAndGet() == 1) {
                FakeFtpServer.Rename.PERFORM_AND_DROP_REPLY
            } else {
                FakeFtpServer.Rename.PERFORM
            }
        }

        move()

        assertMoved()
    }

    @Test
    fun copyingASymbolicLinkKeepsTheOldTarget() {
        server.hasMlst = false
        server.files.remove(SOURCE)
        server.symbolicLinks[SOURCE] = "c.txt"

        assertThrows(UnsupportedOperationException::class.java) {
            server.path(SOURCE).copyTo(
                server.path(TARGET), StandardCopyOption.REPLACE_EXISTING,
                LinkOption.NOFOLLOW_LINKS
            )
        }

        assertEquals("old", content(TARGET))
        assertFalse(server.commands.any { it.startsWith("DELE ") || it.startsWith("RNFR ") })
    }

    @Test
    fun refusedDirectoryPutsTheOldFileBack() {
        server.files.remove(SOURCE)
        server.directories += SOURCE
        server.mkdReply = "550 Not allowed"

        assertThrows(IOException::class.java) { copy() }

        assertEquals("old", content(TARGET))
        assertNoTemporaryFile()
    }

    @Test
    fun copyWithoutATargetWritesItDirectly() {
        server.files.remove(TARGET)

        copy()

        assertEquals("new", content(TARGET))
        assertTrue("STOR $TARGET" in server.commands)
        assertFalse(server.commands.any { it.startsWith("RNFR ") })
    }

    private fun copy() {
        server.path(SOURCE).copyTo(server.path(TARGET), StandardCopyOption.REPLACE_EXISTING)
    }

    private fun move(vararg options: StandardCopyOption) {
        server.path(SOURCE).moveTo(
            server.path(TARGET), StandardCopyOption.REPLACE_EXISTING, *options
        )
    }

    private fun content(path: String): String? = server.files[path]?.decodeToString()

    private fun assertUnchanged() {
        assertEquals("old", content(TARGET))
        assertEquals("new", content(SOURCE))
        assertNoTemporaryFile()
    }

    private fun assertMoved() {
        assertEquals("new", content(TARGET))
        assertFalse(SOURCE in server.files)
        assertNoTemporaryFile()
    }

    private fun assertNoTemporaryFile() {
        assertEquals(emptyList<String>(), server.files.keys.filter { "mftmp" in it })
    }

    private companion object {
        const val SOURCE = "/d/a.txt"
        const val TARGET = "/d/b.txt"
    }
}
