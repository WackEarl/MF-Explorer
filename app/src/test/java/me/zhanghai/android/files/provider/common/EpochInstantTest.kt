/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Instant

class EpochInstantTest {
    @Test
    fun normalTimesAreUnchanged() {
        assertEquals(Instant.ofEpochSecond(1_700_000_000, 123_456_789),
            epochInstant(1_700_000_000, 123_456_789))
        assertEquals(Instant.ofEpochSecond(-1, 1), epochInstant(-1, 1))
    }

    @Test
    fun nonsenseIsLimitedToMilliseconds() {
        val values = listOf(
            Long.MIN_VALUE, Long.MIN_VALUE / 1000, -99999999999999999, 99999999999999999,
            Long.MAX_VALUE / 1000, Long.MAX_VALUE
        )
        for (seconds in values) {
            for (nanos in listOf(Long.MIN_VALUE, 0L, 999_999_999L, Long.MAX_VALUE)) {
                epochInstant(seconds, nanos).toEpochMilli()
            }
        }
        assertEquals(Long.MAX_VALUE / 1000 * 1000,
            epochInstant(Long.MAX_VALUE, 999_999_999).toEpochMilli())
        assertEquals(Long.MIN_VALUE / 1000 * 1000, epochInstant(Long.MIN_VALUE, 0).toEpochMilli())
    }
}
