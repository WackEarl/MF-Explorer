/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import me.zhanghai.android.files.debuglog.DiagnosticLines
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/** The debug log's diagnostic fields, and that none of them names a path, host or share. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerDiagnosticsTest {
    private val lines = mutableListOf<String>()
    private var now = 0L

    private fun timing() = ViewerLoadTiming(
        fileName = { "Holiday on NAS.jpg" },
        source = { "nfs" },
        preload = true,
        enabled = true,
        clock = { now },
        wallClock = { 0L },
        sink = { lines += it },
        loadId = 7
    )

    private fun assertNoPrivateParts(line: String) {
        for (private in listOf("192.168", "share", "Holiday", "NAS", "nfs://", "/")) {
            assertFalse("$private in $line", private in line)
        }
    }

    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError(method.name)
            }
        } as Path

    private fun attributes(): BasicFileAttributes =
        Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "size" -> 1_000L
                "lastModifiedTime" -> FileTime.from(1_000, TimeUnit.MILLISECONDS)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BasicFileAttributes

    @Test
    fun aLoadCancelledAtTheGateWritesTheTimeItWaitedThere() {
        val timing = timing()
        now = 850
        timing.markCancelReason(ViewerLoadTiming.CancelReason.WINDOW)
        timing.finish(ViewerLoadTiming.Result.CANCELLED)

        val line = lines.single()
        assertTrue(line, " gatedMs=850 " in line)
        assertTrue(line, " started=false " in line)
        assertTrue(line, " infoMs=0 " in line)
        assertTrue(line, " cancel=window " in line)
    }

    @Test
    fun aStartedLoadWritesOnlyTheTimeBeforeItStarted() {
        val timing = timing()
        now = 200
        timing.markStarted()
        now = 900
        timing.finish(ViewerLoadTiming.Result.OK)

        val line = lines.single()
        assertTrue(line, " gatedMs=200 " in line)
        assertFalse(line, "started=false" in line)
        assertFalse(line, "cancel=" in line)
    }

    @Test
    fun theLineSaysWhereThePreviewCameFrom() {
        val fromDisk = timing()
        now = 15
        fromDisk.markPreviewShown(ViewerLoadTiming.Placeholder.DISK)
        fromDisk.finish(ViewerLoadTiming.Result.OK)
        val none = timing()
        none.finish(ViewerLoadTiming.Result.OK)

        assertTrue(lines[0], " previewMs=15 placeholder=disk " in lines[0])
        assertTrue(lines[1], " placeholder=none " in lines[1])
    }

    @Test
    fun aNeighborThatGaveUpItsTurnSaysSo() {
        val timing = timing()
        timing.markStarted()
        timing.markCancelReason(ViewerLoadTiming.CancelReason.YIELD)
        // The rebind that restarts it does not hide why it was cancelled.
        timing.markCancelReason(ViewerLoadTiming.CancelReason.REBIND)
        timing.finish(ViewerLoadTiming.Result.CANCELLED)

        val line = lines.single()
        assertTrue(line, " result=cancelled page=preload " in line)
        assertTrue(line, " cancel=yield " in line)
        assertNoPrivateParts(line)
    }

    @Test(timeout = 10_000)
    fun aReadThatWaitsForItsTurnWritesTheQueueLength() = runBlocking {
        val priority = ViewerReadPriority()
        val selected = path("1.jpg")
        priority.onPageSelected(selected)
        val first = priority.acquire(selected)
        val firstWaiter = launch { priority.release(priority.acquire(path("2.jpg"))) }
        yield()
        val timing = timing()
        val second = launch { priority.release(priority.acquire(path("3.jpg"), timing)) }
        yield()
        priority.release(first)
        firstWaiter.join()
        second.join()
        timing.finish(ViewerLoadTiming.Result.OK)

        assertTrue(lines.single(), " queued=1 queueMax=2 " in lines.single())
    }

    @Test
    fun aReadWithoutWaitingWritesNoQueue() = runBlocking {
        val priority = ViewerReadPriority()
        val timing = timing()
        priority.release(priority.acquire(path("1.jpg"), timing))
        timing.finish(ViewerLoadTiming.Result.OK)

        assertFalse(lines.single(), "queue" in lines.single())
    }

    @Test
    fun theInfoPhaseIsSplitIntoStatOpenAndHeaderAndSaysWhetherTheCacheHad() {
        val cache = ImageInfoCache()
        val path = path("1.jpg")
        var clock = 0L
        val jpeg = ByteArray(0)
        fun load() = path.loadImageInfo(
            cache,
            readAttributes = { clock += 5_000_000; attributes() },
            open = { clock += 30_000_000; ByteArrayInputStream(jpeg) },
            clock = { clock },
            mimeTypeOf = { "image/jpeg".asMimeType() }
        )

        val miss = load()
        // Not decodable bounds are not cached, so put a readable entry in for the second load.
        cache.getOrRead(path, attributes()) {
            ImageInfo(attributes(), 4032, 3024, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL)
        }
        val hit = load()

        val missStats = miss.readStats!!
        assertFalse(missStats.cacheHit)
        assertEquals(5_000_000, missStats.statNanos)
        assertEquals(30_000_000, missStats.openNanos)
        assertEquals(1, missStats.opens)
        val hitStats = hit.readStats!!
        assertTrue(hitStats.cacheHit)
        assertEquals(0, hitStats.opens)

        val timing = timing()
        timing.imageInfo = hit
        timing.finish(ViewerLoadTiming.Result.OK)
        val missTiming = timing()
        missTiming.imageInfo = miss
        missTiming.finish(ViewerLoadTiming.Result.OK)
        assertTrue(lines[0], " infoCache=hit statMs=5 " in lines[0])
        assertFalse(lines[0], "headerMs" in lines[0])
        assertTrue(
            lines[1], " infoCache=miss statMs=5 infoOpenMs=30 infoOpens=1 headerMs=0 " in lines[1]
        )
    }

    @Test
    fun theTilesOfALargeImageAreOneLineWithCountAndTime() {
        val timing = timing()
        timing.writeTiles(
            regions = 12, decodeNanos = 480_000_000, fullSizeRegions = 9, fallback = false
        )
        timing.writeTiles(regions = 0, decodeNanos = 0, fullSizeRegions = 0, fallback = false)

        val line = lines.single()
        assertTrue(line, " tiles page=preload source=nfs " in line)
        assertTrue(line, " load=7 regions=12 sample1=9 decodeMs=480" in line)
        assertNoPrivateParts(line)
    }

    @Test
    fun anNfsListingWritesItsTimesAndWhereTheAttributesComeFrom() {
        val line = DiagnosticLines.nfsList(
            totalMillis = 420, listMillis = 300, entries = 250, withAttributes = 248
        )

        assertTrue(
            line,
            line.endsWith(
                " nfs-list totalMs=420 listMs=300 waitMs=120 entries=250 attrs=listed:248,stat:2"
            )
        )
    }

    @Test
    fun aThumbnailFetchNamesNoPath() {
        val line = DiagnosticLines.thumbnail(
            "nfs", "Holiday on NAS.jpg", 35, DiagnosticLines.ThumbnailFrom.DISK, ok = true
        )

        assertTrue(line, " thumbnail result=ok source=nfs " in line)
        assertTrue(line, " ext=jpg from=disk ms=35" in line)
        assertNoPrivateParts(line)
    }

    @Test
    fun aThumbnailOfAnAudioFileWithoutPictureSaysItCameFromTheMemo() {
        val line = DiagnosticLines.thumbnail(
            "nfs", "b-01.mp3", 0, DiagnosticLines.ThumbnailFrom.MEMO, ok = true
        )

        assertTrue(line, " thumbnail result=ok source=nfs " in line)
        assertTrue(line, " ext=mp3 from=memo ms=0" in line)
        assertNoPrivateParts(line)
    }

    @Test
    fun aLoadOfARecycledHolderSaysItWasRecycled() {
        val activity = org.robolectric.Robolectric
            .buildActivity(androidx.activity.ComponentActivity::class.java).setup().get()
        val adapter = ImageViewerAdapter(activity, {}, NeighborPreloadGate(null)) {
            throw AssertionError("not loaded")
        }
        val holder = adapter.onCreateViewHolder(android.widget.FrameLayout(activity), 0)
        holder.timing = timing().also { it.markStarted() }

        adapter.onViewRecycled(holder)

        val line = lines.single()
        assertTrue(line, " result=cancelled " in line)
        assertTrue(line, " cancel=recycle " in line)
    }

    @Test
    fun theSelectedPageWritesHowLongItHasBeenSelected() {
        val priority = ViewerReadPriority(clock = { now })
        val page = path("1.jpg")
        val other = path("2.jpg")
        now = 100
        priority.onPageSelected(other)
        // Loaded as a neighbor from 150 on, selected at 400.
        now = 150
        val timing = ViewerLoadTiming(
            fileName = { "Holiday on NAS.jpg" }, source = { "nfs" }, preload = true,
            isCurrent = { priority.isCurrent(page) }, enabled = true, clock = { now },
            wallClock = { 0L }, sink = { lines += it },
            selectedAt = { priority.selectedAt(page) }
        )
        now = 400
        priority.onPageSelected(page)
        // Selecting the same page again, e.g. after a restore, does not start the time anew.
        now = 600
        priority.onPageSelected(page)
        now = 1_150
        timing.finish(ViewerLoadTiming.Result.OK)

        val line = lines.single()
        assertTrue(line, " page=current " in line)
        assertTrue(line, " sinceSelectMs=750 " in line)
        assertNoPrivateParts(line)
    }

    @Test
    fun aNeighborWritesNoTimeSinceSelection() {
        val priority = ViewerReadPriority(clock = { now })
        priority.onPageSelected(path("2.jpg"))
        val page = path("1.jpg")
        val timing = ViewerLoadTiming(
            fileName = { "a.jpg" }, source = { "nfs" }, preload = true,
            isCurrent = { priority.isCurrent(page) }, enabled = true, clock = { now },
            wallClock = { 0L }, sink = { lines += it },
            selectedAt = { priority.selectedAt(page) }
        )
        timing.finish(ViewerLoadTiming.Result.OK)

        assertFalse(lines.single(), "sinceSelectMs" in lines.single())
    }

    @Test
    fun theLineSaysWhetherTheFileHasAnExifThumbnail() {
        val used = timing()
        used.imageInfo = ImageInfo(
            attributes(), 8000, 6000, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL,
            exifThumbnailState = "160x120"
        )
        used.markPreviewShown(ViewerLoadTiming.Placeholder.EXIF)
        used.finish(ViewerLoadTiming.Result.OK)
        val normal = timing()
        normal.imageInfo = ImageInfo(
            attributes(), 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL
        )
        normal.finish(ViewerLoadTiming.Result.OK)

        assertTrue(lines[0], " exifThumb=160x120 " in lines[0])
        assertTrue(lines[0], " placeholder=exif " in lines[0])
        assertFalse(lines[1], "exifThumb" in lines[1])
        lines.forEach(::assertNoPrivateParts)
    }
}
