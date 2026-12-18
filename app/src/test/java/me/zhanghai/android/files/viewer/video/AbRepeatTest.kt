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

class AbRepeatTest {
    @Test
    fun startsOffAndDoesNotJump() {
        val repeat = AbRepeat()

        assertEquals(AbRepeat.Phase.OFF, repeat.phase)
        assertFalse(repeat.isActive)
        assertNull(repeat.seekTarget(10_000))
        assertNull(repeat.seekTarget(10_000, ended = true))
    }

    @Test
    fun buttonSetsAThenBThenClears() {
        val repeat = AbRepeat()

        assertTrue(repeat.onButton(5_000))
        assertEquals(AbRepeat.Phase.A_SET, repeat.phase)
        assertEquals(5_000L, repeat.a)
        assertNull(repeat.b)

        assertTrue(repeat.onButton(9_000))
        assertEquals(AbRepeat.Phase.ACTIVE, repeat.phase)
        assertEquals(9_000L, repeat.b)
        assertTrue(repeat.isActive)

        assertTrue(repeat.onButton(7_000))
        assertEquals(AbRepeat.Phase.OFF, repeat.phase)
        assertNull(repeat.a)
        assertNull(repeat.b)
    }

    @Test
    fun bBeforeOrTooCloseToAIsRefusedAndKeepsA() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)

        assertFalse(repeat.onButton(4_000))
        assertFalse(repeat.onButton(5_000))
        assertFalse(repeat.onButton(5_000 + AbRepeat.MIN_LENGTH_MS - 1))

        assertEquals(AbRepeat.Phase.A_SET, repeat.phase)
        assertEquals(5_000L, repeat.a)
        assertTrue(repeat.onButton(5_000 + AbRepeat.MIN_LENGTH_MS))
        assertTrue(repeat.isActive)
    }

    @Test
    fun negativePositionIsTakenAsZero() {
        val repeat = AbRepeat()
        repeat.onButton(-30)

        assertEquals(0L, repeat.a)
    }

    @Test
    fun reachingBJumpsBackToA() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)
        repeat.onButton(9_000)

        assertNull(repeat.seekTarget(5_000))
        assertNull(repeat.seekTarget(8_999))
        assertEquals(5_000L, repeat.seekTarget(9_000))
        assertEquals(5_000L, repeat.seekTarget(9_030))
    }

    @Test
    fun playbackBeforeAIsLeftAloneUntilB() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)
        repeat.onButton(9_000)

        assertNull(repeat.seekTarget(0))
        assertNull(repeat.seekTarget(4_999))
    }

    @Test
    fun seekingBehindBJumpsToAAsThePlaybackIsHeldInTheRange() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)
        repeat.onButton(9_000)

        assertEquals(5_000L, repeat.seekTarget(60_000))
    }

    @Test
    fun endOfMediaWithBAtTheEndJumpsBackToA() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)
        repeat.onButton(120_000)

        // The position of an ended player can be a hair before B.
        assertEquals(5_000L, repeat.seekTarget(119_980, ended = true))
    }

    @Test
    fun endOfMediaWithOnlyAHasNothingToJumpBackTo() {
        val repeat = AbRepeat()
        repeat.onButton(5_000)

        assertNull(repeat.seekTarget(120_000, ended = true))
    }

    @Test
    fun restoreKeepsAValidPair() {
        val repeat = AbRepeat()
        repeat.restore(2_000, 8_000)

        assertTrue(repeat.isActive)
        assertEquals(2_000L, repeat.a)
        assertEquals(8_000L, repeat.b)
    }

    @Test
    fun restoreDropsAnInvalidPair() {
        val repeat = AbRepeat()

        repeat.restore(8_000, 2_000)
        assertEquals(AbRepeat.Phase.A_SET, repeat.phase)
        assertEquals(8_000L, repeat.a)
        assertNull(repeat.b)

        repeat.restore(-1, 5_000)
        assertEquals(AbRepeat.Phase.OFF, repeat.phase)

        repeat.restore(null, 5_000)
        assertEquals(AbRepeat.Phase.OFF, repeat.phase)
    }

    @Test
    fun rangeBeyondTheMediaIsDropped() {
        val repeat = AbRepeat()
        repeat.restore(2_000, 8_000)

        assertFalse(repeat.dropIfBeyond(10_000))
        assertTrue(repeat.isActive)
        assertFalse(repeat.dropIfBeyond(8_000))
        assertTrue(repeat.isActive)
        assertTrue(repeat.dropIfBeyond(7_000))
        assertEquals(AbRepeat.Phase.OFF, repeat.phase)
    }

    @Test
    fun unknownDurationDropsNothing() {
        val repeat = AbRepeat()
        repeat.restore(2_000, 8_000)

        assertFalse(repeat.dropIfBeyond(0))
        assertFalse(repeat.dropIfBeyond(-1))
        assertTrue(repeat.isActive)
    }
}
