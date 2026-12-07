/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import java.util.concurrent.atomic.AtomicReference

/**
 * Bookkeeping of one context per server, kept apart from libnfs so it can be tested.
 *
 * A context that has to be replaced (network lost or changed, transport failure) but still has
 * open files is detached: new path calls no longer see it and mount a fresh context, while the
 * open files keep using the context that opened them until they are closed. Before, such a
 * context stayed the current one, so every listing after the network came back went to the dead
 * socket until the last file was closed, which in practice meant an app restart (rc2 finding B3).
 */
internal class MountTable<A : Any, M : MountTable.State<A>> {
    /**
     * Service phase of one context. The phases only move forward, so a context that was taken
     * out of service or destroyed is never used for a new call again, whichever thread looks
     * first. Each phase serves less than the one before it.
     */
    enum class Phase {
        /** The current context of its server: new calls and open files. */
        ACTIVE,

        /**
         * Still current, but its network is gone or a call on it failed in transport. The next
         * path call retires it; open files and a call in progress keep using it.
         */
        STALE,

        /** Out of service for new calls, see [MountTable]; only its open files use it. */
        DETACHED,

        /** The context was freed. Its handles fail and are only booked when closed. */
        DESTROYED
    }

    /** All transitions of a context's lifecycle go through [advanceTo]. */
    open class State<A>(val authority: A) {
        /** Open file handles on this context. Guarded by the owner's mount lock. */
        var files: Int = 0

        private val phaseRef = AtomicReference(Phase.ACTIVE)

        val phase: Phase
            get() = phaseRef.get()

        /** False once the context was destroyed. */
        val alive: Boolean
            get() = phase != Phase.DESTROYED

        /** Out of service for new calls; only its open files still use it. */
        val detached: Boolean
            get() = phase >= Phase.DETACHED

        /** Must be replaced before the next path call, see [MountTable]. */
        val stale: Boolean
            get() = phase >= Phase.STALE

        /** Its TCP session was ended on purpose: open files cannot be served any more. */
        @Volatile
        var sessionAborted: Boolean = false
            private set

        /** When it was taken out of service, for the log; 0 while it is current. */
        @Volatile
        var detachedAtNanos: Long = 0L
            private set

        /**
         * Moves to [target] unless the context is there or further already. Returns whether
         * it moved.
         */
        fun advanceTo(target: Phase, nowNanos: Long = System.nanoTime()): Boolean {
            while (true) {
                val previous = phaseRef.get()
                if (previous >= target) {
                    return false
                }
                if (phaseRef.compareAndSet(previous, target)) {
                    if (previous < Phase.DETACHED && target >= Phase.DETACHED) {
                        detachedAtNanos = nowNanos
                    }
                    return true
                }
            }
        }

        fun markStale(): Boolean = advanceTo(Phase.STALE)

        /** Its TCP session was ended, e.g. because the network it ran over is gone. */
        fun abortSession() {
            sessionAborted = true
            markStale()
        }
    }

    private val current = HashMap<A, M>()
    private val handles = HashMap<Long, M>()
    private val pins = HashMap<A, Int>()

    @Synchronized
    fun current(authority: A): M? = current[authority]

    @Synchronized
    fun currentMounts(): List<M> = current.values.toList()

    /** Current and detached contexts, each once. */
    @Synchronized
    fun allMounts(): List<M> = (current.values + handles.values).distinct()

    /** Makes [mount] the current one, or returns the one another thread installed first. */
    @Synchronized
    fun install(mount: M): M {
        current[mount.authority]?.let { return it }
        current[mount.authority] = mount
        return mount
    }

    @Synchronized
    fun pin(authority: A) {
        pins[authority] = (pins[authority] ?: 0) + 1
    }

    /** Returns the current mount, which may be freed now. */
    @Synchronized
    fun unpin(authority: A): M? {
        val left = (pins[authority] ?: 0) - 1
        if (left <= 0) {
            pins.remove(authority)
        } else {
            pins[authority] = left
        }
        return current[authority]
    }

    @Synchronized
    fun addHandle(file: Long, mount: M) {
        handles[file] = mount
    }

    /**
     * Only if [file] still belongs to [mount]: once closed, the same pointer value can already
     * be a handle another context opened. Returns true if it was removed, so a second close
     * of the same handle does not count it twice.
     */
    @Synchronized
    fun removeHandle(file: Long, mount: M): Boolean {
        if (handles[file] !== mount) {
            return false
        }
        handles.remove(file)
        return true
    }

    /** The context that opened [file]. A handle is only valid there. */
    @Synchronized
    fun mountFor(file: Long): M? = handles[file]

    /**
     * Takes [mount] out of service for new calls. Returns true if nothing is open on it, so the
     * caller destroys the context now; otherwise the last close does (see [canDrop]).
     */
    @Synchronized
    fun retire(mount: M): Boolean {
        if (current[mount.authority] === mount) {
            current.remove(mount.authority)
        }
        mount.advanceTo(Phase.DETACHED)
        return mount.files == 0
    }

    /**
     * Whether [mount] can be destroyed: nothing is open on it, and it is either detached or a
     * current context that no file system pins any more.
     */
    @Synchronized
    fun canDrop(mount: M): Boolean =
        mount.files == 0 && (mount.detached ||
            ((pins[mount.authority] ?: 0) == 0 && current[mount.authority] === mount))
}
