/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

/**
 * The retry decisions of one [Client] path call, kept apart from libnfs and the locks so they
 * can be tested: a transport failure drops the context and is retried once, a call that is safe
 * to repeat is replayed on a new context within what is left of [NfsTimeouts.CALL_BUDGET_MILLIS].
 */
internal class CallAttempt(private val replay: Boolean) {
    /** What the caller does after a failed call on a context. */
    enum class Next {
        /** Not a transport failure, or the one retry is used up: only report it. */
        FAIL,

        /** The context is dropped, but the call is not safe to repeat or out of time. */
        RETIRE_AND_FAIL,

        /** The context is dropped and the call runs again on a new one. */
        RETIRE_AND_REPLAY
    }

    private var transportRetry = true
    private var firstFailure: ClientException? = null

    /** Remount plus replayed call, or 0 when this is not a replay. */
    private var replayBudgetMillis = 0

    /** [failure] carries the failure of the first try, if there was one. */
    fun <T : Throwable> withFirstFailure(failure: T): T {
        firstFailure?.let { failure.addSuppressed(it) }
        return failure
    }

    /** RPC timeout for the replayed call after the remount took [mountMillis], or 0. */
    fun replayTimeoutMillis(mountMillis: Long): Int =
        if (replayBudgetMillis > 0) {
            NfsTimeouts.replayTimeoutMillis(replayBudgetMillis, mountMillis)
        } else {
            0
        }

    /**
     * [failure] ended a call [elapsedMillis] after it started. Call [withFirstFailure] on it
     * first.
     */
    fun onFailure(failure: ClientException, transport: Boolean, elapsedMillis: Long): Next {
        if (!transport || !transportRetry) {
            return Next.FAIL
        }
        transportRetry = false
        firstFailure = failure
        if (!replay) {
            return Next.RETIRE_AND_FAIL
        }
        // A call that already ran into the RPC timeout would wait for a remount and a second
        // timeout. Only replay within the budget.
        replayBudgetMillis = NfsTimeouts.replayBudgetMillis(elapsedMillis)
        return if (replayBudgetMillis > 0) Next.RETIRE_AND_REPLAY else Next.RETIRE_AND_FAIL
    }
}
