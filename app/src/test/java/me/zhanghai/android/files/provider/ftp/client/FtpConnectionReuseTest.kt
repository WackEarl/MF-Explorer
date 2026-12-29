/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.copyTo
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.ByteBuffer

/** A connection with a reply outstanding must not be used again, or replies answer wrongly. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpConnectionReuseTest {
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

    private fun pooledCount(): Int {
        val pool = Client::class.java.getDeclaredField("clientPool")
            .apply { isAccessible = true }
            .get(null) as ClientPool<*, *>
        @Suppress("UNCHECKED_CAST")
        return (pool as ClientPool<Authority, *>).pooledCount(path(FILE).authority)
    }

    /** The next reply starting with [reply] comes late, after a line that cannot be read. */
    private fun shift(reply: String) {
        server.unreadableLineBefore = reply
    }

    private fun assertFails(block: () -> Unit) {
        assertThrows(IOException::class.java) { block() }
    }

    private fun assertNextCommandUsesANewConnection() {
        assertEquals(7L, Client.listFile(path(FILE), true).size)
        assertEquals(2, server.connectionCount)
    }

    @Test
    fun aShiftedReplyDoesNotAnswerTheNextDelete() {
        shift("250 Deleted")

        assertFails { Client.deleteFile(path(FILE)) }
        assertFails { Client.deleteFile(path("/missing")) }

        assertEquals(2, server.connectionCount)
    }

    @Test
    fun aShiftedDownloadCompletionClosesTheConnection() {
        shift("226")
        val stream = Client.retrieveFile(path(FILE))

        assertFails { stream.readBytes() }
        stream.close()
        stream.close()

        assertEquals(0, pooledCount())
        assertNextCommandUsesANewConnection()
    }

    @Test
    fun aShiftedReplyWhenClosingADownloadEarlyClosesTheConnection() {
        shift("226")
        val stream = Client.retrieveFile(path(FILE))

        assertFails { stream.close() }
        stream.close()

        assertEquals(0, pooledCount())
        assertNextCommandUsesANewConnection()
    }

    @Test
    fun aShiftedUploadCompletionFailsTheCloseOnce() {
        val stream = Client.storeFile(path("/new"))
        stream.write(1)
        shift("226")

        assertFails { stream.close() }
        stream.close()

        assertEquals(0, pooledCount())
        assertNextCommandUsesANewConnection()
    }

    @Test
    fun closingAnUploadTwicePoolsTheConnectionOnce() {
        val stream = Client.storeFile(path("/new"))

        stream.close()
        stream.close()

        assertEquals(1, pooledCount())
    }

    @Test
    fun aChannelWithAShiftedReplyReadsNoWrongData() {
        val channel = Client.openByteChannel(path(FILE), false)
        shift("226")
        val buffer = ByteBuffer.allocate(7)

        assertFails { channel.read(buffer) }
        assertFails { channel.read(buffer) }
        channel.close()

        assertEquals(0, buffer.position())
        assertEquals(0, pooledCount())
    }

    @Test
    fun aChannelWithAShiftedReplyDoesNotWrite() {
        val channel = Client.openByteChannel(path(FILE), false)
        shift("226")

        assertFails { channel.read(ByteBuffer.allocate(7)) }
        assertFails { channel.write(ByteBuffer.wrap(byteArrayOf(1))) }
        channel.close()

        assertFalse(
            server.commands.toString(),
            server.commands.any { it.startsWith("STOR ") || it.startsWith("APPE ") }
        )
        assertEquals(0, pooledCount())
    }

    @Test
    fun aRefusedCommandKeepsTheConnection() {
        assertFails { Client.deleteFile(path("/missing")) }
        Client.listFile(path(FILE), true)

        assertEquals(1, server.connectionCount)
    }

    @Test
    fun aServerWithoutRestKeepsTheConnection() {
        server.hasRest = false

        repeat(2) { assertFails { Client.openByteChannel(path(FILE), false) } }

        assertEquals(1, server.connectionCount)
    }

    @Test
    fun aShiftedFeatureReplyLeavesNoConnection() {
        shift("211")

        assertFails { Client.openByteChannel(path(FILE), false) }

        assertEquals(0, pooledCount())
        val deadline = System.nanoTime() + 5_000_000_000
        while (server.openConnectionCount > 0 && System.nanoTime() < deadline) {
            Thread.sleep(10)
        }
        assertEquals(0, server.openConnectionCount)
    }

    @Test
    fun aServerWithoutMfmtNeedsNoMoreConnections() {
        val withMfmt = connectionsForTwoCopies()
        Client.dropIdleClients()
        FakeFtpServer().use { other ->
            other.hasMfmt = false
            other.files[FILE] = "content".toByteArray()

            copyTwice(other)

            assertEquals("content", other.files["/copy2"]?.decodeToString())
            assertFalse(other.commands.any { it.startsWith("MFMT ") })
            assertEquals(withMfmt, other.connectionCount)
        }
    }

    private fun connectionsForTwoCopies(): Int {
        copyTwice(server)
        return server.connectionCount
    }

    private fun copyTwice(on: FakeFtpServer) {
        for (target in listOf("/copy1", "/copy2")) {
            on.path(FILE).copyTo(on.path(target), StandardCopyOption.COPY_ATTRIBUTES)
        }
    }

    private companion object {
        const val FILE = "/file"
    }
}
