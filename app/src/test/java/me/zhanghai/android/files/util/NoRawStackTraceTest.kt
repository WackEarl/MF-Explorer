/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Issue #287: [Throwable.printStackTrace] writes the raw message to logcat as System.err,
 * which bypasses [LogRedaction] and usually carries a file path. Failures go through
 * [logFailure] instead.
 */
class NoRawStackTraceTest {
    @Test
    fun appSourcesDoNotPrintRawStackTraces() {
        val sourceRoot = File("src/main/java")
        assertTrue("source root not found from ${File("").absolutePath}", sourceRoot.isDirectory)
        val offenders = sourceRoot.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if (".printStackTrace()" in line) {
                        "${file.relativeTo(sourceRoot)}:${index + 1}"
                    } else {
                        null
                    }
                }
            }
            .toList()
        assertEquals(emptyList<String>(), offenders)
    }
}
