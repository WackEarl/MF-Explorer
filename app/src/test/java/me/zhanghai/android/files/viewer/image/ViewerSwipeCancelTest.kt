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
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Fast swiping in the viewer: only the selected page and its two neighbors load. A page that
 * leaves that window stops loading, also when its holder stays bound in RecyclerView's view
 * cache, and a page that enters the window loads again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerSwipeCancelTest {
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

    private val pages = (0..5).map { path("$it.jpg") }

    private val imageInfo =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun holderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(activity), 0)

    private fun awaitTrue(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (!condition() && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(10)
        }
        assertTrue(condition())
    }

    /**
     * The user starts at page 2 and swipes right to page 3. Page 1, the old previous page, is
     * outside the window now and its load is cancelled, although its holder is still bound.
     * Pages 2, 3 and 4 keep loading.
     */
    @Test(timeout = 20_000)
    fun swipingOnCancelsTheLoadOfThePageThatLeftTheWindow() {
        val gate = NeighborPreloadGate(pages[2])
        val window = ViewerSwipeWindow()
        val reads = CopyOnWriteArrayList<Path>()
        val release = CompletableDeferred<Unit>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, swipeWindow = window
        ) { path ->
            reads.add(path)
            release.await()
            imageInfo
        }.apply { replace(pages) }
        val holders = pages.indices.map { holderFor(adapter) }
        // ViewPager2 with its offscreen page limit and RecyclerView's view cache keep these
        // pages bound.
        pages.indices.forEach { adapter.onBindViewHolder(holders[it], it) }
        window.setPages(pages)
        window.onPageSelected(2)
        gate.onPageLoaded(pages[2])
        idle()
        awaitTrue { reads.containsAll(listOf(pages[1], pages[2], pages[3])) }

        // Swiped right to page 3.
        gate.onPageSelected(pages[3])
        adapter.reloadIfFailed(3)
        idle()

        assertTrue("page 1 must be cancelled", holders[1].read!!.isCancelled)
        assertFalse("page 2 is the previous page now", holders[2].read!!.isCancelled)
        assertFalse("page 3 is selected", holders[3].read!!.isCancelled)
        assertFalse("page 4 is the next page", holders[4].read!!.isCancelled)
        assertFalse(holders[1].loadJob.isActive)
        assertTrue(holders[2].loadJob.isActive)
        release.complete(Unit)
    }

    /** A bound page outside the window does not start loading, e.g. one RecyclerView prefetches. */
    @Test(timeout = 20_000)
    fun aPageBoundOutsideTheWindowDoesNotStartLoading() {
        val gate = NeighborPreloadGate(pages[0])
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, swipeWindow = window
        ) { path ->
            reads.add(path)
            imageInfo
        }.apply { replace(pages) }
        gate.onPageLoaded(pages[0])
        val far = holderFor(adapter)

        adapter.onBindViewHolder(far, 3)
        idle()
        Thread.sleep(200)
        idle()

        assertFalse(pages[3] in reads)
        assertTrue(far.read!!.isCancelled)
    }

    /** A page that was cancelled outside the window loads again when it enters the window. */
    @Test(timeout = 20_000)
    fun aCancelledPageLoadsAgainWhenItEntersTheWindow() {
        val gate = NeighborPreloadGate(pages[3])
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(3)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, swipeWindow = window
        ) { path ->
            reads.add(path)
            imageInfo
        }.apply { replace(pages) }
        gate.onPageLoaded(pages[3])
        val holder = holderFor(adapter)
        adapter.onBindViewHolder(holder, 1)
        idle()
        assertTrue(holder.read!!.isCancelled)

        // Swiped back to page 2, which is loaded: page 1 is its neighbor now.
        gate.onPageSelected(pages[2])
        gate.onPageLoaded(pages[2])
        adapter.reloadIfFailed(2)
        awaitTrue { pages[1] in reads }
    }
}
