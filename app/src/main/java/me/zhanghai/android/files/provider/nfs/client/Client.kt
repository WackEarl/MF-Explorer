/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.os.Looper
import android.system.OsConstants
import android.util.Log
import androidx.annotation.VisibleForTesting
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.debuglog.DiagnosticLines
import me.zhanghai.android.files.provider.common.ByteString
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.withValidEntryNames
import me.zhanghai.android.files.provider.nfs.NfsPath
import me.zhanghai.android.files.util.LogRedaction
import java.io.File
import java.io.IOException
import java.util.concurrent.locks.ReentrantLock

/**
 * One mounted libnfs context per authority. Contexts are not thread-safe, and a file handle can
 * only be used on the context that opened it, so every call takes that mount's lock instead of
 * handing out a second context. A pool would deadlock a same-thread copy that has a read channel
 * and a write channel open together.
 */
internal object Client {
    private const val TAG = "NfsClient"
    private const val LISTED_STAT_SIZE = 13

    private val table = MountTable<Authority, Mount>()

    /** Replaces libnfs in unit tests. Null in the app. */
    @VisibleForTesting
    @Volatile
    internal var nfsForTest: NfsApi? = null

    private val nfs: NfsApi
        get() = nfsForTest ?: NfsNative
    private val incompleteFiles by lazy {
        IncompleteFiles<Authority, ByteString, NfsPath>().apply {
            val file = File(application.noBackupFilesDir, "nfs-pending-deletes")
            restorePending(PendingDeleteStore.load(file))
            onPendingChanged = { PendingDeleteStore.save(file, it) }
        }
    }

    /**
     * [MountTable.State.stale]: the network this context was mounted on is gone, or one of its
     * calls failed in transport. The next path call takes it out of service; open files keep
     * using it until they are closed.
     */
    private class Mount(
        authority: Authority,
        var context: Long,
        val lock: ReentrantLock = ReentrantLock()
    ) : MountTable.State<Authority>(authority) {
        /** Lets a non-pipeline read give way to a list, open or stat waiting for [lock]. */
        val gate = WaiterGate(lock)

        /**
         * Held while [context] is destroyed, and by [abortSessions], which runs while another
         * thread holds [lock] and must not see the context freed under it.
         */
        val destroyLock = ReentrantLock()
    }

    interface Path {
        val authority: Authority
        val remoteBytes: ByteArray
    }

    /** Keeps the mounted context alive while a file system for this authority is open. */
    fun pin(authority: Authority) {
        table.pin(authority)
    }

    /** Drops a file-system pin and frees the context when nothing is using it. */
    fun unpin(authority: Authority) {
        val mount = table.unpin(authority)
        if (mount != null) {
            reap(mount)
        }
    }

    /**
     * A network is gone. Ends the TCP sessions that ran over it, also those that only open files
     * still use, so calls blocked on them fail now instead of after the RPC timeout: a copy that
     * lost the network showed its error after 32 s instead of 2 s (rc2 finding B5).
     *
     * [remainingAddresses] are the local addresses of the networks that are still up, or null if
     * unknown. A session whose local address is still among them is kept, see
     * [NfsTimeouts.abortOnNetworkLoss]. Does not wait for the mount locks; a context that is being
     * destroyed is skipped.
     */
    fun abortSessions(remainingAddresses: List<ByteArray>?) {
        for (mount in table.allMounts()) {
            if (!NfsTimeouts.abortOnNetworkLoss(mount.authority.host)) {
                // Loopback does not depend on the lost network: keep it in service.
                continue
            }
            if (!mount.destroyLock.tryLock()) {
                continue
            }
            try {
                val context = mount.context
                if (context == 0L) {
                    continue
                }
                val localAddress = nfs.localAddress(context)
                if (!NfsTimeouts.abortOnNetworkLoss(
                        mount.authority.host, localAddress, remainingAddresses
                    )) {
                    continue
                }
                mount.abortSession()
                Log.i(TAG, "Network lost, ending the NFS session " +
                    "(open files: ${mount.files})")
                nfs.shutdownSocket(context)
            } finally {
                mount.destroyLock.unlock()
            }
        }
    }

    /**
     * The default network was lost or replaced. Contexts are taken out of service now, so the
     * next call mounts on the current network. One with open files stays alive for them only.
     * A context with a call in progress is marked stale and replaced by the next [use].
     */
    fun onNetworkChanged() {
        for (mount in table.currentMounts()) {
            mount.markStale()
            if (!mount.lock.tryLock()) {
                Log.i(TAG, "NFS context is busy, replacing it on next use")
                continue
            }
            try {
                if (mount.alive) {
                    Log.i(
                        TAG, "Retiring NFS context after a network " +
                            "change (open files: ${mount.files})"
                    )
                    retireLocked(mount)
                }
            } finally {
                mount.lock.unlock()
            }
        }
        logRetiredContexts()
    }

    /** Retired contexts that open files still keep alive, so a leak shows up in the log. */
    private fun logRetiredContexts() {
        for (mount in table.allMounts()) {
            val detachedAt = mount.detachedAtNanos
            if (!mount.detached || detachedAt == 0L || mount.context == 0L) {
                continue
            }
            Log.w(TAG, "Retired NFS context still alive after " +
                "${millisSince(detachedAt) / 1000} s (open files: ${mount.files})")
        }
    }

    private fun millisSince(startNanos: Long): Long = (System.nanoTime() - startNanos) / 1_000_000

    private fun checkThread() {
        check(Looper.myLooper() != Looper.getMainLooper()) { "NFS I/O on the main thread" }
    }

    private fun mount(authority: Authority): Mount {
        table.current(authority)?.let { return it }
        Log.i(TAG, "Mounting a new NFS context")
        val context = nfs.create(
            authority.uid, authority.gid, NfsTimeouts.MOUNT_TIMEOUT_MILLIS
        )
        if (context == 0L) {
            throw error(0L, authority.host)
        }
        val host = authority.host.let {
            if (it.startsWith('[') && it.endsWith(']')) it.substring(1, it.length - 1) else it
        }
        // One UI port covers both protocols. Zero leaves discovery to the portmapper.
        val port = authority.nfsPort
        val rc = nfs.mount(
            context, host, authority.export.toByteArray(), port, port
        )
        if (rc != 0) {
            val exception = error(context, authority.export)
            nfs.destroy(context)
            throw exception
        }
        nfs.setTimeout(context, NfsTimeouts.RPC_TIMEOUT_MILLIS)
        val mount = Mount(authority, context)
        val installed = table.install(mount)
        if (installed !== mount) {
            nfs.destroy(context)
        }
        return installed
    }

    /**
     * Runs [block] on the current context of [authority], mounting it first if there is none.
     * A transport failure drops the context and is retried once, see [CallAttempt].
     *
     * @param replay run [block] once more on a new context after a dead session was dropped.
     * Only for calls that are safe to repeat. A retried mkdir, unlink, rename or close would
     * apply twice or use a file handle from the destroyed context.
     * @param waiter list, stat and an open outside a thumbnail: a non-pipeline read does not
     * take the mount lock while one of these is waiting for it.
     */
    private inline fun <R> use(
        authority: Authority,
        replay: Boolean = false,
        waiter: Boolean = false,
        block: (Mount) -> R
    ): R {
        checkThread()
        val start = System.nanoTime()
        val attempt = CallAttempt(replay)
        while (true) {
            failIfOffline(authority, attempt)
            val mountStart = System.nanoTime()
            val mount = mountOrFail(authority, attempt)
            val replayTimeout = attempt.replayTimeoutMillis(millisSince(mountStart))
            lockFor(mount, waiter)
            var timeoutChanged = false
            try {
                if (!isServingLocked(mount)) {
                    continue
                }
                try {
                    prepareLocked(mount)
                    timeoutChanged = shortenTimeoutLocked(mount, replayTimeout)
                    return block(mount)
                } catch (e: ClientException) {
                    attempt.withFirstFailure(e)
                    val transport = e.isTransportFailure()
                    if (transport) {
                        logTransportFailure(mount, e)
                        // Not for new calls any more. Open files stay on it until closed.
                        mount.markStale()
                    }
                    when (attempt.onFailure(e, transport, millisSince(start))) {
                        CallAttempt.Next.FAIL -> {}
                        CallAttempt.Next.RETIRE_AND_FAIL -> retireLocked(mount)
                        CallAttempt.Next.RETIRE_AND_REPLAY -> {
                            retireLocked(mount)
                            continue
                        }
                    }
                    throw e.withCredentials(authority.uid, authority.gid)
                }
            } finally {
                if (timeoutChanged && mount.alive && mount.context != 0L) {
                    nfs.setTimeout(mount.context, NfsTimeouts.RPC_TIMEOUT_MILLIS)
                }
                mount.lock.unlock()
                reap(mount)
            }
        }
    }

    /** Fails at once while there is no network, instead of waiting for a timeout. */
    private fun failIfOffline(authority: Authority, attempt: CallAttempt) {
        if (NfsTimeouts.failWithoutNetwork(NfsNetworkMonitor.isNetworkAvailable, authority.host)) {
            throw attempt.withFirstFailure(
                exception(OsConstants.ENETUNREACH, "Network is unreachable")
            )
        }
    }

    private fun mountOrFail(authority: Authority, attempt: CallAttempt): Mount =
        try {
            mount(authority)
        } catch (e: ClientException) {
            throw attempt.withFirstFailure(e)
        }

    private fun lockFor(mount: Mount, waiter: Boolean) {
        if (waiter) {
            mount.gate.lockAsWaiter()
        } else {
            mount.lock.lock()
        }
    }

    /**
     * Whether [mount], with its lock held, serves a new call. If not, it was destroyed or has
     * just been taken out of service, and the caller mounts again. Open files keep a stale
     * context; this call and later ones get a new one.
     */
    private fun isServingLocked(mount: Mount): Boolean =
        when (mount.phase) {
            MountTable.Phase.ACTIVE -> true
            MountTable.Phase.DESTROYED -> false
            MountTable.Phase.STALE, MountTable.Phase.DETACHED -> {
                Log.i(TAG, "Replacing stale NFS context (open files: ${mount.files})")
                retireLocked(mount)
                false
            }
        }

    /** Checks the session, and runs the deletes that wait for this server. */
    private fun prepareLocked(mount: Mount) {
        mount.ensureSession()
        if (incompleteFiles.hasPending()) {
            deletePendingLocked(mount)
        }
    }

    /** Gives a replayed call its share of the budget. Returns whether the timeout was changed. */
    private fun shortenTimeoutLocked(mount: Mount, replayTimeoutMillis: Int): Boolean {
        if (replayTimeoutMillis !in 1 until NfsTimeouts.RPC_TIMEOUT_MILLIS) {
            return false
        }
        nfs.setTimeout(mount.context, replayTimeoutMillis)
        return true
    }

    private fun logTransportFailure(mount: Mount, e: ClientException) {
        Log.w(
            TAG, "NFS transport failure (open files: " +
                "${mount.files}): errno ${e.errno}, ${LogRedaction.exceptionText(e)}"
        )
    }

    /**
     * Removes partial files whose cleanup failed while the server was unreachable, before the
     * call that found it reachable again runs. So a retried copy does not find the partial
     * target. [Mount.lock] must be held.
     */
    private fun deletePendingLocked(mount: Mount) {
        incompleteFiles.drain(mount.authority) { remote, path, maxSize, stillPending ->
            val remoteBytes = remote.borrowBytes()
            val values = nfs.stat(mount.context, remoteBytes, true)
            if (values == null || values[0] < 0) {
                val e = error(mount.context, "")
                return@drain if (e.isTransportFailure()) {
                    IncompleteFiles.Outcome.RETRY
                } else {
                    IncompleteFiles.Outcome.DONE
                }
            }
            val stat = NfsStat(values)
            if (!IncompleteFiles.isStillOurs(OsConstants.S_ISREG(stat.mode), stat.size, maxSize)) {
                Log.i(TAG, "Not deleting the incomplete file later: it changed since the failed write")
                return@drain IncompleteFiles.Outcome.DONE
            }
            // A create, mkdir or rename of this name forgets the entry under this same mount
            // lock, so nothing can take the name over between this check and the unlink.
            if (!stillPending()) {
                Log.i(TAG, "Not deleting the incomplete file later: a new file of that name was written")
                return@drain IncompleteFiles.Outcome.DONE
            }
            if (nfs.unlink(mount.context, remoteBytes) < 0) {
                val e = error(mount.context, "")
                Log.w(TAG, "Deleting the incomplete file failed: ${LogRedaction.exceptionText(e)}")
                return@drain if (e.isTransportFailure()) {
                    IncompleteFiles.Outcome.RETRY
                } else {
                    IncompleteFiles.Outcome.DONE
                }
            }
            Log.i(TAG, "Deleted the incomplete file left by a lost connection")
            path?.let { LocalWatchService.onEntryDeleted(it) }
            IncompleteFiles.Outcome.DONE
        }
    }

    /**
     * A write to [path] failed because the connection was lost. [maxSize] is the end of what
     * this process wrote to it.
     */
    internal fun markIncomplete(path: NfsPath, maxSize: Long) {
        incompleteFiles.markIncomplete(path.authority, ByteString(path.remoteBytes), path, maxSize)
    }

    /**
     * A new file of that name was created, or it was renamed or replaced, so a pending delete of
     * it must not run any more. Called with [Mount.lock] held, right after the call that took
     * the name over and before the lock is released: the pending deletes also run under it
     * ([deletePendingLocked]), and must never see the new file as the old partial one.
     */
    private fun forgetIncomplete(path: NfsPath) {
        incompleteFiles.forget(path.authority, ByteString(path.remoteBytes))
    }

    /**
     * Takes a context out of service, e.g. because its TCP session died. [Mount.lock] must be
     * held. The next [mount] opens a new one. The context is destroyed now if no file is open
     * on it, otherwise when its last file is closed.
     */
    private fun retireLocked(mount: Mount) {
        if (table.retire(mount)) {
            destroyLocked(mount)
            return
        }
        destroyIfDeadLocked(mount)
    }

    /**
     * Whether the TCP session of [mount] is gone for good: ended by [abortSessions], or down
     * after libnfs gave up reconnecting. [Mount.lock] must be held.
     */
    private fun isSessionDeadLocked(mount: Mount): Boolean =
        mount.sessionAborted || mount.context == 0L || !nfs.sessionUp(mount.context)

    /**
     * Destroys a detached context whose session is dead instead of keeping it until its last
     * file is closed, which may only be at process end. Its open files then fail with EIO in
     * [useExisting], and [closeFile] only books them. libnfs does not free the file handles of
     * a destroyed context, so their pointers cannot be reused for another handle while a channel
     * still holds them, and nothing passes them to libnfs again. [Mount.lock] must be held.
     */
    private fun destroyIfDeadLocked(mount: Mount): Boolean {
        if (!mount.alive || !mount.detached || !isSessionDeadLocked(mount)) {
            return false
        }
        Log.w(TAG, "Destroying the dead NFS context; its open files " +
            "fail until closed (open files: ${mount.files})")
        destroyLocked(mount)
        return true
    }

    private fun destroyLocked(mount: Mount) {
        mount.advanceTo(MountTable.Phase.DESTROYED)
        mount.destroyLock.lock()
        try {
            val context = mount.context
            mount.context = 0L
            if (context != 0L) {
                nfs.destroy(context)
            }
        } finally {
            mount.destroyLock.unlock()
        }
    }

    /**
     * A file handle is only valid on the context that opened it. Never mounts
     * a replacement: that would run the handle against a new context.
     */
    private inline fun <R> useExisting(
        file: Long,
        requireSession: Boolean = true,
        yieldToWaiters: Boolean = false,
        block: (Mount) -> R
    ): R {
        checkThread()
        val mount = table.mountFor(file)
            ?: throw exception(OsConstants.EIO, "NFS connection closed")
        if (yieldToWaiters) {
            mount.gate.lockYieldingToWaiters()
        } else {
            mount.lock.lock()
        }
        try {
            if (!mount.alive || mount.context == 0L) {
                throw exception(OsConstants.EIO, "NFS connection closed")
            }
            try {
                if (requireSession) {
                    mount.ensureSession()
                }
                return block(mount)
            } catch (e: ClientException) {
                if (e.isTransportFailure()) {
                    dropAfterTransportFailureLocked(mount)
                }
                throw e.withCredentials(mount.authority.uid, mount.authority.gid)
            }
        } finally {
            mount.lock.unlock()
            reap(mount)
        }
    }

    /**
     * An open file's call failed in transport. No new calls on its context; and if the session
     * is dead, nothing at all. [Mount.lock] must be held.
     */
    private fun dropAfterTransportFailureLocked(mount: Mount) {
        mount.markStale()
        if (isSessionDeadLocked(mount)) {
            retireLocked(mount)
        }
    }

    /**
     * Frees a context that has no open files and that is either detached or no longer pinned
     * by a file system. Lock order is the mount lock, then [table].
     */
    private fun reap(mount: Mount) {
        mount.lock.lock()
        try {
            if (!mount.alive) {
                return
            }
            // E.g. a call was in progress while abortSessions ended its session.
            if (mount.files > 0 && destroyIfDeadLocked(mount)) {
                return
            }
            if (!table.canDrop(mount)) {
                return
            }
            if (mount.detached) {
                Log.i(TAG, "Last file closed, destroying retired NFS context")
            }
            table.retire(mount)
            destroyLocked(mount)
        } finally {
            mount.lock.unlock()
        }
    }

    private fun Mount.ensureSession() {
        if (context == 0L || !nfs.sessionUp(context)) {
            throw exception(OsConstants.EIO, "nfs_service failed")
        }
    }

    private fun exception(errno: Int, message: String): ClientException {
        val err = if (errno != 0) errno else OsConstants.EIO
        return ClientException(err, message.takeIf { it.isNotEmpty() } ?: "NFS error $err")
    }

    private fun error(context: Long, file: String): ClientException {
        val errno = nfs.takeErrno()
        val message = if (context != 0L) nfs.getError(context) else "nfs_init_context failed"
        return exception(errno, message)
    }

    private fun check(context: Long, rc: Int, file: String) {
        if (rc < 0) {
            throw error(context, file)
        }
    }

    /**
     * Runs the deletes that failed while the server was unreachable, e.g. as soon as the
     * network is back, instead of waiting for the next call on that server. Must not run on
     * the main thread.
     */
    fun deletePendingNow() {
        if (!incompleteFiles.hasPending()) {
            return
        }
        for (authority in incompleteFiles.pendingGroups()) {
            try {
                // use() runs the pending deletes of this server before the empty block.
                use(authority) {}
            } catch (e: ClientException) {
                Log.i(TAG, "Pending deletes wait for the next call: ${LogRedaction.exceptionText(e)}")
            }
        }
    }

    fun list(directory: NfsPath): List<NfsPath> {
        val children = listRemote(directory)
        // A delete that is still pending could not run yet. Its file is about to go.
        return incompleteFiles.withoutPending(directory.authority, children) {
            ByteString(it.remoteBytes)
        }
    }

    private fun listRemote(directory: NfsPath): List<NfsPath> {
        val logEnabled = DebugLog.isEnabled
        val start = System.nanoTime()
        var listNanos = 0L
        var withAttributes = 0
        val children = use(directory.authority, replay = true, waiter = true) { mount ->
            val names = ArrayList<ByteArray>()
            val stats = ArrayList<LongArray>()
            val listStart = System.nanoTime()
            check(
                mount.context,
                nfs.list(mount.context, directory.remoteBytes, names, stats),
                directory.toString()
            )
            listNanos = System.nanoTime() - listStart
            withAttributes = stats.count { it.hasListedAttributes() }
            resolveListedNames(directory, names, stats)
        }
        if (logEnabled) {
            DebugLog.write(
                DiagnosticLines.nfsList(
                    (System.nanoTime() - start) / 1_000_000, listNanos / 1_000_000,
                    children.size, withAttributes
                )
            )
        }
        return children
    }

    /** [stats] has the attributes for the name at the same index, as far as the server sent them. */
    internal fun resolveListedNames(
        directory: NfsPath,
        names: List<ByteArray>,
        stats: List<LongArray?>
    ): List<NfsPath> =
        names.asSequence().withIndex()
            .withValidEntryNames(directory) { ByteString(it.value) }
            .map { (index, name) ->
                directory.resolve(ByteString(name)).also { child ->
                    stats.getOrNull(index)?.takeIf { it.hasListedAttributes() }
                        ?.let { child.cacheListedStat(NfsStat(it)) }
                }
            }
            .toList()

    private fun LongArray?.hasListedAttributes(): Boolean =
        this != null && size >= LISTED_STAT_SIZE && this[0] == 0L && this[1] != 0L

    fun stat(path: Path, noFollowLinks: Boolean): NfsStat {
        if (noFollowLinks && path is NfsPath) {
            path.takeListedStat()?.let { return it }
        }
        return use(path.authority, replay = true, waiter = true) { mount ->
            val values = nfs.stat(mount.context, path.remoteBytes, noFollowLinks)
                ?: throw error(mount.context, "")
            if (values[0] < 0) {
                throw error(mount.context, "")
            }
            NfsStat(values)
        }
    }

    fun mkdir(path: NfsPath, mode: Int) {
        use(path.authority) { mount ->
            check(mount.context, nfs.mkdir(mount.context, path.remoteBytes, mode), path.toString())
            forgetIncomplete(path)
        }
        LocalWatchService.onEntryCreated(path)
    }

    fun delete(path: NfsPath) {
        try {
            val attributes = stat(path, true)
            use(path.authority) { mount ->
                val rc = if (OsConstants.S_ISDIR(attributes.mode)) {
                    nfs.rmdir(mount.context, path.remoteBytes)
                } else {
                    nfs.unlink(mount.context, path.remoteBytes)
                }
                check(mount.context, rc, path.toString())
            }
        } catch (e: ClientException) {
            // The cleanup of a copy that lost the connection: delete it once it is back.
            if (e.isTransportFailure() &&
                incompleteFiles.deferDelete(path.authority, ByteString(path.remoteBytes))) {
                Log.i(TAG, "Will delete the incomplete file once the server is reachable")
                if (NfsNetworkMonitor.isNetworkAvailable) {
                    // The network may be back already, and its event has passed. Without a
                    // network the next onAvailable runs it.
                    NfsNetworkMonitor.schedulePendingDeletes()
                }
            }
            throw e
        }
        forgetIncomplete(path)
        LocalWatchService.onEntryDeleted(path)
    }

    fun rename(source: NfsPath, target: NfsPath) {
        use(source.authority) { mount ->
            check(
                mount.context,
                nfs.rename(mount.context, source.remoteBytes, target.remoteBytes),
                source.toString()
            )
            forgetIncomplete(source)
            forgetIncomplete(target)
        }
        LocalWatchService.onEntryDeleted(source)
        LocalWatchService.onEntryCreated(target)
    }

    fun readLink(path: NfsPath): ByteString =
        use(path.authority, replay = true) { mount ->
            val out = arrayOfNulls<ByteArray>(1)
            check(mount.context, nfs.readlink(mount.context, path.remoteBytes, out), path.toString())
            ByteString(out[0]!!)
        }

    fun chmod(path: Path, mode: Int) {
        use(path.authority, replay = true) { mount ->
            check(mount.context, nfs.chmod(mount.context, path.remoteBytes, mode), "")
        }
        LocalWatchService.onEntryModified(path as java8.nio.file.Path)
    }

    fun chown(path: Path, uid: Int, gid: Int) {
        use(path.authority, replay = true) { mount ->
            check(mount.context, nfs.chown(mount.context, path.remoteBytes, uid, gid), "")
        }
        LocalWatchService.onEntryModified(path as java8.nio.file.Path)
    }

    fun utimes(path: Path, atimeSec: Long, atimeNsec: Int, mtimeSec: Long, mtimeNsec: Int) {
        use(path.authority, replay = true) { mount ->
            check(
                mount.context,
                nfs.utimes(
                    mount.context, path.remoteBytes, atimeSec, atimeNsec.toLong(), mtimeSec,
                    mtimeNsec.toLong()
                ),
                ""
            )
        }
        LocalWatchService.onEntryModified(path as java8.nio.file.Path)
    }

    fun access(path: NfsPath, read: Boolean, write: Boolean) {
        var mode = 0
        if (read) {
            mode = mode or R_OK
        }
        if (write) {
            mode = mode or W_OK
        }
        use(path.authority, replay = true) { mount ->
            check(mount.context, nfs.access(mount.context, path.remoteBytes, mode), path.toString())
        }
    }

    fun openByteChannel(
        path: NfsPath,
        flags: Int,
        mode: Int,
        append: Boolean,
        deleteOnClose: Boolean,
        readMode: NfsReadMode = NfsReadMode.BULK
    ): SeekableByteChannel {
        val file = use(
            path.authority,
            // A lost reply did not hand back a handle. O_EXCL is the exception:
            // the create may have landed and a retry would turn it into EEXIST.
            replay = flags and OsConstants.O_EXCL == 0,
            // A thumbnail open is not a waiter. Otherwise thumbnail reads would only make
            // way for other thumbnails, and a listing would still queue behind them.
            waiter = readMode != NfsReadMode.THUMBNAIL
        ) { mount ->
            val opened = nfs.open(mount.context, path.remoteBytes, flags, mode)
            if (opened == 0L) {
                throw error(mount.context, path.toString())
            }
            mount.files++
            table.addHandle(opened, mount)
            if (flags and OsConstants.O_CREAT != 0) {
                // A new writer owns the name now. Its own failure marks it again.
                forgetIncomplete(path)
            }
            opened
        }
        if (flags and OsConstants.O_CREAT != 0) {
            LocalWatchService.onEntryCreated(path)
        }
        return FileByteChannel(path, file, append, deleteOnClose, readMode)
    }

    /**
     * @param readMode [NfsReadMode.THUMBNAIL] for one synchronous READ that neither feeds nor
     * uses the sequential read pipeline, and leaves slots a copy already has in flight alone.
     */
    internal fun pread(
        path: Path,
        file: Long,
        buffer: ByteArray,
        offset: Long,
        readMode: NfsReadMode
    ): Int =
        // Pipeline reads do not yield. A copy can still hold up a listing for one pipeline read.
        useExisting(file, yieldToWaiters = readMode == NfsReadMode.THUMBNAIL) { mount ->
            val rc = nfs.pread(mount.context, file, buffer, buffer.size, offset, readMode.nativeValue)
            check(mount.context, rc, "")
            rc
        }

    /**
     * Writes the first [length] bytes of [buffer]. A bulk write may only be queued: its error
     * comes back from a later write, fsync or close of this file.
     */
    internal fun pwrite(path: Path, file: Long, buffer: ByteArray, length: Int, offset: Long): Int =
        useExisting(file) { mount ->
            writeAt(mount, file, buffer, length, offset)
        }

    /** Size and write share one lock so a second append cannot land in between. */
    internal fun append(path: Path, file: Long, buffer: ByteArray, length: Int): Int =
        useExisting(file) { mount ->
            val values = nfs.fstat(mount.context, file) ?: throw error(mount.context, "")
            if (values[0] < 0) {
                throw error(mount.context, "")
            }
            writeAt(mount, file, buffer, length, NfsStat(values).size)
        }

    /**
     * Writes the first [length] bytes of [buffer] at [offset], retrying a short count under
     * the same mount lock. A later failure returns how many bytes were already committed so
     * the caller can keep only the tail. Append must not fstat again: the prefix is already
     * in the file.
     */
    private fun writeAt(
        mount: Mount,
        file: Long,
        buffer: ByteArray,
        length: Int,
        offset: Long
    ): Int {
        var off = offset
        var pending = buffer
        var pendingLength = length
        var done = 0
        while (pendingLength > 0) {
            val rc = try {
                val n = nfs.pwrite(mount.context, file, pending, pendingLength, off)
                check(mount.context, n, "")
                n
            } catch (e: ClientException) {
                if (done > 0) {
                    return done
                }
                throw e
            }
            if (rc <= 0) {
                if (done > 0) {
                    return done
                }
                throw exception(OsConstants.EIO, "Short NFS write")
            }
            done += rc
            if (rc >= pendingLength) {
                break
            }
            off += rc
            pending = pending.copyOfRange(rc, pendingLength)
            pendingLength = pending.size
        }
        return done
    }

    internal fun fsync(path: Path, file: Long) {
        useExisting(file) { mount ->
            check(mount.context, nfs.fsync(mount.context, file), "")
        }
    }

    internal fun ftruncate(path: Path, file: Long, size: Long) {
        useExisting(file) { mount ->
            check(mount.context, nfs.ftruncate(mount.context, file, size), "")
        }
    }

    internal fun fstatSize(path: Path, file: Long): Long =
        useExisting(file) { mount ->
            val values = nfs.fstat(mount.context, file) ?: throw error(mount.context, "")
            if (values[0] < 0) {
                throw error(mount.context, "")
            }
            NfsStat(values).size
        }

    internal fun closeFile(path: Path, file: Long, deleteOnClose: Boolean) {
        checkThread()
        val mount = table.mountFor(file)
            ?: throw exception(OsConstants.EIO, "NFS connection closed")
        mount.lock.lock()
        try {
            if (!mount.alive || mount.context == 0L) {
                throw exception(OsConstants.EIO, "NFS connection closed")
            }
            try {
                val closeRc = nfs.closeFile(mount.context, file)
                val closeErrno = nfs.takeErrno()
                val closeMessage = nfs.getError(mount.context)
                val unlinkRc = if (deleteOnClose) {
                    nfs.unlink(mount.context, path.remoteBytes)
                } else {
                    0
                }
                if (closeRc < 0) {
                    throw exception(closeErrno, closeMessage)
                }
                if (deleteOnClose) {
                    check(mount.context, unlinkRc, "")
                }
            } catch (e: ClientException) {
                throw e.withCredentials(mount.authority.uid, mount.authority.gid)
            }
        } finally {
            // The handle is gone whether the close reached the server or the context is dead
            // already. Otherwise a detached context would never be freed.
            if (table.removeHandle(file, mount) && mount.files > 0) {
                mount.files--
            }
            mount.lock.unlock()
            reap(mount)
        }
        if (deleteOnClose) {
            LocalWatchService.onEntryDeleted(path as java8.nio.file.Path)
        }
    }

    fun throwIo(e: ClientException, file: String, other: String? = null): IOException =
        e.toFileSystemException(file, other)

    private const val R_OK = 4
    private const val W_OK = 2
}
