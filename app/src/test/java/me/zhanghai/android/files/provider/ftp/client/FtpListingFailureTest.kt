/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.FileAlreadyExistsException
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.copyTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/** A refused or aborted listing must not pass for an empty folder or a missing file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpListingFailureTest {
    private val server = FakeFtpServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.files[FILE] = "content".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
        Client.dropIdleClients()
    }

    private fun path(path: String) = server.path(path) as Client.Path

    private fun list(directory: String) = Client.listDirectory(path(directory))

    private fun assertRefused(hasMlst: Boolean) {
        server.hasMlst = hasMlst
        server.listReply = "550 Not allowed"

        assertThrows(IOException::class.java) { list("/d") }
    }

    @Test
    fun aRefusedListingIsAnError() {
        assertRefused(true)
    }

    @Test
    fun aRefusedListingIsAnErrorWithoutMlst() {
        assertRefused(false)
    }

    private fun assertAbortedAndNotCached(hasMlst: Boolean) {
        server.hasMlst = hasMlst
        server.files["/d/b"] = byteArrayOf()
        server.listLimit = 1
        server.listCompletionReply = FakeFtpServer.TRANSFER_ABORTED

        assertThrows(IOException::class.java) { list("/d") }

        server.listLimit = Int.MAX_VALUE
        server.listCompletionReply = FakeFtpServer.TRANSFER_COMPLETE
        for (file in listOf(FILE, "/d/b")) {
            server.commands.clear()
            Client.listFile(path(file), true)
            val lookUp = if (hasMlst) "MLST " else "LIST "
            assertTrue("$file: ${server.commands}", server.commands.any { it.startsWith(lookUp) })
        }
    }

    @Test
    fun anAbortedListingIsAnErrorAndNotCached() {
        assertAbortedAndNotCached(true)
    }

    @Test
    fun anAbortedListingIsAnErrorAndNotCachedWithoutMlst() {
        assertAbortedAndNotCached(false)
    }

    @Test
    fun anEmptyFolderIsEmpty() {
        server.directories += "/empty"

        assertEquals(emptyList<Client.Path>(), list("/empty"))
    }

    @Test
    fun aTargetThatCannotBeCheckedIsNotReplaced() {
        server.files["/d/target"] = "old".toByteArray()
        // Caches both files. Looking up the target takes it out again, so that only the target
        // is asked for with MLST.
        list("/d")
        Client.listFile(path("/d/target"), true)
        server.mlstReply = listOf("450 Try again later")

        val failure = assertThrows(IOException::class.java) {
            server.path(FILE).copyTo(server.path("/d/target"))
        }

        assertFalse(failure.toString(), failure is FileAlreadyExistsException)
        assertEquals("old", server.files["/d/target"]?.decodeToString())
        assertFalse(server.commands.toString(), server.commands.any { it.startsWith("STOR ") })
    }

    private fun assertMissing(reply: String) {
        server.mlstReply = listOf(reply)

        assertNull(Client.listFileOrNull(path("/d/new"), true))
    }

    @Test
    fun a550MeansThatTheFileIsMissing() {
        assertMissing("550 No such file")
    }

    @Test
    fun a501MeansThatTheFileIsMissing() {
        assertMissing("501 Not a valid pathname.")
    }

    private companion object {
        const val FILE = "/d/a"
    }
}
