/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class NativeHandleTest {
    private var freed = 0
    private val handle = NativeHandle { ++freed }

    @Test
    fun closingTwiceFreesOnce() {
        handle.close()
        handle.close()
        assertEquals(1, freed)
        assertThrows(IOException::class.java) { handle.use {} }
    }

    @Test
    fun closingDuringACallFreesAfterIt() {
        handle.use {
            handle.close()
            assertEquals(0, freed)
        }
        assertEquals(1, freed)
    }
}
