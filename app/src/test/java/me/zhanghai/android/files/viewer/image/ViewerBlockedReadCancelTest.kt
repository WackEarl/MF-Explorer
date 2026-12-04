/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Regression for 2.1.16-rc3, hang: a page the user swiped past is still blocked in a read of the
 * share. Cancelling it only at its next chunk does not end that read, and the connection stays
 * busy. Leaving the window must close the stream so the blocked read returns.
 */
class ViewerBlockedReadCancelTest {
    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError("$name touched: ${method.name}")
            }
        } as Path

    /** A read that blocks until the stream is closed, as a slow remote read does. */
    private class BlockingUntilClosedStream : InputStream() {
        private val closed = CountDownLatch(1)
        val entered = CountDownLatch(1)

        override fun read(): Int {
            entered.countDown()
            closed.await()
            throw IOException("closed")
        }

        override fun close() {
            closed.countDown()
        }
    }

    @Test(timeout = 20_000)
    fun leavingTheWindowUnblocksAReadThatIsWaitingOnTheShare() {
        val pages = (0..5).map { path("$it.jpg") }
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(1)
        }
        val read = window.newRead(pages[1])
        val underlying = BlockingUntilClosedStream()
        val stream = window.cancellable(underlying, read)
        val finished = CountDownLatch(1)
        Thread {
            try {
                stream.read()
            } catch (e: IOException) {
                // closed
            } finally {
                finished.countDown()
            }
        }.apply { isDaemon = true; start() }
        assertTrue(underlying.entered.await(5, TimeUnit.SECONDS))

        // Swiped on so that page 1 is outside the window.
        window.onPageSelected(4)

        assertTrue(
            "the blocked read ended after its page left the window",
            finished.await(2, TimeUnit.SECONDS)
        )
    }
}
