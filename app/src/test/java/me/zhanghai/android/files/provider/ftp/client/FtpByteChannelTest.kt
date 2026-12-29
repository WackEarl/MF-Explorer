/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java.io.IOException
import java.nio.ByteBuffer
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.Files
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Writing through a file channel must leave exactly what was written. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FtpByteChannelTest {
    private val server = FakeFtpServer()

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        Client.authenticator = object : Authenticator {
            override fun getPassword(authority: Authority) = "pw"
        }
        server.files[FILE] = "0123456789".toByteArray()
    }

    @After
    fun tearDown() {
        server.close()
    }

    @Test
    fun truncatingAndWritingNothingEmptiesTheFile() {
        open(FILE, StandardOpenOption.TRUNCATE_EXISTING).close()

        assertEquals("", content(FILE))
    }

    @Test
    fun aNewFileGetsAllBlocks() {
        open(NEW_FILE, StandardOpenOption.CREATE_NEW).use { it.writeBlocks("abc", "de") }

        assertEquals("abcde", content(NEW_FILE))
    }

    @Test
    fun withoutRestTheExistingFileIsKept() {
        server.hasRest = false

        assertThrows(IOException::class.java) {
            open(FILE, StandardOpenOption.TRUNCATE_EXISTING)
        }

        assertEquals("0123456789", content(FILE))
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
