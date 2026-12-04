/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * The pages around the selected one whose loads may run: the selected page and its two
 * neighbors.
 *
 * RecyclerView keeps pages the user has swiped past bound in its view cache, and the decoder
 * threads of the large image view are not stopped when their view is recycled. Without this,
 * every page swiped past keeps reading its file, and on a remote share those reads hold up the
 * selected image. A load outside the window is cancelled instead: its reads stop at their next
 * chunk, and it gives its viewer turn back.
 */
internal class ViewerPageWindow {
    /** The load of one bind of a page. Cancelled when the page leaves the window. */
    class Load internal constructor(val path: Path) {
        /** Running number of this load, for the viewer debug log. */
        val id: Int = nextId.getAndIncrement()

        private val cancelled = AtomicBoolean()
        private val listenerLock = Any()
        private val listeners = ArrayList<() -> Unit>()

        val isCancelled: Boolean
            get() = cancelled.get()

        internal fun cancel() {
            val toCall: List<() -> Unit>
            synchronized(listenerLock) {
                if (!cancelled.compareAndSet(false, true)) {
                    return
                }
                toCall = listeners.toList()
                listeners.clear()
            }
            // Called without the lock: a listener takes the lock of the viewer turns.
            for (listener in toCall) {
                listener()
            }
        }

        /**
         * Calls [listener] when this load is cancelled, or at once if it is cancelled already.
         * Used to take a waiting read out of the queue for a viewer turn.
         */
        fun onCancel(listener: () -> Unit) {
            val cancelledAlready = synchronized(listenerLock) {
                if (isCancelled) {
                    true
                } else {
                    listeners += listener
                    false
                }
            }
            // Called without the lock: a listener takes the lock of the viewer turns.
            if (cancelledAlready) {
                listener()
            }
        }

        @Throws(ViewerLoadCancelledException::class)
        fun checkCancelled() {
            if (isCancelled) {
                throw ViewerLoadCancelledException()
            }
        }

        /** [inputStream], which stops reading once this load is cancelled. */
        fun cancellable(inputStream: InputStream): InputStream =
            CancellableInputStream(inputStream, this)

        companion object {
            private val nextId = AtomicInteger(1)
        }
    }

    private val lock = Any()
    private var pages: List<Path> = emptyList()
    private var selected = -1
    private val loads = ArrayList<Load>()

    /** Every load of [path], oldest first, also cancelled ones that have not ended. */
    fun loadsOf(path: Path): List<Load> = synchronized(lock) { loads.filter { it.path == path } }

    /** The load of [path] has ended. */
    fun endLoad(load: Load) {
        synchronized(lock) { loads.remove(load) }
    }

    /** The pages of the viewer, in order. */
    fun setPages(pages: List<Path>) {
        synchronized(lock) {
            this.pages = pages.toList()
            selected = selected.coerceAtMost(this.pages.lastIndex)
        }
    }

    /** The page at [position] is selected. Loads of pages outside the window are cancelled. */
    fun onPageSelected(position: Int) {
        val cancelled = synchronized(lock) {
            selected = position
            loads.filter { !isInWindowLocked(it.path) }.also { loads.removeAll(it.toSet()) }
        }
        cancelled.forEach { it.cancel() }
    }

    /** A new load of [path]. If [path] is outside the window, the load is cancelled at once. */
    fun newLoad(path: Path): Load {
        val load = Load(path)
        val outside = synchronized(lock) {
            if (isInWindowLocked(path)) {
                loads += load
                false
            } else {
                true
            }
        }
        if (outside) {
            load.cancel()
        }
        return load
    }

    /** The selected page, or null if there is none. */
    val currentPath: Path?
        get() = synchronized(lock) { pages.getOrNull(selected) }

    /** Whether [path] is the selected page or one of its two neighbors. */
    fun isInWindow(path: Path): Boolean = synchronized(lock) { isInWindowLocked(path) }

    /** Whether [path] is one of the two neighbors of the selected page. */
    fun isNeighbor(path: Path): Boolean = synchronized(lock) {
        isInWindowLocked(path) && !isCurrentLocked(path)
    }

    /** Whether [path] is the selected page. */
    fun isCurrent(path: Path): Boolean = synchronized(lock) { isCurrentLocked(path) }

    private fun isCurrentLocked(path: Path): Boolean = pages.getOrNull(selected) == path

    private fun isInWindowLocked(path: Path): Boolean {
        if (selected < 0) {
            // No page is selected yet: nothing is known to be outside the window.
            return true
        }
        return ((selected - 1)..(selected + 1)).any { pages.getOrNull(it) == path }
    }

    /** Forgets all pages and loads. The viewer calls it when it closes. */
    fun clear() {
        synchronized(lock) {
            pages = emptyList()
            selected = -1
            loads.clear()
        }
    }

    internal val activeLoadCount: Int
        get() = synchronized(lock) { loads.size }

    private class CancellableInputStream(
        inputStream: InputStream,
        private val load: Load
    ) : FilterInputStream(inputStream) {
        @Throws(IOException::class)
        override fun read(): Int {
            load.checkCancelled()
            return super.read()
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            load.checkCancelled()
            return super.read(b, off, len)
        }

        @Throws(IOException::class)
        override fun skip(n: Long): Long {
            load.checkCancelled()
            return super.skip(n)
        }
    }
}

/** A viewer load that was cancelled because its page is outside the selected page's window. */
internal class ViewerLoadCancelledException : IOException("The viewer load was cancelled")
