/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerLoadTimingTest {
    private val lines = mutableListOf<String>()
    private var now = 0L

    private fun timing(enabled: Boolean = true, preload: Boolean = false) = ViewerLoadTiming(
        fileName = { "Holiday on NAS.jpg" },
        source = { "nfs" },
        preload = preload,
        enabled = enabled,
        clock = { now },
        wallClock = { 0L },
        sink = { lines += it }
    )

    @Test
    fun aLineHasThePhasesAndNoPathHostOrShareName() {
        val timing = timing()
        timing.markStarted()
        now = 120
        timing.markInfoRead()
        timing.addOpen(30_000_000)
        timing.addTurnWait(50_000_000)
        timing.addRead(400_000_000, 204_800)
        now = 700
        timing.finish(
            ViewerLoadTiming.Result.ERROR,
            IOException("open failed: nfs://192.168.0.233/private-share/Holiday on NAS.jpg")
        )

        val line = lines.single()
        assertTrue(line, " result=error " in line)
        assertTrue(line, " page=current " in line)
        assertTrue(line, " source=nfs " in line)
        assertTrue(line, " ext=jpg " in line)
        assertTrue(line, " infoMs=120 " in line)
        assertTrue(line, " openMs=30 opens=1 " in line)
        assertTrue(line, " turnWaitMs=50 " in line)
        assertTrue(line, " readMs=400 " in line)
        assertTrue(line, " bytes=204800 " in line)
        assertTrue(line, " totalMs=700" in line)
        assertTrue(line, " error=java.io.IOException " in line)
        for (private in listOf("192.168", "private-share", "Holiday", "nfs://", "/")) {
            assertFalse("$private in $line", private in line)
        }
    }

    @Test
    fun nothingIsLoggedWhenTheDebugLogIsOff() {
        val timing = timing(enabled = false)
        timing.markTimeout()
        timing.finish(ViewerLoadTiming.Result.OK)
        assertTrue(lines.isEmpty())
    }

    @Test
    fun aLoadIsLoggedOnceAndATimeoutIsLoggedAtOnce() {
        val timing = timing(preload = true)
        timing.markTimeout()
        timing.finish(ViewerLoadTiming.Result.OK)
        timing.finish(ViewerLoadTiming.Result.CANCELLED)
        assertEquals(2, lines.size)
        assertTrue(lines[0], " result=timeout " in lines[0])
        assertTrue(lines[0], " uiTimeout=true" in lines[0])
        assertTrue(lines[1], " result=ok " in lines[1])
        assertTrue(lines[1], " page=preload " in lines[1])
    }

    @Test
    fun exceptionMessagesLosePathsAndQuotedNames() {
        assertEquals(
            "Permission denied: …",
            ViewerLoadTiming.sanitize("Permission denied: /storage/emulated/0/DCIM/a.jpg")
        )
        assertEquals(
            "Cannot open …",
            ViewerLoadTiming.sanitize("Cannot open smb://server/family/photo.jpg")
        )
        assertFalse("share" in ViewerLoadTiming.sanitize("Cannot stat \"\\\\nas\\share\""))
        assertEquals(
            "Connection to … timed out",
            ViewerLoadTiming.sanitize("Connection to nas.local timed out")
        )
        assertEquals(
            "…: Connection refused",
            ViewerLoadTiming.sanitize("192.168.0.233: Connection refused")
        )
        // The exception class itself is not a host.
        assertEquals("java.io.IOException", ViewerLoadTiming.sanitize("java.io.IOException"))
    }

    /** B1: the debug line says when the cached thumbnail was set as the preview. */
    @Test
    fun theLineHasPreviewMsWhenTheCachedThumbnailWasShown() {
        val timing = timing()
        now = 40
        timing.markPreviewShown()
        now = 90
        timing.markPreviewShown()
        timing.markStarted()
        now = 700
        timing.finish(ViewerLoadTiming.Result.OK)

        val line = lines.single()
        assertTrue(line, " previewMs=40 " in line)
    }

    @Test
    fun theLineHasNoPreviewMsWithoutACachedThumbnail() {
        val timing = timing()
        timing.markStarted()
        timing.finish(ViewerLoadTiming.Result.OK)

        assertFalse("previewMs" in lines.single())
    }
}
