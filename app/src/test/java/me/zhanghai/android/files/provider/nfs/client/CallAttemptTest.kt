/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.nfs.client

import android.system.OsConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The retry decisions of a path call: one transport retry, replay only within the budget. */
class CallAttemptTest {
    private fun transportFailure() = ClientException(OsConstants.EIO, "nfs_service failed")

    private val failure = transportFailure()

    @Test
    fun aFailureThatIsNotTransportIsOnlyReported() {
        val attempt = CallAttempt(replay = true)
        assertEquals(CallAttempt.Next.FAIL, attempt.onFailure(failure, false, 0))
        // Still has its retry for a later transport failure.
        assertEquals(
            CallAttempt.Next.RETIRE_AND_REPLAY, attempt.onFailure(transportFailure(), true, 0)
        )
    }

    @Test
    fun aCallThatCannotBeRepeatedRetiresTheContextButFails() {
        val attempt = CallAttempt(replay = false)
        assertEquals(CallAttempt.Next.RETIRE_AND_FAIL, attempt.onFailure(failure, true, 0))
        assertEquals(0, attempt.replayTimeoutMillis(0))
    }

    @Test
    fun aRepeatableCallIsReplayedWithinWhatIsLeftOfTheBudget() {
        val attempt = CallAttempt(replay = true)
        assertEquals(CallAttempt.Next.RETIRE_AND_REPLAY, attempt.onFailure(failure, true, 1_000))
        val budget = NfsTimeouts.replayBudgetMillis(1_000)
        assertEquals(NfsTimeouts.replayTimeoutMillis(budget, 2_000), attempt.replayTimeoutMillis(2_000))
    }

    @Test
    fun aCallThatAlreadyUsedItsBudgetIsNotReplayed() {
        val attempt = CallAttempt(replay = true)
        val late = NfsTimeouts.CALL_BUDGET_MILLIS - 1L
        assertEquals(CallAttempt.Next.RETIRE_AND_FAIL, attempt.onFailure(failure, true, late))
        assertEquals(0, attempt.replayTimeoutMillis(0))
    }

    @Test
    fun theRetryIsUsedOnlyOnce() {
        val attempt = CallAttempt(replay = true)
        assertEquals(CallAttempt.Next.RETIRE_AND_REPLAY, attempt.onFailure(failure, true, 0))
        assertEquals(CallAttempt.Next.FAIL, attempt.onFailure(transportFailure(), true, 0))
    }

    @Test
    fun theFirstFailureIsAttachedToTheLaterOne() {
        val attempt = CallAttempt(replay = true)
        val before = transportFailure()
        assertSame(before, attempt.withFirstFailure(before))
        assertTrue(before.suppressed.isEmpty())
        attempt.onFailure(failure, true, 0)
        val later = transportFailure()
        attempt.withFirstFailure(later)
        assertEquals(listOf<Throwable>(failure), later.suppressed.toList())
    }
}
