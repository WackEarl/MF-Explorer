/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.webdav

import java.io.IOException
import java.nio.ByteBuffer
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.Files
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.provider.webdav.client.Authentication
import me.zhanghai.android.files.provider.webdav.client.Authenticator
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.Client
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Writing through a file channel must leave exactly what was written. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WebDavByteChannelTest {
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
        server.files[FILE] = "0123456789".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun truncatingWritesBlocksIntoTheFileWithContentRange() {
        open(FILE, StandardOpenOption.TRUNCATE_EXISTING).use { it.writeBlocks("abc", "de") }

        assertEquals("abcde", content(FILE))
        val blocks = server.puts.filter { it.body.isNotEmpty() }
        assertEquals(listOf("bytes 0-2/*", "bytes 3-4/*"), blocks.map { it.contentRange })
        blocks.forEach { assertNull(it.range) }
    }

    @Test
    fun aNewFileIsNotTruncated() {
        open(NEW_FILE, StandardOpenOption.CREATE_NEW).use { it.writeBlocks("abc", "de") }

        assertEquals("abcde", content(NEW_FILE))
        // Creating the file and the two blocks.
        assertEquals(listOf("", "abc", "de"), server.puts.map { it.body })
    }

    @Test
    fun withoutPartialPutShorterContentReplacesTheFile() {
        server.hasPartialPut = false

        open(FILE, StandardOpenOption.TRUNCATE_EXISTING).use { it.writeBlocks("abc", "de") }

        assertEquals("abcde", content(FILE))
    }

    @Test
    fun withoutPartialPutWritingNothingEmptiesTheFile() {
        server.hasPartialPut = false

        open(FILE, StandardOpenOption.TRUNCATE_EXISTING).close()

        assertEquals("", content(FILE))
    }

    @Test
    fun creatingAnExistingFileFails() {
        assertThrows(FileAlreadyExistsException::class.java) {
            open(FILE, StandardOpenOption.CREATE_NEW)
        }

        assertEquals("0123456789", content(FILE))
    }

    @Test
    fun writingIntoAnExistingFileWithoutTruncatingIsRefused() {
        assertThrows(UnsupportedOperationException::class.java) { open(FILE) }

        assertEquals("0123456789", content(FILE))
    }

    @Test
    fun aRefusedBlockIsAnIOException() {
        server.refusePut = { body -> "507 Insufficient Storage".takeIf { body.isNotEmpty() } }

        open(FILE, StandardOpenOption.TRUNCATE_EXISTING).use { channel ->
            assertThrows(IOException::class.java) { channel.writeBlocks("abc") }
        }
    }

    @Test
    fun aRefusedTruncationFailsAndKeepsTheFile() {
        server.refusePut = { "403 Forbidden" }

        assertThrows(FileSystemException::class.java) {
            open(FILE, StandardOpenOption.TRUNCATE_EXISTING)
        }

        assertEquals("0123456789", content(FILE))
    }

    @Test
    fun withoutPartialPutARefusedUploadFailsOnCloseWithAnIOException() {
        server.hasPartialPut = false
        server.refusePut = { body -> "507 Insufficient Storage".takeIf { body.isNotEmpty() } }
        val channel = open(FILE, StandardOpenOption.TRUNCATE_EXISTING)
        channel.writeBlocks("abc")

        assertThrows(IOException::class.java) { channel.close() }

        assertFalse(channel.isOpen)
    }

    private fun open(path: String, vararg options: StandardOpenOption): SeekableByteChannel =
        Files.newByteChannel(server.path(path), StandardOpenOption.WRITE, *options)

    private fun SeekableByteChannel.writeBlocks(vararg blocks: String) {
        blocks.forEach { write(ByteBuffer.wrap(it.toByteArray())) }
    }

    private fun content(path: String): String = server.files.getValue(path).decodeToString()

    private companion object {
        const val FILE = "/file.txt"
        const val NEW_FILE = "/new.txt"
    }
}
