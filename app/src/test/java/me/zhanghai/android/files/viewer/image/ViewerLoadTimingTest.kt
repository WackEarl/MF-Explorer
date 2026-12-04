/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java.io.IOException
import java.lang.reflect.Proxy
import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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

    /**
     * A load that starts as a neighbor must log page=current once that page is selected,
     * not the preload flag from the start of the load.
     */
    @Test
    fun aLineSaysCurrentWhenAPreloadBecomesTheSelectedPage() {
        var current = false
        val timing = ViewerLoadTiming(
            fileName = { "a.jpg" },
            source = { "nfs" },
            preload = true,
            isCurrent = { current },
            enabled = true,
            clock = { now },
            wallClock = { 0L },
            sink = { lines += it }
        )
        timing.markStarted()
        current = true
        timing.finish(ViewerLoadTiming.Result.OK)

        val line = lines.single()
        assertTrue(line, " page=current " in line)
        assertFalse(line, " page=preload " in line)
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

    /**
     * A debug line names its window load, its view holder and the adapter position, and still
     * has no path, host or share name.
     */
    @Test
    fun aLineHasLoadHolderAndPositionIdsAndNoPathOrHost() {
        val timing = ViewerLoadTiming(
            fileName = { "Holiday on NAS.jpg" },
            source = { "nfs" },
            preload = false,
            enabled = true,
            clock = { now },
            wallClock = { 0L },
            sink = { lines += it },
            loadId = 7,
            holderId = 3,
            position = 12
        )
        timing.finish(ViewerLoadTiming.Result.CANCELLED)

        val line = lines.single()
        assertTrue(line, " load=7 " in line)
        assertTrue(line, " holder=3 " in line)
        assertTrue(line, " position=12 " in line)
        for (private in listOf("192.168", "private-share", "Holiday", "nfs://", "NAS", "/")) {
            assertFalse("$private in $line", private in line)
        }
    }

    @Test
    fun theLineOmitsPositionWhenItIsNotKnown() {
        val timing = ViewerLoadTiming(
            fileName = { "a.jpg" },
            source = { "nfs" },
            preload = true,
            enabled = true,
            clock = { now },
            wallClock = { 0L },
            sink = { lines += it },
            loadId = 1,
            holderId = 1
        )
        timing.finish(ViewerLoadTiming.Result.CANCELLED)

        val line = lines.single()
        assertTrue(line, " load=1 " in line)
        assertTrue(line, " holder=1 " in line)
        assertFalse("position=" in line)
    }

    /** Two window loads get different running numbers, and the lines show those numbers. */
    @Test
    fun loadIdsDifferBetweenLoads() {
        val first = ViewerLoadIds.next()
        val second = ViewerLoadIds.next()
        assertNotEquals(first, second)

        val firstLine = lineFor(loadId = first, holderId = 1)
        val secondLine = lineFor(loadId = second, holderId = 2)
        assertTrue(firstLine, " load=$first " in firstLine)
        assertTrue(secondLine, " load=$second " in secondLine)
        assertFalse(firstLine.contains(" load=$second "))
        assertFalse(secondLine.contains(" load=$first "))
        assertTrue(firstLine, " holder=1 " in firstLine)
        assertTrue(secondLine, " holder=2 " in secondLine)
        assertNotEquals(firstLine, secondLine)
    }

    private fun lineFor(loadId: Int, holderId: Int): String {
        val collected = mutableListOf<String>()
        ViewerLoadTiming(
            fileName = { "a.jpg" },
            source = { "nfs" },
            preload = true,
            enabled = true,
            clock = { 0L },
            wallClock = { 0L },
            sink = { collected += it },
            loadId = loadId,
            holderId = holderId,
            position = 4
        ).finish(ViewerLoadTiming.Result.CANCELLED)
        return collected.single()
    }

    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError("$name touched: ${method.name}")
            }
        } as Path
}
