/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Rect
import android.net.Uri
import java8.nio.file.Path
import me.zhanghai.android.files.testing.TestJpegs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * The large image view's decodes take turns, the selected image first: a neighbor that decodes
 * at the same time as the selected image slowed both down on a phone.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ViewerDecodeTurnTest {
    private val context = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("content://nobody/image.jpg")
    private val jpeg = TestJpegs.encode(TestJpegs.quadrants(320, 240))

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

    private val selected = path("1.jpg")
    private val neighbor = path("2.jpg")
    private val otherNeighbor = path("3.jpg")

    /** A decoder of [path] whose tiles record when they start and wait for [release]. */
    private fun decoder(
        path: Path,
        priority: ViewerReadPriority,
        events: MutableList<String>,
        started: CountDownLatch? = null,
        release: CountDownLatch? = null
    ) = PathImageRegionDecoder(
        path,
        decodeTile = { decoder, rect, options ->
            events += "start $path"
            started?.countDown()
            release?.await(5, TimeUnit.SECONDS)
            decoder.decodeRegion(rect, options).also { events += "end $path" }
        },
        open = { ByteArrayInputStream(jpeg) }
    ).apply {
        decodePriority = priority
        bytesCache = ViewerFileBytesCache(maxBytes = 0)
        init(context, uri)
    }

    @Test(timeout = 20_000)
    fun aNeighborDoesNotDecodeWhileTheSelectedImageDecodes() {
        val priority = ViewerReadPriority().apply { onPageSelected(selected) }
        val events = Collections.synchronizedList(mutableListOf<String>())
        val selectedStarted = CountDownLatch(1)
        val releaseSelected = CountDownLatch(1)
        val selectedDecoder = decoder(selected, priority, events, selectedStarted, releaseSelected)
        val neighborDecoder = decoder(neighbor, priority, events)

        val selectedTile = thread { selectedDecoder.decodeRegion(Rect(0, 0, 160, 120), 1) }
        assertTrue(selectedStarted.await(5, TimeUnit.SECONDS))
        val neighborTile = thread { neighborDecoder.decodeRegion(Rect(0, 0, 160, 120), 1) }
        // Long enough for the neighbor's tile to start if nothing held it back.
        Thread.sleep(300)
        assertFalse(events.toString(), "start $neighbor" in events)

        releaseSelected.countDown()
        selectedTile.join(5_000)
        neighborTile.join(5_000)
        assertEquals(
            listOf("start $selected", "end $selected", "start $neighbor", "end $neighbor"),
            events.toList()
        )
    }

    @Test(timeout = 20_000)
    fun theSelectedImageDecodesBeforeANeighborThatWaitedLonger() {
        val priority = ViewerReadPriority().apply { onPageSelected(otherNeighbor) }
        val events = Collections.synchronizedList(mutableListOf<String>())
        val runningStarted = CountDownLatch(1)
        val releaseRunning = CountDownLatch(1)
        val running = decoder(otherNeighbor, priority, events, runningStarted, releaseRunning)
        val waitingNeighbor = decoder(neighbor, priority, events)
        val selectedDecoder = decoder(selected, priority, events)

        val runningTile = thread { running.decodeRegion(Rect(0, 0, 10, 10), 1) }
        assertTrue(runningStarted.await(5, TimeUnit.SECONDS))
        val neighborTile = thread { waitingNeighbor.decodeRegion(Rect(0, 0, 10, 10), 1) }
        while (priority.waitingCount < 1) Thread.sleep(5)
        // The user swiped on to the image whose decode asks last.
        priority.onPageSelected(selected)
        val selectedTile = thread { selectedDecoder.decodeRegion(Rect(0, 0, 10, 10), 1) }
        while (priority.waitingCount < 2) Thread.sleep(5)

        releaseRunning.countDown()
        listOf(runningTile, neighborTile, selectedTile).forEach { it.join(5_000) }
        assertEquals(
            listOf(
                "start $otherNeighbor", "end $otherNeighbor", "start $selected", "end $selected",
                "start $neighbor", "end $neighbor"
            ),
            events.toList()
        )
    }

    @Test(timeout = 20_000)
    fun aDecodeWaitIsWrittenOnTheLoadLine() {
        val priority = ViewerReadPriority().apply { onPageSelected(selected) }
        val lines = mutableListOf<String>()
        var now = 0L
        val timing = ViewerLoadTiming(
            { "a.jpg" }, { "nfs" }, preload = true, enabled = true, clock = { now },
            wallClock = { 0L }, sink = { lines += it }
        )
        val turn = priority.acquireBlocking(selected)
        val waited = thread {
            priority.inTurnBlocking(neighbor, timing, { true }) { }
        }
        Thread.sleep(120)
        priority.release(turn)
        waited.join(5_000)
        timing.finish(ViewerLoadTiming.Result.OK)

        val wait = Regex(" decodeWaitMs=(\\d+)").find(lines.single())?.groupValues?.get(1)
        assertTrue(lines.single(), wait != null && wait.toLong() >= 100)
    }
}
