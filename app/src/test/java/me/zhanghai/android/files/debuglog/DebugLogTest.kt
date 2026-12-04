/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.debuglog

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.junit.Test
import org.junit.rules.TemporaryFolder

@RunWith(RobolectricTestRunner::class)
class DebugLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun rotationKeepsTheCurrentAndOneRotatedFile() {
        val log = RotatingLogFile(File(folder.root, "logs/viewer-debug.log"), maxBytes = 100)
        val line = "x".repeat(39) // 40 bytes with the line break
        repeat(2) { log.append(line) }
        assertEquals(80, log.file.length())
        assertFalse(log.rotatedFile.exists())

        log.append(line)
        assertEquals(40, log.file.length())
        assertEquals(80, log.rotatedFile.length())

        repeat(3) { log.append(line) }
        assertEquals(listOf(log.rotatedFile, log.file), log.files())
        assertTrue(log.rotatedFile.length() <= 100)
        assertTrue(log.file.length() <= 100)
    }

    @Test
    fun nothingIsWrittenWhenTheDebugLogIsOff() {
        val file = File(folder.root, "logs/viewer-debug.log")
        val log = RotatingLogFile(file)
        DebugLog.write("line", enabled = false) { log }
        DebugLog.flush()
        assertFalse(file.exists())
        assertFalse(file.parentFile!!.exists())

        DebugLog.write("line", enabled = true) { log }
        DebugLog.flush()
        assertEquals("line\n", file.readText())
    }

    @Test
    fun clearRemovesBothFiles() {
        val log = RotatingLogFile(File(folder.root, "viewer-debug.log"), maxBytes = 10)
        log.append("123456789")
        log.append("123456789")
        assertEquals(2, log.files().size)
        log.clear()
        assertTrue(log.files().isEmpty())
    }
}
