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
internal class ViewerReadPriority {
    /**
     * The window of the viewer whose pages read here. Coil's fetcher uses [shared] and does not
     * know the adapter, so the adapter sets its window here while it is attached.
     */
    @Volatile
    internal var window: ViewerPageWindow? = null

    private val lock = Object()
    private val holds = ArrayList<Turn>()
    private val waiting = ArrayList<Waiter>()

    @Volatile
    private var currentPath: Path? = null

    private class Waiter(val path: Path, val load: ViewerPageWindow.Load?) {
        /** Resumes the waiting coroutine, or counts down the latch of a blocking thread. */
        lateinit var grant: (Turn) -> Unit

        /** The turn handed to this waiter, also read by its cancellation handler. */
        var turn: Turn? = null

        /** Set if this waiter is a read that paused between chunks and waits to go on. */
        var pausedTurn: Turn? = null

        /** Its load was cancelled because its page left the window. */
        val cancelled: Boolean
            get() = load?.isCancelled == true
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
    class Turn internal constructor(internal val path: Path, internal val load: ViewerPageWindow.Load?) {
        internal val released = AtomicBoolean()

        /** Paused between two chunks so that a waiting read with more priority can read. */
        internal val paused = AtomicBoolean()

        /** Counts for the turn: not ended and not paused. */
        internal val active: Boolean
            get() = !released.get() && !paused.get()

        /** The load of this read was cancelled because its page left the window. */
        internal val isCancelled: Boolean
            get() = load?.isCancelled == true
    }

    /**
     * The load a read of [path] belongs to: the newest load of [path] that is not cancelled, or
     * a cancelled one if there is none. A read that starts after its page left the window
     * belongs to the cancelled load and stops at once.
     */
    private fun loadFor(path: Path, given: ViewerPageWindow.Load?): ViewerPageWindow.Load? {
        if (given != null) {
            return given
        }
        val loads = window?.loadsOf(path).orEmpty()
        return loads.lastOrNull { !it.isCancelled } ?: loads.lastOrNull()
    }

    /** Called on the main thread when the selected page changes. */
    fun onPageSelected(path: Path?) {
        currentPath = path
    }

    /** Whether [path] is the selected page. */
    fun isCurrent(path: Path): Boolean = currentPath == path

    internal val waitingCount: Int
        get() = synchronized(lock) { waiting.size }

    /** Waits for a hold on the turn of [path]. Throws if the caller is cancelled while it waits. */
    @OptIn(InternalCoroutinesApi::class)
    suspend fun acquire(path: Path, load: ViewerPageWindow.Load? = null): Turn {
        val readLoad = loadFor(path, load)
        return suspendCancellableCoroutine { continuation ->
            val waiter = Waiter(path, readLoad)
            waiter.grant = { turn -> continuation.resume(turn) { _, turn, _ -> release(turn) } }
            val turn = synchronized(lock) { tryStartLocked(path, waiter, readLoad) }
            if (turn != null) {
                continuation.resume(turn) { _, turn, _ -> release(turn) }
                return@suspendCancellableCoroutine
            }
            val cancelWait: () -> Unit = {
                val grantedTurn = synchronized(lock) {
                    if (waiter.turn == null) {
                        waiting.remove(waiter)
                    }
                    waiter.turn
                }
                // Granted in the moment the caller was cancelled: nobody else ends this hold.
                grantedTurn?.let { release(it) }
                Unit
            }
            continuation.invokeOnCancellation { cancelWait() }
            readLoad?.onCancel(cancelWait)
        }
    }

    /**
     * Waits for a hold on the turn of [path] on a thread that is not a coroutine, e.g. the decoder
     * thread of the large image view. The wait is not interrupted.
     */
    @Throws(StaleDecoderException::class)
    fun acquireBlocking(
        path: Path,
        load: ViewerPageWindow.Load? = null,
        isCurrent: () -> Boolean = { true }
    ): Turn {
        val readLoad = loadFor(path, load)
        val latch = CountDownLatch(1)
        val waiter = Waiter(path, readLoad)
        waiter.grant = { latch.countDown() }
        val turn = synchronized(lock) { tryStartLocked(path, waiter, readLoad) }
        if (turn != null) {
            return turn
        }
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
            if (!isCurrent() || readLoad?.isCancelled == true) {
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
        val granted = waiter.turn
        if (granted == null || !isCurrent() || readLoad?.isCancelled == true) {
            // The view shows another image now. Do not keep the turn from the selected image.
            granted?.let { release(it) }
            throw StaleDecoderException(null)
        }
        return granted
    }

    /**
     * Starts at once if no turn is held, if the held turn is of the same path, or if no hold is
     * active any more because every hold was paused between two chunks for a read with more
     * priority, or cancelled.
     */
    private fun tryStartLocked(path: Path, waiter: Waiter, load: ViewerPageWindow.Load?): Turn? {
        if (canStartLocked(path)) {
            return newTurnLocked(path, load)
        }
        waiting += waiter
        return null
    }

    private fun newTurnLocked(path: Path, load: ViewerPageWindow.Load?): Turn =
        Turn(path, load).also { turn ->
            holds += turn
            // A cancelled load gives its turn back even while it waits paused between chunks.
            load?.onCancel {
                val next = synchronized(lock) {
                    if (turn.released.get() || !turn.paused.get()) {
                        null
                    } else {
                        waiting.removeAll { it.pausedTurn === turn }
                        holds.remove(turn)
                        turn.released.set(true)
                        handOverLocked()
                    }
                }
                next?.let { it.grant(it.turn!!) }
            }
        }

    /**
     * A read of [path] may start if no hold of another path is active and no paused hold of
     * another path ranks before it.
     */
    private fun canStartLocked(path: Path): Boolean {
        if (holds.any { it.active && it.path != path }) {
            return false
        }
        val rank = rankLocked(path)
        return holds.none { it.paused.get() && !it.released.get() && it.path != path && rankLocked(it.path) <= rank }
    }

    /** The rank of a read: the selected page first, then its neighbors, then the rest. */
    private fun rankLocked(path: Path): Int = when {
        currentPath == path -> 0
        window?.isNeighbor(path) == true -> 1
        else -> 2
    }

    /** Whether a waiting read ranks before a read of [path]. */
    private fun higherPriorityWaitsLocked(path: Path): Boolean {
        val rank = rankLocked(path)
        return waiting.any { !it.cancelled && rankLocked(it.path) < rank }
    }

    /**
     * Picks the next waiting read: the selected page first, then its neighbors, then the oldest
     * other read. Waiting reads whose load was cancelled are dropped.
     */
    private fun nextWaiterLocked(): Waiter? {
        waiting.removeAll { it.cancelled }
        while (waiting.isNotEmpty()) {
            val index = waiting.indices.minByOrNull { rankLocked(waiting[it].path) } ?: 0
            val candidate = waiting[index]
            if (!canStartLocked(candidate.path)) {
                return null
            }
            return waiting.removeAt(index)
        }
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
            holds.remove(turn)
            handOverLocked()
        }
        next?.let { it.grant(it.turn!!) }
    }

    /** Hands the turn to the next waiting read if no hold is active. Wakes paused reads. */
    private fun handOverLocked(): Waiter? {
        if (holds.any { it.active }) {
            return null
        }
        // Waiting reads that paused between chunks and lost their hold meanwhile (their stream
        // was closed) are dropped. They would otherwise take this hand-over and leave the reads
        // behind them waiting for good.
        waiting.removeAll { it.pausedTurn?.released?.get() == true }
        val next = nextWaiterLocked()
        if (next != null) {
            val pausedTurn = next.pausedTurn
            if (pausedTurn != null) {
                pausedTurn.paused.set(false)
            } else {
                next.turn = newTurnLocked(next.path, next.load)
            }
        }
        lock.notifyAll()
        return next?.takeIf { it.pausedTurn == null }
    }

    /**
     * Called before a read of a chunk of the stream that holds [turn]. Throws if the load was
     * cancelled because its page left the window. If a waiting read has more priority, e.g. the
     * selected page waits while a neighbor reads, this hold is paused and waits until it gets the
     * turn again. A read of the selected page, or one that nobody outranks, goes on without
     * waiting. The stream stays open meanwhile, so the read continues where it stopped and the
     * load is not started again.
     */
    @Throws(ViewerLoadCancelledException::class)
    fun beforeChunk(turn: Turn) {
        val toGrant = synchronized(lock) {
            turn.load?.checkCancelled()
            if (turn.released.get() || !higherPriorityWaitsLocked(turn.path)) {
                return
            }
            turn.paused.set(true)
            waiting += Waiter(turn.path, turn.load).also { it.pausedTurn = turn }
            handOverLocked()
        }
        toGrant?.let { it.grant(it.turn!!) }
        var interrupted = false
        synchronized(lock) {
            while (turn.paused.get() && !turn.released.get() && turn.load?.isCancelled != true) {
                try {
                    lock.wait(CHUNK_PAUSE_CHECK_MILLIS)
                } catch (e: InterruptedException) {
                    interrupted = true
                }
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt()
        }
        turn.load?.checkCancelled()
    }

    /**
     * Opens [path] for a viewer read and holds its turn until the stream is closed, so the bytes
     * Coil or the decoder reads afterwards are part of the same turn.
     */
    @Throws(IOException::class)
    suspend fun openSuspending(
        path: Path,
        timing: ViewerLoadTiming? = null,
        load: ViewerPageWindow.Load? = null,
        open: () -> InputStream
    ): InputStream {
        val waitStart = System.nanoTime()
        val turn = acquire(path, load)
        timing?.addTurnWait(System.nanoTime() - waitStart)
        return openHoldingTurn(turn, timing, open)
    }

    @Throws(IOException::class, StaleDecoderException::class)
    fun openBlocking(
        path: Path,
        timing: ViewerLoadTiming? = null,
        load: ViewerPageWindow.Load? = null,
        isCurrent: () -> Boolean = { true },
        open: () -> InputStream
    ): InputStream {
        val waitStart = System.nanoTime()
        val turn = acquireBlocking(path, load, isCurrent)
        timing?.addTurnWait(System.nanoTime() - waitStart)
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
        val turnStream = TurnInputStream(timedStream, this, turn)
        return turn.load?.cancellable(turnStream) ?: turnStream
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

    /**
     * Holds the turn of the viewer while the stream is open. Before every read it lets a waiting
     * read with more priority read first, and stops if its load was cancelled.
     */
    private class TurnInputStream(
        inputStream: InputStream,
        private val priority: ViewerReadPriority,
        private val turn: Turn
    ) : FilterInputStream(inputStream) {
        @Throws(IOException::class)
        override fun read(): Int {
            priority.beforeChunk(turn)
            return super.read()
        }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            priority.beforeChunk(turn)
            return super.read(b, off, len)
        }

        @Throws(IOException::class)
        override fun skip(n: Long): Long {
            priority.beforeChunk(turn)
            return super.skip(n)
        }

        override fun close() {
            try {
                super.close()
            } finally {
                priority.release(turn)
            }
        }
    }

    companion object {
        /** Shared by the viewer and Coil's fetcher, which the viewer does not construct. */
        val shared = ViewerReadPriority()

        /** How often a blocking wait for a turn looks whether its image is still shown. */
        private const val STALE_CHECK_MILLIS = 200L

        /** How often a read paused between chunks looks whether its load was cancelled. */
        private const val CHUNK_PAUSE_CHECK_MILLIS = 100L
    }
}

/**
 * Whether [path] is on a remote share whose reads are serialized, e.g. NFS. Decided by the path's
 * type, not by isRemotePath: a path of another type, e.g. a test double, counts as local.
 */
internal val Path.isRemotePathSafe: Boolean
    get() = this is NfsPath || isSmbPath || isSftpPath || isFtpPath || isWebDavPath
