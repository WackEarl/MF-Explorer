/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.LinkOption
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.common.AbstractFileByteChannel
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/** A download that the server aborts must fail for every caller instead of looking complete. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpAbortedDownloadTest {
    private lateinit var server: FakeFtpServer

    private val content = ByteArray(5000) { (it % 251).toByte() }

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server = FakeFtpServer()
        server.files[FILE] = content
    }

    @After
    fun tearDown() {
        server.close()
        Client.dropIdleClients()
    }

    private fun abortDownloads() {
        server.downloadLimit = 1000
        server.downloadReply = FakeFtpServer.TRANSFER_ABORTED
    }

    private fun open(): InputStream = server.path(FILE).newInputStream()

    private fun openChannel() = Client.openByteChannel(server.path(FILE) as Client.Path, false)

    private fun pooledCount(): Int {
        val pool = Client::class.java.getDeclaredField("clientPool")
            .apply { isAccessible = true }
            .get(null) as ClientPool<*, *>
        @Suppress("UNCHECKED_CAST")
        return (pool as ClientPool<Authority, *>)
            .pooledCount((server.path(FILE) as Client.Path).authority)
    }

    private fun assertAborted(block: () -> Unit) {
        val exception = assertThrows(IOException::class.java) { block() }
        assertTrue("$exception", "426" in exception.toString())
    }

    // 1
    @Test
    fun anAbortedMoveKeepsTheSourceAndLeavesNoTarget() {
        abortDownloads()
        val target = TestFileSystem("test-target")

        assertAborted {
            server.path(FILE).moveTo(target.path(FILE), LinkOption.NOFOLLOW_LINKS)
        }

        assertArrayEquals(content, server.files[FILE])
        assertEquals(listOf("/"), target.files())
    }

    // 2
    @Test
    fun anAbortedReplacingCopyKeepsTheOldTarget() {
        abortDownloads()
        val target = TestFileSystem("test-target")
        val targetFile = target.file(FILE, "old")

        assertAborted {
            server.path(FILE).copyTo(targetFile, StandardCopyOption.REPLACE_EXISTING)
        }

        assertEquals("old", target.content(FILE))
        assertEquals(listOf("/", FILE), target.files())
    }

    // 3
    @Test
    fun aCompleteDownloadSucceeds() {
        val target = TestFileSystem("test-target")

        server.path(FILE).moveTo(target.path(FILE), LinkOption.NOFOLLOW_LINKS)

        assertEquals(content.toString(Charsets.UTF_8), target.content(FILE))
        assertFalse(FILE in server.files)
    }

    // 4
    @Test
    fun closingEarlyIsNotAnErrorAndTheClientStaysUsable() {
        server.downloadReply = FakeFtpServer.TRANSFER_ABORTED
        open().use { assertEquals(10, it.read(ByteArray(10))) }
        server.downloadReply = FakeFtpServer.TRANSFER_COMPLETE

        assertArrayEquals(content, open().use { it.readBytes() })

        assertEquals(1, server.connectionCount)
    }

    // 5
    @Test
    fun aShortChannelBlockFailsWhenTheServerAborted() {
        abortDownloads()
        openChannel().use { channel ->
            assertAborted { channel.read(ByteBuffer.allocate(content.size)) }
        }
    }

    // 5
    @Test
    fun aShortChannelBlockAtTheEndOfTheFileSucceeds() {
        openChannel().use { channel ->
            val buffer = ByteBuffer.allocate(content.size)
            assertEquals(content.size, channel.read(buffer))
            assertArrayEquals(content, buffer.array())
            assertEquals(-1, channel.read(ByteBuffer.allocate(1)))
        }
    }

    // 5
    @Test
    fun aFullChannelBlockIsValidWhateverTheReply() {
        val blockSize = AbstractFileByteChannel.DEFAULT_READ_BLOCK_SIZE
        server.files[FILE] = ByteArray(blockSize + 1)
        server.downloadReply = FakeFtpServer.TRANSFER_ABORTED
        openChannel().use { channel ->
            assertEquals(blockSize, channel.read(ByteBuffer.allocate(blockSize)))
        }
    }

    // 6
    @Test
    fun readingEverythingFailsWhenTheServerAborted() {
        abortDownloads()
        assertAborted { open().use { it.readAllBytes() } }
    }

    // 7
    @Test
    fun anAbortedUploadKeepsTheSource() {
        server.uploadReply = FakeFtpServer.TRANSFER_ABORTED
        val source = TestFileSystem("test-source")
        val sourceFile = source.file("/upload.bin", content)

        assertAborted {
            sourceFile.moveTo(server.path("/upload.bin"), LinkOption.NOFOLLOW_LINKS)
        }

        assertTrue(source.exists("/upload.bin"))
    }

    // 8
    @Test
    fun readingOnAfterAGoodEndKeepsReturningTheEnd() {
        open().use {
            it.readBytes()
            repeat(2) { _ ->
                assertEquals(-1, it.read())
                assertEquals(-1, it.read(ByteArray(10)))
                assertEquals(-1, it.read(ByteArray(10), 0, 10))
                assertEquals(0, it.available())
                assertEquals(0, it.skip(1))
            }
        }
    }

    // 9
    @Test
    fun readingOnAfterAnAbortKeepsFailing() {
        abortDownloads()
        open().use {
            assertAborted { it.readBytes() }
            repeat(2) { _ ->
                assertAborted { it.read() }
                assertAborted { it.read(ByteArray(10)) }
                assertAborted { it.read(ByteArray(10), 0, 10) }
            }
        }
    }

    // 10
    @Test
    fun aSecondCloseDoesNotPoolTheClientTwice() {
        val stream = open()
        stream.readBytes()
        stream.close()
        stream.close()
        assertEquals(1, pooledCount())

        val closedEarly = open()
        closedEarly.read()
        closedEarly.close()
        closedEarly.close()
        assertEquals(1, pooledCount())
    }

    @Test
    fun readingAClosedStreamFails() {
        val stream = open()
        stream.read()
        stream.close()
        assertThrows(IOException::class.java) { stream.read() }
        assertEquals(1, pooledCount())
        assertArrayEquals(content, open().use { it.readBytes() })
    }

    // 11
    @Test
    fun readingSingleBytesFailsWhenTheServerAborted() {
        assertReadFails { it.read() }
    }

    // 11
    @Test
    fun readingArraysFailsWhenTheServerAborted() {
        val buffer = ByteArray(300)
        assertReadFails { it.read(buffer) }
    }

    // 11
    @Test
    fun readingArrayRangesFailsWhenTheServerAborted() {
        val buffer = ByteArray(300)
        assertReadFails { it.read(buffer, 1, 200) }
    }

    private fun assertReadFails(read: (InputStream) -> Int) {
        abortDownloads()
        open().use {
            assertAborted {
                while (read(it) != -1) {
                    // Read on.
                }
            }
        }
        assertEquals(1, pooledCount())
    }

    // 12
    @Test
    fun readingExactlyToTheEndOfTheFileSucceeds() {
        open().use {
            val buffer = ByteArray(content.size)
            assertEquals(content.size, it.readNBytes(buffer, 0, buffer.size))
            assertArrayEquals(content, buffer)
            assertEquals(-1, it.read())
        }
    }

    private companion object {
        const val FILE = "/file.bin"
    }
}
