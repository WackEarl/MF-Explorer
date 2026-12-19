/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DoubleTapSeekTest {
    @Test
    fun zoneSplitsViewWidthIntoLeftCenterAndRightThirds() {
        assertEquals(DoubleTapZone.LEFT, DoubleTapSeek.zone(0f, 900f))
        assertEquals(DoubleTapZone.LEFT, DoubleTapSeek.zone(299f, 900f))
        assertEquals(DoubleTapZone.CENTER, DoubleTapSeek.zone(300f, 900f))
        assertEquals(DoubleTapZone.CENTER, DoubleTapSeek.zone(450f, 900f))
        assertEquals(DoubleTapZone.CENTER, DoubleTapSeek.zone(600f, 900f))
        assertEquals(DoubleTapZone.RIGHT, DoubleTapSeek.zone(601f, 900f))
        assertEquals(DoubleTapZone.RIGHT, DoubleTapSeek.zone(900f, 900f))
    }

    @Test
    fun zoneFallsBackToCenterForNonPositiveWidth() {
        assertEquals(DoubleTapZone.CENTER, DoubleTapSeek.zone(100f, 0f))
        assertEquals(DoubleTapZone.CENTER, DoubleTapSeek.zone(100f, -50f))
    }

    @Test
    fun stepMsIsNegativeLeftPositiveRightAndZeroCenter() {
        assertEquals(-DoubleTapSeek.STEP_MS, DoubleTapSeek.stepMs(DoubleTapZone.LEFT))
        assertEquals(DoubleTapSeek.STEP_MS, DoubleTapSeek.stepMs(DoubleTapZone.RIGHT))
        assertEquals(0L, DoubleTapSeek.stepMs(DoubleTapZone.CENTER))
    }

    @Test
    fun targetPositionClampsToZeroAndDuration() {
        assertEquals(30_000L, DoubleTapSeek.targetPosition(20_000L, 10_000L, 60_000L))
        assertEquals(10_000L, DoubleTapSeek.targetPosition(20_000L, -10_000L, 60_000L))
        assertEquals(0L, DoubleTapSeek.targetPosition(4_000L, -10_000L, 60_000L))
        assertEquals(60_000L, DoubleTapSeek.targetPosition(55_000L, 10_000L, 60_000L))
    }

    @Test
    fun targetPositionIsNullWhenAlreadyAtTheStartOrTheEnd() {
        assertNull(DoubleTapSeek.targetPosition(0L, -10_000L, 60_000L))
        assertNull(DoubleTapSeek.targetPosition(60_000L, 10_000L, 60_000L))
    }

    @Test
    fun withoutAKnownDurationOnlySeekingBackIsPossible() {
        val unset = Long.MIN_VALUE + 1 // C.TIME_UNSET
        assertNull(DoubleTapSeek.targetPosition(10_000L, 10_000L, unset))
        assertNull(DoubleTapSeek.targetPosition(10_000L, 10_000L, 0L))
        assertEquals(0L, DoubleTapSeek.targetPosition(4_000L, -10_000L, unset))
        assertEquals(20_000L, DoubleTapSeek.targetPosition(30_000L, -10_000L, unset))
        assertNull(DoubleTapSeek.targetPosition(0L, -10_000L, unset))
    }

    @Test
    fun accumulatorSumsWhatTheSeeksReallyMovedAndResetsAfterTheWindow() {
        val acc = DoubleTapSeekAccumulator(burstWindowMs = 800L)

        assertEquals(10_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 1_000L, 10_000L))
        assertTrue(acc.isBurstActive(DoubleTapZone.RIGHT, nowMs = 1_400L))
        assertFalse(acc.isBurstActive(DoubleTapZone.LEFT, nowMs = 1_400L))
        assertFalse(acc.isBurstActive(DoubleTapZone.CENTER, nowMs = 1_400L))

        assertEquals(20_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 1_400L, 10_000L))
        // At the end only 3 s were left, and then nothing.
        assertEquals(23_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 1_900L, 3_000L))
        assertEquals(23_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 2_300L, 0L))

        assertFalse(acc.isBurstActive(DoubleTapZone.RIGHT, nowMs = 3_200L))
        assertEquals(10_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 3_200L, 10_000L))
    }

    @Test
    fun accumulatorResetsWhenSwitchingSideOrResetting() {
        val acc = DoubleTapSeekAccumulator(burstWindowMs = 800L)

        assertEquals(10_000L, acc.onSeekTap(DoubleTapZone.RIGHT, 1_000L, 10_000L))
        assertEquals(-10_000L, acc.onSeekTap(DoubleTapZone.LEFT, 1_200L, -10_000L))
        assertEquals(-20_000L, acc.onSeekTap(DoubleTapZone.LEFT, 1_500L, -10_000L))

        acc.reset()
        assertNull(acc.activeZone)
        assertEquals(0L, acc.accumulatedMs)
        assertFalse(acc.isBurstActive(DoubleTapZone.LEFT, nowMs = 1_600L))
    }

    @Test
    fun nearestSpeedOfANonFiniteValueIsNormal() {
        assertEquals(1f, PlaybackSpeeds.nearest(Float.NaN), 0f)
        assertEquals(1f, PlaybackSpeeds.nearest(Float.POSITIVE_INFINITY), 0f)
        assertEquals(1f, PlaybackSpeeds.nearest(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(0.5f, PlaybackSpeeds.nearest(0.55f), 0f)
    }
}
