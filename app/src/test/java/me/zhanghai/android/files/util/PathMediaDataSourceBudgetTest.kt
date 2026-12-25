/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java.io.IOException
import java.nio.ByteBuffer
import java8.nio.channels.SeekableByteChannel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The read budget of a byte-channel data source: the bytes of a remote audio file for its cover. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PathMediaDataSourceBudgetTest {
    private val mib = 1024L * 1024

    /** A file of [size] bytes that reads as zeros and counts what it hands out. */
    private class ZeroChannel(private val size: Long) : SeekableByteChannel {
        var bytesServed = 0L
        private var position = 0L

        override fun read(dst: ByteBuffer): Int {
            if (position >= size) {
                return -1
            }
            val count = minOf(dst.remaining().toLong(), size - position).toInt()
            dst.position(dst.position() + count)
            position += count
            bytesServed += count
            return count
        }

        override fun write(src: ByteBuffer): Int = throw IOException("read only")
        override fun position(): Long = position
        override fun position(newPosition: Long): SeekableByteChannel = apply { position = newPosition }
        override fun size(): Long = size
        override fun truncate(size: Long): SeekableByteChannel = throw IOException("read only")
        override fun isOpen(): Boolean = true
        override fun close() = Unit
    }

    /** Reads the file front to back in 64 KiB pieces, as far as the source lets it. */
    private fun readAll(source: PathMediaDataSource, size: Long): Long {
        val buffer = ByteArray(64 * 1024)
        var position = 0L
        while (position < size) {
            val count = source.readAt(position, buffer, 0, buffer.size)
            if (count < 0) {
                break
            }
            position += count
        }
        return position
    }

    @Test
    fun aReadStopsAfterTheBudgetOfAFileMuchLargerThanIt() {
        val channel = ZeroChannel(20 * mib)
        var reached = 0
        val source = PathMediaDataSource(
            channel, { false }, readBudget = 8 * mib, onReadBudgetReached = { reached++ }
        )

        val read = readAll(source, 20 * mib)

        assertEquals(8 * mib, read)
        assertEquals(8 * mib, channel.bytesServed)
        assertEquals(-1, source.readAt(0, ByteArray(16), 0, 16))
        assertEquals("reported once", 1, reached)
        assertEquals(8 * mib, channel.bytesServed)
    }

    @Test
    fun aReadThatCrossesTheBudgetIsShortenedToIt() {
        val channel = ZeroChannel(1 * mib)
        val source = PathMediaDataSource(channel, { false }, readBudget = 100)
        val buffer = ByteArray(4096)

        assertEquals(100, source.readAt(0, buffer, 0, buffer.size))
        assertEquals(-1, source.readAt(100, buffer, 0, buffer.size))
    }

    @Test
    fun withoutABudgetTheWholeFileIsRead() {
        val channel = ZeroChannel(20 * mib)
        var reached = 0
        val source = PathMediaDataSource(channel, { false }, onReadBudgetReached = { reached++ })

        assertEquals(20 * mib, readAll(source, 20 * mib))
        assertEquals(20 * mib, channel.bytesServed)
        assertEquals(0, reached)
    }

    @Test
    fun aBudgetThatIsNotUsedUpIsNotReported() {
        val channel = ZeroChannel(1 * mib)
        var reached = 0
        val source = PathMediaDataSource(
            channel, { false }, readBudget = 8 * mib, onReadBudgetReached = { reached++ }
        )

        assertEquals(1 * mib, readAll(source, 1 * mib))
        assertTrue(source.readAt(1 * mib, ByteArray(16), 0, 16) <= 0)
        assertEquals(0, reached)
    }
}
