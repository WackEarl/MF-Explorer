/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Architecture review B-2: the default asynchronous read ran in GlobalScope. It now belongs to
 * the channel and is cancelled when the channel is closed, even if the pending prefetch itself is
 * left alone (shouldCancelRead = false).
 */
class AbstractFileByteChannelReadScopeTest {
    private class PrefetchBlockingChannel : AbstractFileByteChannel(false, shouldCancelRead = false) {
        val reads = AtomicInteger()
        val prefetchStarted = CountDownLatch(1)
        val prefetchInterrupted = CountDownLatch(1)
        val releasePrefetch = CountDownLatch(1)

        override fun onRead(position: Long, size: Int): ByteBuffer {
            if (reads.incrementAndGet() == 1) {
                // The first block is delivered, which starts the prefetch of the next block.
                return ByteBuffer.wrap(ByteArray(size) { 1 })
            }
            prefetchStarted.countDown()
            try {
                releasePrefetch.await(60, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                prefetchInterrupted.countDown()
            }
            return ByteBuffer.allocate(0)
        }

        override fun onWrite(position: Long, source: ByteBuffer) = throw NotImplementedError()

        override fun onTruncate(size: Long) = throw NotImplementedError()

        override fun onSize(): Long = 0
    }

    @Test
    fun closingTheChannelStopsItsPrefetch() {
        val channel = PrefetchBlockingChannel()
        try {
            assertEquals(16, channel.read(ByteBuffer.allocate(16)))
            assertTrue(channel.prefetchStarted.await(10, TimeUnit.SECONDS))

            channel.close()

            // Well before the 15 s read timeout ends the prefetch by itself.
            assertTrue(
                "the prefetch kept running after the channel was closed",
                channel.prefetchInterrupted.await(5, TimeUnit.SECONDS)
            )
        } finally {
            channel.releasePrefetch.countDown()
        }
    }
}
