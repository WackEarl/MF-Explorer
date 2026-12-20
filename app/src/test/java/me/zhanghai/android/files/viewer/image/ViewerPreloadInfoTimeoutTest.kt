/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.os.Looper
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Issue #291: the info phase of a preload page hung for 15.75 s. A page that is not selected now
 * gives up reading its image info from the share after a time limit, so its read stops and the
 * turn goes on to the selected page. It loads again when it is selected.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerPreloadInfoTimeoutTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private val attributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BasicFileAttributes

    private fun nfsFile(name: String): Path =
        Authority("192.0.2.1", 0, "/export", Authority.DEFAULT_UID, Authority.DEFAULT_GID)
            .createNfsRootPath().resolve(name)

    private val pages = listOf(nfsFile("1.jpg"), nfsFile("2.jpg"), nfsFile("3.jpg"))

    private val imageInfo =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    private fun idleFor(millis: Long) =
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(millis))

    private fun holderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(activity), 0)

    /** The read turns and the swipe window of one test, with page [selected] selected. */
    private class Setup(val readPriority: ViewerReadPriority, val window: ViewerSwipeWindow)

    private fun setup(selected: Int): Setup {
        val readPriority = ViewerReadPriority().apply { onPageSelected(pages[selected]) }
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(selected)
        }
        return Setup(readPriority, window)
    }

    private fun adapter(
        setup: Setup,
        gate: NeighborPreloadGate,
        reads: MutableList<Path>,
        release: Map<Path, CompletableDeferred<Unit>>
    ) = ImageViewerAdapter(
        activity, {}, gate, readPriority = setup.readPriority, swipeWindow = setup.window,
        preloadInfoTimeoutMillis = TIMEOUT
    ) { path ->
        reads.add(path)
        release.getValue(path).await()
        imageInfo
    }.apply { replace(pages) }

    /** The neighbor hangs in its info read: after the limit it is cancelled and the turn is free. */
    @Test(timeout = 20_000)
    fun aNeighborThatHangsReadingItsInfoGivesUpItsTurn() {
        val setup = setup(selected = 0)
        val gate = NeighborPreloadGate(pages[0]).apply { onPageLoaded(pages[0]) }
        val reads = CopyOnWriteArrayList<Path>()
        val release = pages.associateWith { CompletableDeferred<Unit>() }
        val adapter = adapter(setup, gate, reads, release)
        val neighbor = holderFor(adapter)

        adapter.onBindViewHolder(neighbor, 1)
        idleFor(10)
        assertEquals(listOf(pages[1]), reads.toList())
        assertTrue(setup.readPriority.isHoldingOrWaiting(pages[1]))
        val read = neighbor.read!!

        idleFor(TIMEOUT - 50)
        assertFalse("not yet", read.isCancelled)
        idleFor(100)

        assertTrue("the read is cancelled", read.isCancelled)
        assertTrue(neighbor.cancelledOutsideWindow)
        assertFalse("the turn is free", setup.readPriority.isHoldingOrWaiting(pages[1]))
        assertFalse(neighbor.loadJob.isActive)
    }

    /** The page is loaded again when it is selected. */
    @Test(timeout = 20_000)
    fun theGivenUpNeighborLoadsAgainWhenItIsSelected() {
        val setup = setup(selected = 0)
        val gate = NeighborPreloadGate(pages[0]).apply { onPageLoaded(pages[0]) }
        val reads = CopyOnWriteArrayList<Path>()
        val release = pages.associateWith { CompletableDeferred<Unit>() }
        val adapter = adapter(setup, gate, reads, release)
        val neighbor = holderFor(adapter)
        adapter.onBindViewHolder(neighbor, 1)
        idleFor(TIMEOUT + 100)
        assertTrue(neighbor.read!!.isCancelled)

        setup.readPriority.onPageSelected(pages[1])
        gate.onPageSelected(pages[1])
        adapter.onPageSelected(1)
        idleFor(10)

        assertEquals(listOf(pages[1], pages[1]), reads.toList())
        assertFalse("a new read", neighbor.read!!.isCancelled)
        assertTrue(neighbor.loadJob.isActive)
    }

    /** The selected page reads as long as the share needs: its stall is the load timeout's job. */
    @Test(timeout = 20_000)
    fun theSelectedPageIsNotCutOff() {
        val setup = setup(selected = 0)
        val gate = NeighborPreloadGate(pages[0])
        val reads = CopyOnWriteArrayList<Path>()
        val release = pages.associateWith { CompletableDeferred<Unit>() }
        val adapter = adapter(setup, gate, reads, release)
        val holder = holderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        idleFor(TIMEOUT * 3)

        assertFalse(holder.read!!.isCancelled)
        assertTrue(holder.loadJob.isActive)
        assertEquals(listOf(pages[0]), reads.toList())
        release.getValue(pages[0]).complete(Unit)
    }

    /** A neighbor that is selected while it reads is not cut off either. */
    @Test(timeout = 20_000)
    fun aNeighborThatIsSelectedWhileItReadsIsNotCutOff() {
        val setup = setup(selected = 0)
        val gate = NeighborPreloadGate(pages[0]).apply { onPageLoaded(pages[0]) }
        val reads = CopyOnWriteArrayList<Path>()
        val release = pages.associateWith { CompletableDeferred<Unit>() }
        val adapter = adapter(setup, gate, reads, release)
        val neighbor = holderFor(adapter)
        adapter.onBindViewHolder(neighbor, 1)
        idleFor(TIMEOUT / 2)

        setup.readPriority.onPageSelected(pages[1])
        gate.onPageSelected(pages[1])
        adapter.onPageSelected(1)
        idleFor(TIMEOUT * 3)

        assertFalse(neighbor.read!!.isCancelled)
        assertTrue(neighbor.loadJob.isActive)
        assertEquals(listOf(pages[1]), reads.toList())
        release.getValue(pages[1]).complete(Unit)
    }

    /** A neighbor that waits for its turn behind another page is not given up on while it waits. */
    @Test(timeout = 20_000)
    fun theWaitForTheTurnIsNotCounted() {
        val setup = setup(selected = 0)
        val gate = NeighborPreloadGate(pages[0]).apply { onPageLoaded(pages[0]) }
        val reads = CopyOnWriteArrayList<Path>()
        val release = pages.associateWith { CompletableDeferred<Unit>() }
        val adapter = adapter(setup, gate, reads, release)
        // Another page holds the turn.
        val held = runBlocking { setup.readPriority.acquire(pages[2]) }
        val neighbor = holderFor(adapter)

        adapter.onBindViewHolder(neighbor, 1)
        idleFor(TIMEOUT * 3)
        assertTrue("still waiting", reads.isEmpty())
        assertFalse(neighbor.read!!.isCancelled)

        setup.readPriority.release(held)
        idleFor(TIMEOUT / 2)
        assertEquals(listOf(pages[1]), reads.toList())
        assertFalse(neighbor.read!!.isCancelled)
        release.getValue(pages[1]).complete(Unit)
    }

    /** The debug log says why the neighbor stopped: it ran out of time reading its info. */
    @Test(timeout = 20_000)
    fun theDebugLogNamesTheInfoTimeoutAsTheReasonTheNeighborStopped() {
        val originalEnabledSource = DebugLog.enabledSource
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        DebugLog.enabledSource = { true }
        val log = DebugLog.logFile().also { it.clear() }
        try {
            val setup = setup(selected = 0)
            val gate = NeighborPreloadGate(pages[0]).apply { onPageLoaded(pages[0]) }
            val reads = CopyOnWriteArrayList<Path>()
            val release = pages.associateWith { CompletableDeferred<Unit>() }
            val adapter = adapter(setup, gate, reads, release)
            val neighbor = holderFor(adapter)
            adapter.onBindViewHolder(neighbor, 1)
            idleFor(TIMEOUT + 100)
            assertTrue(neighbor.read!!.isCancelled)

            DebugLog.flush()
            val lines = log.files().joinToString("") { it.readText() }.lines()
                .filter { " result=cancelled " in it }
            assertEquals(lines.toString(), 1, lines.size)
            assertTrue(lines.single(), " cancel=info_timeout" in lines.single())
        } finally {
            DebugLog.enabledSource = originalEnabledSource
        }
    }

    private companion object {
        const val TIMEOUT = 400L
    }
}
