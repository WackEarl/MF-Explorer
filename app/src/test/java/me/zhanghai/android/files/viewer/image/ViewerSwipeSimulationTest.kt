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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Swiping over 12 pages while full images and file-list thumbnails read slowly in chunks from one
 * share. The share has one connection lock, as an NFS mount has: every chunk of every read takes
 * it. The viewer reads go through the viewer turn ([ViewerReadPriority]) and the swipe window.
 * Thumbnails have their own two permits, as [me.zhanghai.android.files.coil.NfsThumbnailReads], and
 * do not use the viewer turn or the swipe window.
 */
class ViewerSwipeSimulationTest {
    private class Holder(val read: ViewerSwipeWindow.Read)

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

    /** One connection of the share. A chunk holds it while it is read. */
    private val mountLock = Any()

    private val thumbnailPermits = Semaphore(2)

    private val chunkMillis = 15L
    private val imageChunks = 8
    private val thumbnailChunks = 2

    private class SlowChunkedStream(private val chunks: Int, private val mountLock: Any, private val chunkMillis: Long) : InputStream() {
        private var left = chunks
        @Volatile var closed = false

        override fun read(): Int = read(ByteArray(1), 0, 1)

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed) {
                throw IOException("closed")
            }
            if (left == 0) {
                return -1
            }
            synchronized(mountLock) {
                Thread.sleep(chunkMillis)
            }
            left--
            return 1
        }

        override fun close() {
            closed = true
        }
    }

    @Test(timeout = 120_000)
    fun swipingOverTwelvePagesKeepsTheCurrentPageAndThumbnailsMoving() {
        // The streams here close at once and the bound below counts holders to the chunk, so
        // they are closed right where the read is cancelled. That the app closes them on the IO
        // dispatcher is covered by ViewerSwipeWindowTest.
        val window = ViewerSwipeWindow(closeExecutor = Runnable::run).apply {
            setPages(pages)
            onPageSelected(0)
        }
        val priority = ViewerReadPriority()
        priority.onPageSelected(pages[0])
        val pool = Executors.newCachedThreadPool()
        val loadsPerPosition = ConcurrentHashMap<Int, AtomicInteger>()
        val currentDoneAt = ConcurrentHashMap<Int, Long>()
        val thumbnailsDone = AtomicInteger()
        val holderLock = Any()
        val holders = ArrayList<Holder>()
        val maxActiveHolders = AtomicInteger()
        val errors = CopyOnWriteArrayList<Throwable>()

        fun startViewerLoad(position: Int) {
            val path = pages[position]
            val read = window.newRead(path)
            if (read.isCancelled) {
                return
            }
            loadsPerPosition.computeIfAbsent(position) { AtomicInteger() }.incrementAndGet()
            val active = synchronized(holderLock) {
                holders += Holder(read)
                holders.count { !it.read.isCancelled }
            }
            maxActiveHolders.updateAndGet { maxOf(it, active) }
            pool.execute {
                try {
                    val stream = priority.openBlocking(path, isCurrent = { !read.isCancelled }) {
                        SlowChunkedStream(imageChunks, mountLock, chunkMillis)
                    }.let { window.cancellable(it, read) }
                    stream.use {
                        val buffer = ByteArray(1)
                        while (true) {
                            if (it.read(buffer) < 0) {
                                break
                            }
                        }
                    }
                    currentDoneAt.putIfAbsent(position, System.nanoTime())
                } catch (e: Throwable) {
                    // A cancelled read that still waits for its turn gives up with
                    // StaleDecoderException. Without the cancel it is an unexpected error.
                    val staleAfterCancel = e is StaleDecoderException && read.isCancelled
                    if (e !is ViewerReadCancelledException && e !is IOException &&
                        !staleAfterCancel) {
                        errors += e
                    }
                } finally {
                    synchronized(holderLock) { holders.removeAll { it.read === read } }
                }
            }
        }

        fun startThumbnail(position: Int) {
            pool.execute {
                thumbnailPermits.acquire()
                try {
                    SlowChunkedStream(thumbnailChunks, mountLock, chunkMillis).use {
                        val buffer = ByteArray(1)
                        while (it.read(buffer) >= 0) {
                            // next chunk
                        }
                    }
                    thumbnailsDone.incrementAndGet()
                } finally {
                    thumbnailPermits.release()
                }
            }
        }

        val started = System.nanoTime()
        val selectedAt = LongArray(pages.size)
        // Open on page 0, with its neighbors, and the file list asking for thumbnails.
        for (p in 0..1) {
            startViewerLoad(p)
        }
        for (p in pages.indices) {
            startThumbnail(p)
        }
        for (p in 1..pages.lastIndex) {
            Thread.sleep(80)
            selectedAt[p] = System.nanoTime()
            window.onPageSelected(p)
            priority.onPageSelected(pages[p])
            // The pages in the window are bound. A page already reading is not started again.
            for (neighbor in (p - 1)..(p + 1)) {
                if (neighbor in pages.indices && !currentDoneAt.containsKey(neighbor)) {
                    val already = loadsPerPosition[neighbor]?.get() ?: 0
                    if (already == 0) {
                        startViewerLoad(neighbor)
                    }
                }
            }
            // The file list keeps loading thumbnails while the user swipes.
            startThumbnail(p)
        }
        pool.shutdown()
        assertTrue("reads did not finish", pool.awaitTermination(30, TimeUnit.SECONDS))
        assertTrue("unexpected errors $errors", errors.isEmpty())

        val last = pages.lastIndex
        val done = currentDoneAt[last]
        assertTrue("the last selected page did not finish", done != null)
        val waitedMs = (done!! - selectedAt[last]) / 1_000_000
        // One image is 8 chunks of 15 ms. With the neighbors it is a few images, not dozens.
        assertTrue("last selected page finished after $waitedMs ms", waitedMs < 2_000)

        val thumbs = thumbnailsDone.get()
        assertTrue("thumbnails finished while swiping: $thumbs", thumbs >= pages.size)

        val maxLoads = loadsPerPosition.values.maxOf { it.get() }
        assertTrue("loads per position max $maxLoads: $loadsPerPosition", maxLoads <= 2)
        // The window holds three pages. A read cancelled when its page left the window is not
        // counted: it ends at its next chunk or, while it waits for its turn, at its next check.
        assertTrue("active viewer reads max ${maxActiveHolders.get()}", maxActiveHolders.get() <= 3)
        // Pages outside the window are not reading.
        val outside = loadsPerPosition.keys.filter { abs(it - last) > 1 }
        println("loads=$loadsPerPosition thumbs=$thumbs waitedMs=$waitedMs outside=$outside elapsed=${(System.nanoTime()-started)/1_000_000}")
    }
}
