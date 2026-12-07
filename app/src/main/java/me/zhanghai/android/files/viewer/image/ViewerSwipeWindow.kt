/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The pages whose viewer reads may run: the selected page and one neighbor on each side.
 *
 * A page the user has swiped past may stay bound, e.g. in RecyclerView's view cache, and keep
 * reading. On a remote share all calls share one connection lock, so those reads hold up the
 * selected image. When a page leaves this window its reads are cancelled: the coroutine of the
 * page is cancelled and the streams of its reads are closed, so a blocked read ends and gives the
 * connection back. There is no pause or hand-off between reads. Who reads first is decided by
 * [ViewerReadPriority], as in 2.1.15: one turn at a time, the selected image first.
 *
 * Thumbnails of the file list do not use this window and are never cancelled by it.
 *
 * Pages are selected on the main thread, but closing a remote stream is network I/O and may wait
 * for the connection lock. So the streams of a cancelled read are closed on [closeExecutor], by
 * default the IO dispatcher. The read fails at its next call at once; the close only ends a read
 * that is blocked inside the stream.
 */
internal class ViewerSwipeWindow(
    private val closeExecutor: Executor = Dispatchers.IO.asExecutor()
) {
    private val lock = Any()
    private var pages: List<Path> = emptyList()
    private var selected = -1
    private val reads = ArrayList<Read>()

    /** One viewer read of [path]. Cancelled when the page leaves the window. */
    class Read internal constructor(
        val path: Path,
        private val closeExecutor: Executor = Executor(Runnable::run)
    ) {
        private val cancelled = AtomicBoolean()
        private val streams = ArrayList<InputStream>()

        val isCancelled: Boolean
            get() = cancelled.get()

        internal fun cancel() {
            val toClose: List<InputStream>
            synchronized(streams) {
                if (!cancelled.compareAndSet(false, true)) {
                    return
                }
                toClose = streams.toList()
                streams.clear()
            }
            if (toClose.isEmpty()) {
                return
            }
            closeExecutor.execute {
                for (stream in toClose) {
                    runCatching { stream.close() }
                }
            }
        }

        internal fun add(stream: InputStream) {
            val closeNow = synchronized(streams) {
                if (cancelled.get()) {
                    true
                } else {
                    streams += stream
                    false
                }
            }
            if (closeNow) {
                runCatching { stream.close() }
            }
        }

        internal fun remove(stream: InputStream) {
            synchronized(streams) { streams.remove(stream) }
        }

        @Throws(ViewerReadCancelledException::class)
        fun checkCancelled() {
            if (cancelled.get()) {
                throw ViewerReadCancelledException()
            }
        }
    }

    fun setPages(pages: List<Path>) {
        synchronized(lock) {
            this.pages = pages.toList()
            selected = selected.coerceAtMost(this.pages.lastIndex)
        }
    }

    /** The page at [position] is selected. Reads of pages outside the window are cancelled. */
    fun onPageSelected(position: Int) {
        val cancelled = synchronized(lock) {
            selected = position
            reads.filter { !isInWindowLocked(it.path) }.also { reads.removeAll(it.toSet()) }
        }
        cancelled.forEach { it.cancel() }
    }

    /** A new read of [path]. If [path] is outside the window, the read is cancelled at once. */
    fun newRead(path: Path): Read {
        val read = Read(path, closeExecutor)
        val outside = synchronized(lock) {
            if (isInWindowLocked(path)) {
                reads += read
                false
            } else {
                true
            }
        }
        if (outside) {
            read.cancel()
        }
        return read
    }

    /**
     * The read is not needed any more, e.g. its holder was recycled or bound again. It is
     * cancelled, so streams it still has open are closed, and it is forgotten.
     */
    fun endRead(read: Read) {
        synchronized(lock) { reads.remove(read) }
        read.cancel()
    }

    fun isInWindow(path: Path): Boolean = synchronized(lock) { isInWindowLocked(path) }

    private fun isInWindowLocked(path: Path): Boolean {
        if (selected < 0) {
            return true
        }
        if (pages.none { it == path }) {
            // Not a page of this viewer, e.g. a read of another screen. The window does not
            // know where it is, so it does not cancel it.
            return true
        }
        return ((selected - 1)..(selected + 1)).any { pages.getOrNull(it) == path }
    }

    /**
     * A viewer read of [path] that Coil or a decoder opens without the bind's own [Read]. It
     * joins the newest read of [path] that is not cancelled, or a cancelled one if the page is
     * outside the window.
     */
    fun readFor(path: Path): Read {
        synchronized(lock) {
            val ofPath = reads.filter { it.path == path }
            ofPath.lastOrNull { !it.isCancelled }?.let { return it }
            ofPath.lastOrNull()?.let { return it }
        }
        return newRead(path)
    }

    /** [inputStream], which fails its next read once [read] is cancelled. */
    fun cancellable(inputStream: InputStream, read: Read): InputStream =
        CancellableInputStream(inputStream, read)

    private class CancellableInputStream(
        inputStream: InputStream,
        private val read: Read
    ) : FilterInputStream(inputStream) {
        init {
            read.add(inputStream)
        }

        @Throws(IOException::class)
        override fun read(): Int {
            read.checkCancelled()
            return super.read()
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            read.checkCancelled()
            return super.read(b, off, len)
        }

        @Throws(IOException::class)
        override fun skip(n: Long): Long {
            read.checkCancelled()
            return super.skip(n)
        }

        override fun close() {
            read.remove(`in`)
            super.close()
        }
    }

    companion object {
        val shared = ViewerSwipeWindow()
    }
}

/** A viewer read was cancelled because its page left the selected page and its neighbors. */
internal class ViewerReadCancelledException : IOException("The viewer read was cancelled")
