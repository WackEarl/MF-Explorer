/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.lang.reflect.Proxy

/** The selected page and one neighbor on each side may read. Leaving the window closes streams. */
class ViewerSwipeWindowTest {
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

    private val pages = (0..11).map { path("$it.jpg") }

    private class CloseTrackingStream : ByteArrayInputStream(ByteArray(16)) {
        var closed = false
        override fun close() {
            closed = true
            super.close()
        }
    }

    @Test
    fun leavingTheWindowClosesTheStreamsOfThatPage() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(5)
        }
        val left = window.newRead(pages[4])
        val current = window.newRead(pages[5])
        val leftStream = CloseTrackingStream()
        val currentStream = CloseTrackingStream()
        window.cancellable(leftStream, left)
        window.cancellable(currentStream, current)

        // Swiped one page on: page 4 leaves the window, page 5 is the previous page.
        window.onPageSelected(6)

        assertTrue(left.isCancelled)
        assertTrue(leftStream.closed)
        assertFalse(current.isCancelled)
        assertFalse(currentStream.closed)
    }

    @Test
    fun aReadOfAPageOutsideTheWindowIsCancelledAtOnce() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        val far = window.newRead(pages[4])
        assertTrue(far.isCancelled)
        val stream = CloseTrackingStream()
        val wrapped = window.cancellable(stream, far)
        assertTrue(stream.closed)
        try {
            wrapped.read()
            throw AssertionError("read of a cancelled page")
        } catch (e: ViewerReadCancelledException) {
            // Expected.
        }
    }

    @Test
    fun aDecoderReadJoinsTheBindReadOfTheSamePage() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(3)
        }
        val bind = window.newRead(pages[3])
        assertSame(bind, window.readFor(pages[3]))
        window.onPageSelected(8)
        assertTrue(bind.isCancelled)
    }

    /** A recycled or rebound holder ends its read: streams it still has open are closed. */
    @Test
    fun endingAReadClosesItsOpenStreams() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(3)
        }
        val read = window.newRead(pages[3])
        val stream = CloseTrackingStream()
        window.cancellable(stream, read)

        window.endRead(read)

        assertTrue(read.isCancelled)
        assertTrue(stream.closed)
    }

    /** A read that was ended is not handed to a later Coil or decoder read of the same page. */
    @Test
    fun anEndedReadIsNotJoinedByALaterRead() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(3)
        }
        val read = window.newRead(pages[3])
        window.endRead(read)

        val later = window.readFor(pages[3])

        assertTrue(later !== read)
        assertFalse(later.isCancelled)
    }

    @Test
    fun aStreamThatIsClosedNormallyIsNotClosedAgainWhenThePageLeaves() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(1)
        }
        val read = window.newRead(pages[1])
        var closes = 0
        val stream = object : ByteArrayInputStream(ByteArray(4)) {
            override fun close() {
                closes++
                super.close()
            }
        }
        window.cancellable(stream, read).close()
        window.onPageSelected(6)
        assertTrue(closes == 1)
    }

    @Test
    fun ioErrorsAreNotConfusedWithCancellation() {
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(1)
        }
        val read = window.newRead(pages[1])
        val broken = object : ByteArrayInputStream(ByteArray(0)) {
            override fun read(): Int = throw IOException("broken")
        }
        try {
            window.cancellable(broken, read).read()
            throw AssertionError("expected IOException")
        } catch (e: ViewerReadCancelledException) {
            throw AssertionError("IO error reported as cancellation", e)
        } catch (e: IOException) {
            // Expected.
        }
    }
}
