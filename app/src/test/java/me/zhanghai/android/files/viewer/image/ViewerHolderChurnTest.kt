/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.ui.DepthPageTransformer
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
import java.util.concurrent.atomic.AtomicInteger

/**
 * Regression tests for 2.1.16-rc2: while swiping, RecyclerView created dozens of new view holders
 * per page, and each of them started a load that was cancelled again. A bind fades the error text
 * out. That ViewPropertyAnimator marks the error text, and so the item view, as having transient
 * state, and a view that is not attached, e.g. one bound by RecyclerView's prefetch, does not run
 * the animation for a while. RecyclerView does not recycle a holder with transient state, so the
 * next prefetch of the same position created another holder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerHolderChurnTest {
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

    private val pages = (0..14).map { path("$it.jpg") }

    private val imageInfo =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    private fun idle(ms: Long = 0) {
        if (ms == 0L) shadowOf(Looper.getMainLooper()).idle()
        else shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private class Env(val adapter: ImageViewerAdapter, val pager: ViewPager2, val reads: List<Path>) {
        val recyclerView: RecyclerView
            get() = pager.getChildAt(0) as RecyclerView
        val recycler: RecyclerView.Recycler
            get() = RecyclerView::class.java.getDeclaredField("mRecycler")
                .apply { isAccessible = true }.get(recyclerView) as RecyclerView.Recycler
    }

    private fun env(readImageInfo: (suspend (Path) -> ImageInfo)? = null): Env {
        val gate = NeighborPreloadGate(pages[0])
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(activity, {}, gate, swipeWindow = window) { path ->
            reads.add(path)
            readImageInfo?.invoke(path) ?: imageInfo
        }.apply { replace(pages) }
        val pager = ViewPager2(activity).apply {
            offscreenPageLimit = 1
            this.adapter = adapter
            setCurrentItem(0, false)
            // As in ImageViewerFragment. This also turns the item animator off.
            setPageTransformer(DepthPageTransformer)
        }
        activity.setContentView(pager)
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) {
                gate.onPageSelected(pages.getOrNull(position))
                adapter.reloadIfFailed(position)
            }
        })
        pager.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        )
        pager.layout(0, 0, 400, 300)
        idle()
        gate.onPageLoaded(pages[0])
        idle()
        return Env(adapter, pager, reads)
    }

    /**
     * Regression for 2.1.16-rc3, hang: swiping over 10 pages while every image info read is slow.
     * The page the user stops on must finish, loads per position must stay low, and the file
     * list's thumbnails, which do not use the viewer turn or the swipe window, must keep loading.
     */
    @Test(timeout = 120_000)
    fun swipingOverTenPagesWithSlowReadsFinishesTheCurrentPageAndKeepsThumbnailsLoading() {
        val env = env { _ ->
            Thread.sleep(40)
            imageInfo
        }
        val thumbnails = AtomicInteger()
        val thumbnailThread = Thread {
            repeat(12) {
                Thread.sleep(30)
                thumbnails.incrementAndGet()
            }
        }.apply { isDaemon = true; start() }
        val holdersBefore = holdersCreated()
        for (p in 1..10) {
            env.pager.beginFakeDrag()
            repeat(14) {
                env.pager.fakeDragBy(-30f)
                idle(16)
                for (ahead in 1..4) {
                    val position = env.pager.currentItem + ahead
                    if (position <= pages.lastIndex && !isAttached(env, position)) {
                        prefetch(env, position)
                    }
                }
            }
            env.pager.endFakeDrag()
            repeat(30) { idle(16) }
        }
        val current = env.pager.currentItem
        val deadline = System.currentTimeMillis() + 5_000
        while (env.reads.none { it === pages[current] } && System.currentTimeMillis() < deadline) {
            idle(16)
            Thread.sleep(10)
        }
        thumbnailThread.join(5_000)

        val perPosition = pages.indices.associateWith { position -> env.reads.count { it === pages[position] } }
        val holders = holdersCreated() - holdersBefore
        assertTrue("current page $current was read", env.reads.any { it === pages[current] })
        assertTrue("thumbnails while swiping: ${thumbnails.get()}", thumbnails.get() >= 10)
        assertTrue("loads per position $perPosition", perPosition.values.max() <= 4)
        assertTrue("holders created $holders", holders <= 8)
        assertTrue("bound holders ${boundHolders(env.adapter).size}", boundHolders(env.adapter).size <= 8)
    }

    private fun staticCounter(owner: Class<*>, name: String): AtomicInteger =
        owner.getDeclaredField(name).apply { isAccessible = true }.get(null) as AtomicInteger

    private fun holdersCreated(): Int =
        staticCounter(ImageViewerAdapter.ViewHolder::class.java, "nextHolderId").get()

    private fun loadsStarted(): Int =
        staticCounter(ViewerLoadIds::class.java, "nextId").get()

    /**
     * What RecyclerView's GapWorker does for a position that is not attached: get a holder for it,
     * which binds it, and put it back into the cache.
     */
    private fun prefetch(env: Env, position: Int) {
        val view = env.recycler.getViewForPosition(position)
        val holder = env.recyclerView.getChildViewHolder(view)
        if (holderFlag(holder, "isBound") && !holderFlag(holder, "isInvalid")) {
            env.recycler.recycleView(view)
        } else {
            env.recyclerView.recycledViewPool.putRecycledView(holder)
        }
    }

    private fun isAttached(env: Env, position: Int): Boolean =
        env.recyclerView.findViewHolderForAdapterPosition(position) != null

    private fun holderFlag(holder: RecyclerView.ViewHolder, name: String): Boolean =
        RecyclerView.ViewHolder::class.java.getDeclaredMethod(name)
            .apply { isAccessible = true }.invoke(holder) as Boolean

    private fun boundHolders(adapter: ImageViewerAdapter): List<ImageViewerAdapter.ViewHolder> {
        val field = ImageViewerAdapter::class.java.getDeclaredField("boundHolders")
        field.isAccessible = true
        return (field.get(adapter) as Set<*>).map { it as ImageViewerAdapter.ViewHolder }
    }

    /**
     * RecyclerView's prefetch binds a holder for a position and recycles it again. A holder that
     * can be recycled is reused by the next prefetch.
     */
    @Test(timeout = 60_000)
    fun prefetchingAPageAgainReusesTheRecycledHolder() {
        val env = env()
        val holdersBefore = holdersCreated()
        val loadsBefore = loadsStarted()
        repeat(20) {
            val view = env.recycler.getViewForPosition(4)
            val holder = env.recyclerView.getChildViewHolder(view)
            assertTrue(
                "a prefetched holder can be recycled",
                holder.isRecyclable && !view.hasTransientState()
            )
            env.recycler.recycleView(view)
            idle(8)
        }
        val holders = holdersCreated() - holdersBefore
        val loads = loadsStarted() - loadsBefore
        assertTrue("holders created by 20 prefetches: $holders", holders <= 1)
        assertTrue("loads started by 20 prefetches: $loads", loads <= 1)
    }

    /** Quick swiping over 10 pages creates only a handful of holders and loads. */
    @Test(timeout = 120_000)
    fun quickSwipingOverTenPagesCreatesOnlyAHandfulOfHoldersAndLoads() {
        val env = env()
        val holdersBefore = holdersCreated()
        val loadsBefore = loadsStarted()
        for (p in 1..10) {
            env.pager.beginFakeDrag()
            repeat(14) {
                env.pager.fakeDragBy(-30f)
                idle(16)
                // RecyclerView's prefetch of the pages ahead, once per frame while scrolling.
                for (ahead in 1..4) {
                    val position = env.pager.currentItem + ahead
                    if (position <= pages.lastIndex && !isAttached(env, position)) {
                        prefetch(env, position)
                    }
                }
            }
            env.pager.endFakeDrag()
            repeat(30) { idle(16) }
        }
        val holders = holdersCreated() - holdersBefore
        val loads = loadsStarted() - loadsBefore
        // Offscreen pages on both sides, the view cache and a prefetch: a handful, not dozens.
        assertTrue("holders created while swiping over 10 pages: $holders", holders <= 8)
        assertTrue("loads started while swiping over 10 pages: $loads", loads <= 40)
        assertTrue("bound holders ${boundHolders(env.adapter).size}", boundHolders(env.adapter).size <= 8)
    }
}
