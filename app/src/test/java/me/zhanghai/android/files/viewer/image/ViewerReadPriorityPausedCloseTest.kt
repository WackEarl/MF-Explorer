/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Review of #99: a paused read whose stream is closed must not block the reads waiting behind it. */
class ViewerReadPriorityPausedCloseTest {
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

    private class ChunkStream(private val blockFirst: CountDownLatch? = null) : InputStream() {
        private var left = 3
        override fun read(): Int = read(ByteArray(1), 0, 1)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left == 3) blockFirst?.await(5, TimeUnit.SECONDS)
            if (left == 0) return -1
            left--
            return 1
        }
    }

    @Test(timeout = 20_000)
    fun aClosedPausedReadDoesNotKeepAWaitingReadFromItsTurn() {
        val pageWindow = ViewerPageWindow().apply {
            setPages(pages)
            onPageSelected(1)
        }
        val priority = ViewerReadPriority().apply {
            window = pageWindow
            onPageSelected(pages[1])
        }
        val block = CountDownLatch(1)
        val load1 = pageWindow.newLoad(pages[1])
        val first = priority.openBlocking(pages[1], load = load1) { ChunkStream(block) }
        val firstDone = CountDownLatch(1)
        Thread {
            try {
                while (first.read() >= 0) {}
            } catch (_: Exception) {
            }
            firstDone.countDown()
        }.start()
        Thread.sleep(100)

        // Swiped to page 2: page 1 is a neighbor now.
        pageWindow.onPageSelected(2)
        priority.onPageSelected(pages[2])
        val secondStarted = CountDownLatch(1)
        var second: InputStream? = null
        Thread {
            second = priority.openBlocking(pages[2]) { ChunkStream() }
            secondStarted.countDown()
        }.start()
        Thread.sleep(200)
        // Page 1 finishes its chunk, pauses before the next one, page 2 gets the turn.
        block.countDown()
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS))

        // Page 1's stream is closed while it is paused.
        first.close()

        // Another read of page 0 (outside the window of page 2) starts while page 2 still holds
        // its turn.
        val thirdStarted = CountDownLatch(1)
        Thread {
            val third = priority.openBlocking(pages[0]) { ChunkStream() }
            thirdStarted.countDown()
            third.close()
        }.start()
        Thread.sleep(300)
        // Page 2 is done.
        second!!.close()
        val got = thirdStarted.await(5, TimeUnit.SECONDS)
        assertTrue("page 0 never got its turn", got)
        firstDone.await(5, TimeUnit.SECONDS)
    }
}
