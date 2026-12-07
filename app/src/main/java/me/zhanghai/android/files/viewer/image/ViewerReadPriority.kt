/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.suspendCancellableCoroutine
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.provider.webdav.isWebDavPath
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets the image the user looks at read from a remote share before the pages around it.
 *
 * All calls on one NFS mount share one libnfs context and its lock, so reads run one after
 * another in the order they reach that lock. [NeighborPreloadGate] keeps neighbor pages from
 * starting before the selected image has loaded, but a page the user has swiped past keeps
 * reading: its holder may sit in RecyclerView's view cache, which does not recycle it, and a
 * blocking read does not stop when its coroutine is cancelled. Every page the user swipes past
 * can therefore put another full read ahead of the selected image.
 *
 * The viewer's own reads of remote files, i.e. the image info, the full image Coil decodes and
 * the large image decoder, take a turn here before they open the file. One turn at a time. When a
 * turn ends, a waiting read of the selected image gets it next, otherwise the oldest waiting read.
 * A read that is cancelled while it waits for its turn never opens the file.
 */
internal class ViewerReadPriority(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    private val lock = Any()
    private var holderPath: Path? = null
    private var holds = 0
    private val waiting = ArrayList<Waiter>()

    @Volatile
    private var currentPath: Path? = null

    @Volatile
    private var selectedAtMillis = 0L

    private class Waiter(val path: Path) {
        /** Resumes the waiting coroutine, or counts down the latch of a blocking thread. */
        lateinit var grant: (Turn) -> Unit

        /** The turn handed to this waiter, also read by its cancellation handler. */
        var turn: Turn? = null
    }

    /**
     * One turn. [release] may be called from the owner and from its cancellation handler, and
     * ends the turn only once.
     */
    /**
     * A hold on the turn of [path]. Each read takes its own hold, from before it opens the file
     * until it closes the stream. Reads of the same path may hold the turn together. The turn is
     * free again when the last hold of it has ended.
     */
    class Turn internal constructor(internal val path: Path) {
        internal val released = AtomicBoolean()
    }

    /** Called on the main thread when the selected page changes. */
    fun onPageSelected(path: Path?) {
        // Called again for the same page, e.g. after a restore: it was not selected anew.
        if (path != currentPath) {
            selectedAtMillis = clock()
        }
        currentPath = path
    }

    /**
     * When [path] was selected, in milliseconds of the viewer's load timing clock, or null if it
     * is not the selected page.
     */
    fun selectedAt(path: Path): Long? = selectedAtMillis.takeIf { currentPath == path }

    /** Whether [path] is the selected page. */
    fun isCurrent(path: Path): Boolean = currentPath == path

    internal val waitingCount: Int
        get() = synchronized(lock) { waiting.size }

    /**
     * Whether a read of [path] holds the turn or waits for it. A load that does neither, e.g. one
     * that decodes bytes it has read already, keeps no other read waiting.
     */
    fun isHoldingOrWaiting(path: Path): Boolean =
        synchronized(lock) { holderPath == path || waiting.any { it.path == path } }

    /** Waits for a hold on the turn of [path]. Throws if the caller is cancelled while it waits. */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun acquire(path: Path, onQueued: ((Int) -> Unit)? = null): Turn {
        return suspendCancellableCoroutine { continuation ->
            val waiter = Waiter(path)
            waiter.grant = { turn -> continuation.resume(turn) { _, turn, _ -> release(turn) } }
            var queueLength = 0
            val turn = synchronized(lock) {
                tryStartLocked(path, waiter).also { if (it == null) queueLength = waiting.size }
            }
            if (turn != null) {
                continuation.resume(turn) { _, turn, _ -> release(turn) }
                return@suspendCancellableCoroutine
            }
            onQueued?.invoke(queueLength)
            continuation.invokeOnCancellation {
                val grantedTurn = synchronized(lock) {
                    if (waiter.turn == null) {
                        waiting.remove(waiter)
                    }
                    waiter.turn
                }
                // Granted in the moment the caller was cancelled: nobody else ends this hold.
                grantedTurn?.let { release(it) }
            }
        }
    }

    /**
     * [acquire], adding the time waited to [timing]. The wait is counted also when it ends by
     * cancellation, so the timing line of a load cancelled in the queue shows that it queued.
     */
    suspend fun acquire(path: Path, timing: ViewerLoadTiming?): Turn {
        val waitStart = System.nanoTime()
        try {
            return acquire(path, timing?.let { it::noteQueued })
        } finally {
            timing?.addTurnWait(System.nanoTime() - waitStart)
        }
    }

    /**
     * Waits for a hold on the turn of [path] on a thread that is not a coroutine, e.g. the decoder
     * thread of the large image view. The wait is not interrupted.
     */
    @Throws(StaleDecoderException::class)
    fun acquireBlocking(
        path: Path,
        onQueued: ((Int) -> Unit)? = null,
        isCurrent: () -> Boolean = { true }
    ): Turn {
        val latch = CountDownLatch(1)
        val waiter = Waiter(path)
        waiter.grant = { latch.countDown() }
        var queueLength = 0
        val turn = synchronized(lock) {
            tryStartLocked(path, waiter).also { if (it == null) queueLength = waiting.size }
        }
        if (turn != null) {
            return turn
        }
        onQueued?.invoke(queueLength)
        var interrupted = false
        while (true) {
            try {
                // Wakes up now and then to see whether the image is still shown.
                if (latch.await(STALE_CHECK_MILLIS, TimeUnit.MILLISECONDS)) {
                    break
                }
            } catch (e: InterruptedException) {
                interrupted = true
            }
            if (!isCurrent()) {
                val grantedTurn = synchronized(lock) {
                    if (waiter.turn == null) {
                        waiting.remove(waiter)
                    }
                    waiter.turn
                }
                if (grantedTurn == null) {
                    if (interrupted) {
                        Thread.currentThread().interrupt()
                    }
                    throw StaleDecoderException(null)
                }
                // Granted in the moment the image changed: fall through and hand it back below.
                break
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
        val granted = waiter.turn!!
        if (!isCurrent()) {
            // The view shows another image now. Do not keep the turn from the selected image.
            release(granted)
            throw StaleDecoderException(null)
        }
        return granted
    }

    /** Starts at once if no turn is held, or if the held turn is of the same path. */
    private fun tryStartLocked(path: Path, waiter: Waiter): Turn? {
        val holder = holderPath
        if (holder == null) {
            holderPath = path
            holds = 1
            return Turn(path)
        }
        if (holder == path) {
            holds++
            return Turn(path)
        }
        waiting += waiter
        return null
    }

    /**
     * Ends [turn]. When it was the last hold of the held turn, the next turn goes to a waiting
     * read of the selected image, if any, otherwise to the oldest waiting read.
     */
    fun release(turn: Turn) {
        if (!turn.released.compareAndSet(false, true)) {
            return
        }
        val next = synchronized(lock) {
            if (holderPath != turn.path) {
                // Cannot happen unless a hold is ended for a turn that is not held any more.
                return
            }
            holds--
            if (holds > 0) {
                return
            }
            val current = currentPath
            val index = waiting.indexOfFirst { it.path == current }
                .takeIf { it >= 0 } ?: if (waiting.isNotEmpty()) 0 else -1
            if (index < 0) {
                holderPath = null
                null
            } else {
                waiting.removeAt(index).also {
                    it.turn = Turn(it.path)
                    holderPath = it.path
                    holds = 1
                }
            }
        }
        next?.let { it.grant(it.turn!!) }
    }

    /**
     * Opens [path] for a viewer read and holds its turn until the stream is closed, so the bytes
     * Coil or the decoder reads afterwards are part of the same turn.
     */
    @Throws(IOException::class)
    suspend fun openSuspending(
        path: Path,
        timing: ViewerLoadTiming? = null,
        open: () -> InputStream
    ): InputStream {
        val turn = acquire(path, timing)
        return openHoldingTurn(turn, timing, open)
    }

    @Throws(IOException::class, StaleDecoderException::class)
    fun openBlocking(
        path: Path,
        timing: ViewerLoadTiming? = null,
        isCurrent: () -> Boolean = { true },
        open: () -> InputStream
    ): InputStream {
        val waitStart = System.nanoTime()
        val turn = try {
            acquireBlocking(path, timing?.let { it::noteQueued }, isCurrent)
        } finally {
            timing?.addTurnWait(System.nanoTime() - waitStart)
        }
        return openAndHoldTurn(turn, timing, open)
    }

    private suspend fun openHoldingTurn(
        turn: Turn,
        timing: ViewerLoadTiming?,
        open: () -> InputStream
    ): InputStream = suspendCancellableCoroutine { continuation ->
        val inputStream = try {
            openAndHoldTurn(turn, timing, open)
        } catch (t: Throwable) {
            continuation.resumeWith(Result.failure(t))
            return@suspendCancellableCoroutine
        }
        continuation.resume(inputStream) { _, stream, _ ->
            // Cancelled before the caller got the stream: nobody else closes it.
            runCatching { stream.close() }
        }
    }

    private fun openAndHoldTurn(
        turn: Turn,
        timing: ViewerLoadTiming?,
        open: () -> InputStream
    ): InputStream {
        val openStart = System.nanoTime()
        val inputStream = try {
            open()
        } catch (t: Throwable) {
            release(turn)
            throw t
        } finally {
            timing?.addOpen(System.nanoTime() - openStart)
        }
        val timedStream = if (timing != null) TimedInputStream(inputStream, timing) else inputStream
        return TurnInputStream(timedStream) { release(turn) }
    }

    internal class TimedInputStream(
        inputStream: InputStream,
        private val timing: ViewerLoadTiming
    ) : FilterInputStream(inputStream) {
        override fun read(): Int {
            val start = System.nanoTime()
            val result = super.read()
            timing.addRead(System.nanoTime() - start, if (result >= 0) 1 else 0)
            return result
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val start = System.nanoTime()
            val result = super.read(b, off, len)
            timing.addRead(System.nanoTime() - start, result)
            return result
        }
    }

    private class TurnInputStream(
        inputStream: InputStream,
        private val releaseTurn: () -> Unit
    ) : FilterInputStream(inputStream) {
        override fun close() {
            try {
                super.close()
            } finally {
                releaseTurn()
            }
        }
    }

    /**
     * Runs [block] in a turn of [path], waiting for it on this thread like [acquireBlocking], and
     * adds the time waited to [timing] as decode wait.
     */
    @Throws(StaleDecoderException::class)
    fun <T> inTurnBlocking(
        path: Path,
        timing: ViewerLoadTiming?,
        isCurrent: () -> Boolean,
        block: () -> T
    ): T {
        val waitStart = System.nanoTime()
        val turn = try {
            acquireBlocking(path, isCurrent = isCurrent)
        } finally {
            timing?.addDecodeWait(System.nanoTime() - waitStart)
        }
        try {
            return block()
        } finally {
            release(turn)
        }
    }

    companion object {
        /** Shared by the viewer and Coil's fetcher, which the viewer does not construct. */
        val shared = ViewerReadPriority()

        /**
         * Turns for the large image view's decodes, apart from the read turns: one image decodes
         * at a time, the selected image first. A neighbor that decodes at the same time as the
         * selected image made both of them about twice as slow on a phone, and its decode does
         * not hold up any read.
         */
        val decodes = ViewerReadPriority()

        /** The page of [path] is selected: its reads and decodes go first. */
        fun selectPage(path: Path?) {
            shared.onPageSelected(path)
            decodes.onPageSelected(path)
        }

        /** How often a blocking wait for a turn looks whether its image is still shown. */
        private const val STALE_CHECK_MILLIS = 200L
    }
}

/**
 * Whether [path] is on a remote share whose reads are serialized, e.g. NFS. Decided by the path's
 * type, not by isRemotePath: a path of another type, e.g. a test double, counts as local.
 */
internal val Path.isRemotePathSafe: Boolean
    get() = this is NfsPath || isSmbPath || isSftpPath || isFtpPath || isWebDavPath
