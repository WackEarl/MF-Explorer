/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A read that holds its turn lets a waiting read with more priority read between two chunks,
 * without being started again.
 */
class ViewerReadPriorityChunkTest {
    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError(method.name)
            }
        } as Path

    private val pages = (0..4).map { path("$it.jpg") }

    /** Records the order in which chunks are read, and blocks the first read until released. */
    private class ChunkStream(
        private val name: String,
        private val order: MutableList<String>,
        private val blockFirst: CountDownLatch? = null
    ) : InputStream() {
        private var left = 3

        override fun read(): Int = read(ByteArray(1), 0, 1)

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 3) {
                blockFirst?.await(5, TimeUnit.SECONDS)
            }
            if (left == 0) {
                return -1
            }
            left--
            order += name
            return 1
        }
    }

    /**
     * Page 1 is selected and reads. The user swipes to page 2 while page 1 is in a chunk. Page 1
     * is the previous page now, and pauses after its chunk until page 2 has read.
     */
    @Test(timeout = 20_000)
    fun aNeighborReadingLetsTheNewSelectedPageReadBetweenChunks() {
        val pageWindow = ViewerPageWindow().apply {
            setPages(pages)
            onPageSelected(1)
        }
        val priority = ViewerReadPriority().apply {
            window = pageWindow
            onPageSelected(pages[1])
        }
        val order = CopyOnWriteArrayList<String>()
        val block = CountDownLatch(1)
        val first = priority.openBlocking(pages[1]) { ChunkStream("1", order, block) }
        val firstDone = CountDownLatch(1)
        val reader = Thread {
            while (first.read() >= 0) {
                // Read all chunks.
            }
            first.close()
            firstDone.countDown()
        }
        reader.start()
        Thread.sleep(100)

        // Swiped to page 2. Page 1 is a neighbor that is still reading.
        pageWindow.onPageSelected(2)
        priority.onPageSelected(pages[2])
        val secondStarted = CountDownLatch(1)
        val second = Thread {
            val stream = priority.openBlocking(pages[2]) { ChunkStream("2", order) }
            secondStarted.countDown()
            while (stream.read() >= 0) {
                // Read all chunks.
            }
            stream.close()
        }
        second.start()
        Thread.sleep(200)
        assertFalse(secondStarted.await(10, TimeUnit.MILLISECONDS))

        block.countDown()
        second.join(5000)
        firstDone.await(5, TimeUnit.SECONDS)

        // Page 1 read its first chunk, then page 2 all of its chunks, then page 1 the rest.
        assertEquals(listOf("1", "2", "2", "2", "1", "1"), order.toList())
    }
}
