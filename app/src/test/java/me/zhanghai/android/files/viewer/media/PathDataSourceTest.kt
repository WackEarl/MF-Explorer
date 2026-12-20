/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.AccessDeniedException
import java8.nio.file.NoSuchFileException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.nio.ByteBuffer

/**
 * The data source reads a video from the path of a storage of this app. It has to give the
 * player exactly the requested bytes, and report a failure of the storage with the error code the
 * player's error text depends on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PathDataSourceTest {
    private val uri = Uri.parse("content://example/video.mp4")
    private val content = ByteArray(300_000) { (it * 31 + it / 7).toByte() }

    private fun spec(position: Long = 0, length: Long = C.LENGTH_UNSET.toLong()): DataSpec =
        DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build()

    private fun PathDataSource.readAll(chunk: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(chunk)
        while (true) {
            val read = read(buffer, 0, buffer.size)
            if (read == C.RESULT_END_OF_INPUT) {
                return out.toByteArray()
            }
            out.write(buffer, 0, read)
        }
    }

    private fun reasonOf(block: () -> Unit): Int {
        try {
            block()
        } catch (e: DataSourceException) {
            return e.reason
        }
        fail("Expected a DataSourceException")
        return -1
    }

    @Test
    fun readsTheWholeFileInSmallAndLargeChunks() {
        for (chunk in listOf(1, 7, 4096, 65_536, 1_000_000)) {
            val channel = BytesChannel(content)
            val source = PathDataSource { channel }

            assertEquals(content.size.toLong(), source.open(spec()))
            assertArrayEquals("chunk $chunk", content, source.readAll(chunk.coerceAtMost(20_000)))
            source.close()
            assertFalse(channel.isOpen)
        }
    }

    @Test
    fun opensAtAPositionWithALength() {
        val source = PathDataSource { BytesChannel(content) }

        assertEquals(1000L, source.open(spec(position = 123_456, length = 1000)))

        assertArrayEquals(content.copyOfRange(123_456, 124_456), source.readAll(500))
        source.close()
    }

    @Test
    fun opensAtAPositionWithoutALengthAndReadsToTheEnd() {
        val source = PathDataSource { BytesChannel(content) }

        assertEquals(content.size - 299_000L, source.open(spec(position = 299_000)))

        assertArrayEquals(content.copyOfRange(299_000, content.size), source.readAll(333))
        source.close()
    }

    @Test
    fun doesNotReadBeyondTheLengthEvenWithReadAhead() {
        val channel = BytesChannel(content)
        val source = PathDataSource { channel }
        source.open(spec(position = 10, length = 50))

        source.readAll(1000)

        assertTrue("read ${channel.maxPosition}", channel.maxPosition <= 60)
        source.close()
    }

    @Test
    fun readAheadKeepsTheNumberOfReadsOfTheStorageLow() {
        val channel = BytesChannel(content)
        val source = PathDataSource { channel }
        source.open(spec())

        source.readAll(4096)

        // 300 000 bytes in 128 KiB steps, not one request per 4 KiB.
        assertTrue("reads ${channel.reads}", channel.reads <= 4)
        source.close()
    }

    @Test
    fun seekingAgainOpensANewChannelAtTheNewPosition() {
        val source = PathDataSource { BytesChannel(content) }
        source.open(spec())
        source.readAll(1000)
        source.close()

        source.open(spec(position = 5))

        assertArrayEquals(content.copyOfRange(5, content.size), source.readAll(10_000))
        source.close()
    }

    @Test
    fun positionBeyondTheEndIsOutOfRangeAndClosesTheChannel() {
        val channel = BytesChannel(content)
        val source = PathDataSource { channel }

        val reason = reasonOf { source.open(spec(position = content.size + 1L)) }

        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, reason)
        assertFalse(channel.isOpen)
    }

    @Test
    fun aMissingFileIsFileNotFound() {
        val source = PathDataSource { throw NoSuchFileException("/remote/gone.mp4") }

        assertEquals(
            PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND,
            reasonOf { source.open(spec()) }
        )
    }

    @Test
    fun aFileThatMayNotBeReadIsNoPermission() {
        val source = PathDataSource { throw AccessDeniedException("/remote/secret.mp4") }

        assertEquals(
            PlaybackException.ERROR_CODE_IO_NO_PERMISSION,
            reasonOf { source.open(spec()) }
        )
    }

    @Test
    fun anyOtherFailureOfTheStorageIsAnUnspecifiedIoError() {
        val source = PathDataSource { throw IOException("connection reset") }

        assertEquals(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            reasonOf { source.open(spec()) }
        )
    }

    @Test
    fun aFailureWhileReadingIsReportedAndTheChannelStillCloses() {
        val channel = BytesChannel(content, failAfterReads = 1)
        val source = PathDataSource { channel }
        source.open(spec())
        val buffer = ByteArray(200_000)
        // Read ahead delivers the first chunk, then the next refill fails.
        var delivered = 0
        val reason = reasonOf {
            while (true) {
                delivered += source.read(buffer, 0, buffer.size)
            }
        }

        assertEquals(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, reason)
        assertEquals(128 * 1024, delivered)
        source.close()
        assertFalse(channel.isOpen)
    }

    @Test
    fun aFileShorterThanItWasToldIsOutOfRange() {
        val channel = BytesChannel(content, reportedSize = content.size + 1000L)
        val source = PathDataSource { channel }
        source.open(spec())

        val reason = reasonOf { source.readAll(65_536) }

        assertEquals(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE, reason)
    }

    @Test
    fun closingTwiceIsHarmless() {
        val source = PathDataSource { BytesChannel(content) }
        source.open(spec())

        source.close()
        source.close()
    }

    @Test
    fun uriIsTheOneOfTheDataSpecWhileOpen() {
        val source = PathDataSource { BytesChannel(content) }
        source.open(spec())

        assertEquals(uri, source.uri)
        source.close()
    }

    private class BytesChannel(
        private val bytes: ByteArray,
        private val failAfterReads: Int = Int.MAX_VALUE,
        private val reportedSize: Long = bytes.size.toLong()
    ) : SeekableByteChannel {
        private var position = 0L
        private var open = true
        var reads = 0
            private set
        var maxPosition = 0L
            private set

        override fun isOpen(): Boolean = open

        override fun close() {
            open = false
        }

        override fun read(dst: ByteBuffer): Int {
            check(open)
            if (reads >= failAfterReads) {
                throw IOException("connection reset")
            }
            reads++
            if (position >= bytes.size) {
                return -1
            }
            val count = minOf(dst.remaining().toLong(), bytes.size - position).toInt()
            dst.put(bytes, position.toInt(), count)
            position += count
            maxPosition = maxOf(maxPosition, position)
            return count
        }

        override fun write(src: ByteBuffer): Int = throw UnsupportedOperationException()

        override fun position(): Long = position

        override fun position(newPosition: Long): SeekableByteChannel {
            position = newPosition
            return this
        }

        override fun size(): Long = reportedSize

        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
    }
}
