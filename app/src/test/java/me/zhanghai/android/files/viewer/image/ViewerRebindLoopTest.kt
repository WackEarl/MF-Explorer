/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.viewpager2.widget.ViewPager2
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CompletableDeferred
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Regression tests for 2.1.16-rc1: the same page was started as a preload and cancelled over and
 * over. A bind of a holder for the page it already shows, and a page selection while a stale flag
 * of an earlier bind was set, started the load of the page again and cancelled the running one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerRebindLoopTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private val attributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BasicFileAttributes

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

    private val pages = (0..11).map { path("$it.jpg") }

    private val imageInfo =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun holderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(activity), 0)

    private fun count(reads: List<Path>, path: Path) = reads.count { it === path }

    /** Repeated binds of the same holder for the same page in the window keep the running load. */
    @Test(timeout = 20_000)
    fun repeatedBindsOfTheSamePageKeepTheRunningLoad() {
        val gate = NeighborPreloadGate(pages[2]).apply { onPageLoaded(pages[2]) }
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(2)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val release = CompletableDeferred<Unit>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            release.await()
            imageInfo
        }.apply { replace(pages) }
        val holder = holderFor(adapter)
        adapter.onBindViewHolder(holder, 2)
        idle()
        val load = holder.read!!
        assertEquals(1, count(reads, pages[2]))

        repeat(20) {
            adapter.onBindViewHolder(holder, 2)
            // The payload overload, as RecyclerView calls it after a change without payload.
            adapter.onBindViewHolder(holder, 2, mutableListOf())
            idle()
        }

        assertSame("no new load", load, holder.read)
        assertFalse("the running load is not cancelled", load.isCancelled)
        assertTrue(holder.loadJob.isActive)
        assertEquals("one load start", 1, count(reads, pages[2]))
        release.complete(Unit)
    }

    /** A data set change rebinds the shown pages. Their running loads go on. */
    @Test(timeout = 20_000)
    fun aDataSetChangeDoesNotRestartTheLoadsOfTheShownPages() {
        val gate = NeighborPreloadGate(pages[2]).apply { onPageLoaded(pages[2]) }
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(2)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val release = CompletableDeferred<Unit>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            release.await()
            imageInfo
        }.apply { replace(pages) }
        val pager = pagerFor(adapter, 2)
        val loadsBefore = boundHolders(adapter).associateWith { it.read }
        val readsBefore = reads.size
        assertTrue(loadsBefore.isNotEmpty())

        repeat(10) {
            adapter.replace(pages)
            idle()
        }

        for ((holder, load) in loadsBefore) {
            assertSame("holder ${holder.boundPath} keeps its load", load, holder.read)
            assertFalse(load!!.isCancelled)
        }
        assertEquals("no new load starts", readsBefore, reads.size)
        assertEquals(2, pager.currentItem)
        release.complete(Unit)
    }

    /**
     * A coroutine of an earlier bind that was cancelled outside the window ends after the holder
     * was bound again inside the window. It must not make the next page selection start the
     * running load again.
     */
    @Test(timeout = 20_000)
    fun aStaleCancelledBindDoesNotRestartTheRunningLoadOnPageSelection() {
        val gate = NeighborPreloadGate(pages[4])
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(4)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val release = CompletableDeferred<Unit>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            release.await()
            imageInfo
        }.apply { replace(pages) }
        val holder = holderFor(adapter)
        // Bound outside the window: cancelled at once.
        adapter.onBindViewHolder(holder, 1)
        val cancelled = holder.read!!
        assertTrue(cancelled.isCancelled)

        // Page 2 is selected, page 1 is its neighbor and loads again.
        gate.onPageSelected(pages[2])
        gate.onPageLoaded(pages[2])
        window.onPageSelected(2)
        adapter.onPageSelected(2)
        idle()
        val running = holder.read!!
        assertFalse(running.isCancelled)
        assertEquals(1, count(reads, pages[1]))

        // The coroutine of the cancelled bind ends now.
        // A new bind resets the flag; the stale coroutine of the cancelled bind sets it again.
        val flag = ImageViewerAdapter.ViewHolder::class.java
            .getDeclaredField("cancelledOutsideWindow").apply { isAccessible = true }
        assertFalse("the new bind reset the flag", flag.getBoolean(holder))
        flag.setBoolean(holder, true)
        repeat(5) {
            adapter.onPageSelected(2)
            idle()
        }

        assertSame("the running load stays", running, holder.read)
        assertFalse(running.isCancelled)
        assertEquals(1, count(reads, pages[1]))
        release.complete(Unit)
    }

    /** The current page is not cancelled while it stays selected, also when it is bound again. */
    @Test(timeout = 20_000)
    fun theCurrentPageIsNotCancelledWhileItStaysSelected() {
        val gate = NeighborPreloadGate(pages[3]).apply { onPageLoaded(pages[3]) }
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(3)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val release = CompletableDeferred<Unit>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            release.await()
            imageInfo
        }.apply { replace(pages) }
        val holder = holderFor(adapter)
        adapter.onBindViewHolder(holder, 3)
        idle()
        val load = holder.read!!

        repeat(10) {
            // ViewPager2 reports the selected page again, and rebinds the holder.
            gate.onPageSelected(pages[3])
            adapter.reloadIfFailed(3)
            adapter.onBindViewHolder(holder, 3)
            idle()
        }

        assertSame(load, holder.read)
        assertFalse("the current page keeps loading", load.isCancelled)
        assertTrue(holder.loadJob.isActive)
        assertEquals(1, count(reads, pages[3]))
        release.complete(Unit)
    }

    /** Rapid swiping over N pages starts at most about N + 2 loads. */
    @Test(timeout = 60_000)
    fun rapidSwipingOverNPagesStartsNoMoreThanNPlusTwoLoads() {
        val gate = NeighborPreloadGate(pages[0])
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            imageInfo
        }.apply { replace(pages) }
        val pager = pagerFor(adapter, 0)
        gate.onPageLoaded(pages[0])
        idle()

        val n = 8
        for (p in 1..n) {
            pager.setCurrentItem(p, true)
            repeat(20) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
            // Pages are bound again while the scroll settles.
            boundHolders(adapter).forEach { holder ->
                val position = pages.indexOf(holder.boundPath)
                if (position >= 0) {
                    adapter.onBindViewHolder(holder, position)
                }
            }
            idle()
        }

        assertTrue("pages were loaded", reads.isNotEmpty())
        assertTrue(
            "load starts ${reads.size} for $n swipes: $reads",
            reads.size <= n + 2
        )
    }

    private fun pagerFor(adapter: ImageViewerAdapter, position: Int): ViewPager2 {
        val pager = ViewPager2(activity).apply {
            offscreenPageLimit = 1
            this.adapter = adapter
            setCurrentItem(position, false)
        }
        activity.setContentView(pager)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                preloadGateOf(adapter).onPageSelected(pages.getOrNull(position))
                adapter.reloadIfFailed(position)
            }
        })
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        )
        pager.layout(0, 0, 400, 300)
        idle()
        return pager
    }

    private fun preloadGateOf(adapter: ImageViewerAdapter): NeighborPreloadGate {
        val field = ImageViewerAdapter::class.java.getDeclaredField("preloadGate")
        field.isAccessible = true
        return field.get(adapter) as NeighborPreloadGate
    }

    private fun boundHolders(adapter: ImageViewerAdapter): List<ImageViewerAdapter.ViewHolder> {
        val field = ImageViewerAdapter::class.java.getDeclaredField("boundHolders")
        field.isAccessible = true
        return (field.get(adapter) as Set<*>).map { it as ImageViewerAdapter.ViewHolder }
    }
}
