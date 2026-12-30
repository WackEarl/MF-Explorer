/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Looper
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.Coil
import coil.ImageLoader
import coil.decode.DataSource
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.intercept.Interceptor
import coil.request.ImageResult
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.DecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.provider.nfs.createNfsRootPath
import me.zhanghai.android.files.testing.TestJpegs
import okio.Buffer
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLog
import coil.memory.MemoryCache
import java.io.ByteArrayInputStream
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Issues #53 and #51 on a real view holder. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class ImageViewerAdapterTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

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

    private val attributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BasicFileAttributes

    /** For the memory cache key of a placeholder, and the size the large view reads. */
    private val datedAttributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ ->
        when (method.name) {
            "lastModifiedTime" -> FileTime.fromMillis(0)
            // Not known, as some servers report it.
            "size" -> 0L
            else -> throw UnsupportedOperationException(method.name)
        }
    } as BasicFileAttributes

    private val first = path("1.jpg")
    private val second = path("2.jpg")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun holderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(activity), 0)

    /** A holder whose views are on screen, so delayed view callbacks run. */
    private fun attachedHolderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder {
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        return adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
    }

    private fun advance(millis: Long) =
        shadowOf(Looper.getMainLooper()).idleFor(millis, TimeUnit.MILLISECONDS)

    private val showDelay: Long
        get() = activity.resources.getInteger(R.integer.image_viewer_progress_show_delay).toLong()

    private val genericError: String
        get() = activity.getString(R.string.image_viewer_error) + "\n" +
            activity.getString(R.string.image_viewer_error_retry)

    private fun imageInfo() =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    @Test
    fun aRebindDuringALoadNeverShowsTheOldImage() {
        val gate = NeighborPreloadGate(first)
        val firstInfo = CompletableDeferred<ImageInfo>()
        val adapter = ImageViewerAdapter(activity, {}, gate) { path ->
            when (path) {
                first -> firstInfo.await()
                else -> throw IOException("second failed")
            }
        }.apply { replace(listOf(first, second)) }
        val holder = holderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        idle()
        // Swiped on and the holder was reused for the next image while the first still loads.
        gate.onPageSelected(second)
        adapter.onBindViewHolder(holder, 1)
        idle()
        assertEquals(genericError, holder.binding.errorText.text)

        // A normal image would be handed to the image view if this result were still applied.
        firstInfo.complete(
            ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)
        )
        idle()

        assertEquals(genericError, holder.binding.errorText.text)
        assertFalse(holder.binding.image.isVisible)
        assertFalse(holder.binding.largeImage.isVisible)
    }

    @Test
    fun aCancellationFromTheReadIsAnErrorAndReleasesTheNeighbors() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            // E.g. a cancelled future inside an NFS read, while the page itself is still bound.
            throw CancellationException("read cancelled")
        }.apply { replace(listOf(first, second)) }
        val holder = holderFor(adapter)
        val neighbor = holderFor(adapter)

        adapter.onBindViewHolder(neighbor, 1)
        adapter.onBindViewHolder(holder, 0)
        idle()

        assertEquals(genericError, holder.binding.errorText.text)
        // The neighbor was let through after the current page failed, and failed the same way.
        assertEquals(genericError, neighbor.binding.errorText.text)
    }

    /** Issue #58: a loading indicator over the placeholder, without flashing. */
    @Test
    fun theLoadingIndicatorAppearsAfterTheDelayAndIsDrawnOverTheImage() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            CompletableDeferred<ImageInfo>().await()
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(showDelay / 2)
        assertFalse(holder.binding.progress.isVisible)
        advance(showDelay)

        assertTrue(holder.binding.progress.isVisible)
        // Last in the frame, so the thumbnail placeholder does not cover it.
        val root = holder.binding.root
        assertEquals(root.childCount - 1, root.indexOfChild(holder.binding.progress))
    }

    @Test
    fun aLoadThatEndsWithinTheDelayNeverShowsTheIndicator() {
        val gate = NeighborPreloadGate(first)
        val info = CompletableDeferred<ImageInfo>()
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            info.await()
            throw IOException("gone")
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)
        var everShown = false
        holder.binding.progress.viewTreeObserver.addOnPreDrawListener {
            everShown = everShown || holder.binding.progress.isVisible
            true
        }

        adapter.onBindViewHolder(holder, 0)
        advance(showDelay / 3)
        info.complete(imageInfo())
        advance(showDelay * 4)

        assertTrue(holder.binding.errorText.isVisible)
        assertFalse(everShown)
        assertFalse(holder.binding.progress.isVisible)
    }

    /**
     * The indicator shows after a delay. A rebind while it is on screen posts that delay again,
     * and the error of the new page, which comes sooner, must cancel it: the indicator would
     * otherwise appear over the error page when the delay runs out, and nothing hides it again.
     */
    @Test
    fun aRebindWhileTheIndicatorShowsDoesNotBringItBackOverTheError() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) { path ->
            when (path) {
                first -> CompletableDeferred<ImageInfo>().await()
                else -> throw IOException("second failed")
            }
        }.apply { replace(listOf(first, second)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(showDelay * 2)
        assertTrue(holder.binding.progress.isVisible)
        gate.onPageSelected(second)
        adapter.onBindViewHolder(holder, 1)
        advance(showDelay / 3)
        assertEquals(genericError, holder.binding.errorText.text)
        advance(showDelay * 4)

        assertTrue(holder.binding.errorText.isVisible)
        assertFalse(holder.binding.progress.isVisible)
    }

    @Test
    fun anErrorHidesTheIndicator() {
        val gate = NeighborPreloadGate(first)
        val info = CompletableDeferred<ImageInfo>()
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            info.await()
            throw IOException("offline")
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(showDelay * 2)
        assertTrue(holder.binding.progress.isVisible)
        info.complete(imageInfo())
        advance(1000)

        assertTrue(holder.binding.errorText.isVisible)
        assertFalse(holder.binding.progress.isVisible)
    }

    /**
     * A fast read failure calls showError() on the same turn as loadImage()'s fadeOut.
     * The duration-0 fadeOut must not hide the error page after fadeIn has already run.
     */
    @Test
    fun aFastFailureKeepsTheErrorPageVisibleAfterTheFadeOutEnds() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            throw IOException("broken")
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(activity.resources.getInteger(android.R.integer.config_shortAnimTime).toLong() * 3)

        assertTrue(holder.binding.errorText.isVisible)
        assertEquals(genericError, holder.binding.errorText.text)
        assertFalse(holder.binding.progress.isVisible)
    }

    @Test
    fun recyclingHidesTheIndicatorAndCancelsAPendingOne() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            CompletableDeferred<ImageInfo>().await()
        }.apply { replace(listOf(first, second)) }
        val holder = attachedHolderFor(adapter)
        adapter.onBindViewHolder(holder, 0)
        advance(showDelay * 2)
        assertTrue(holder.binding.progress.isVisible)

        adapter.onViewRecycled(holder)
        advance(1000)
        assertFalse(holder.binding.progress.isVisible)

        // Swiped away before the delay ran out.
        gate.onPageSelected(second)
        adapter.onBindViewHolder(holder, 1)
        advance(showDelay / 2)
        adapter.onViewRecycled(holder)
        advance(showDelay * 4)
        assertFalse(holder.binding.progress.isVisible)
    }

    /**
     * A large image is decoded from its path. The view's default decoder would open our file
     * provider's URI, which for a remote file is a proxy file descriptor that can hang the system.
     */
    @Test
    fun aLargeImageIsDecodedFromItsPathNotAContentUri() {
        val gate = NeighborPreloadGate(first)
        val decoderPaths = mutableListOf<Path>()
        val opened = CountDownLatch(1)
        val adapter = ImageViewerAdapter(
            activity, {}, gate,
            newLargeImageDecoder = { path ->
                decoderPaths.add(path)
                PathImageRegionDecoder(path) {
                    opened.countDown()
                    ByteArrayInputStream(TestJpegs.encode(TestJpegs.quadrants(96, 64)))
                }
            }
        ) {
            // 61 MP like a large camera JPEG: too large for a bitmap, so the large view.
            ImageInfo(
                datedAttributes, 9504, 6336, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL
            )
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        idle()

        assertTrue(holder.binding.largeImage.isVisible)
        // The view initializes its decoder on a background executor. Its own decoder would
        // have opened a content URI instead.
        assertTrue(opened.await(10, TimeUnit.SECONDS))
        assertEquals(1, decoderPaths.size)
        assertTrue(decoderPaths.single() === first)
        idle()
        assertFalse(holder.binding.errorText.isVisible)
    }

    /** B2: a neighbor that failed offline loads again when it is shown. */
    @Test
    fun aFailedPageLoadsAgainWhenItIsSelected() {
        val gate = NeighborPreloadGate(first)
        var online = false
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            if (!online) {
                throw IOException("offline")
            }
            CompletableDeferred<ImageInfo>().await()
        }.apply { replace(listOf(first, second)) }
        val reloaded = mutableListOf<Int>()
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                assertTrue("reload without a payload", payload != null)
                repeat(itemCount) { reloaded += positionStart + it }
            }
        })
        val current = holderFor(adapter)
        val neighbor = holderFor(adapter)
        adapter.onBindViewHolder(current, 0)
        adapter.onBindViewHolder(neighbor, 1)
        idle()
        assertTrue(neighbor.binding.errorText.isVisible)

        // Back online, swiped to the neighbor: the page is bound again.
        online = true
        gate.onPageSelected(second)
        adapter.reloadIfFailed(1)
        assertEquals(listOf(1), reloaded)
        adapter.onBindViewHolder(neighbor, 1)
        idle()
        assertFalse(neighbor.binding.errorText.isVisible)

        // A page that did not fail is left alone, and a reload is only asked for once.
        adapter.reloadIfFailed(1)
        assertEquals(listOf(1), reloaded)
    }

    @Test
    fun aPageThatLoadedIsNotReloaded() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            CompletableDeferred<ImageInfo>().await()
        }.apply { replace(listOf(first, second)) }
        var changes = 0
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changes++
            }
        })
        adapter.onBindViewHolder(holderFor(adapter), 0)
        idle()

        adapter.reloadIfFailed(0)
        adapter.reloadIfFailed(1)
        // Out of range, e.g. right after a delete.
        adapter.reloadIfFailed(5)

        assertEquals(0, changes)
    }

    /**
     * 7f050f28: the large image view loads its base layer with its bitmap decoder, which opens
     * the URI. The view is given the dummy URI mfx-large-image:, so the adapter has to give it a
     * bitmap decoder that reads the path. Otherwise the base layer fails with "No content
     * provider: mfx-large-image:".
     */
    @Test
    fun theLargeImageViewGetsABitmapDecoderThatReadsThePath() {
        val gate = NeighborPreloadGate(first)
        val adapter = ImageViewerAdapter(
            activity, {}, gate,
            newLargeImageDecoder = { path ->
                PathImageRegionDecoder(path) {
                    ByteArrayInputStream(TestJpegs.encode(TestJpegs.quadrants(96, 64)))
                }
            }
        ) {
            ImageInfo(
                datedAttributes, 9504, 6336, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL
            )
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        idle()

        assertTrue(holder.binding.largeImage.isVisible)
        val factory = SubsamplingScaleImageView::class.java
            .getDeclaredField("bitmapDecoderFactory")
            .apply { isAccessible = true }
            .get(holder.binding.largeImage) as DecoderFactory<*>
        // Behind the wrapper that keeps paths out of the view's own failure log.
        val decoder = (factory.make() as LogSafeBitmapDecoder).decoder
        assertTrue("bitmap decoder is ${decoder.javaClass.name}", decoder is PathImageBitmapDecoder)
    }

    /**
     * 9f61e7e7: Coil cancels a view's request when the view is detached, e.g. a page that leaves
     * the screen while it loads and sits in RecyclerView's view cache. If the request of the
     * current bind is cancelled while its view is attached, the page would keep its spinner, so it
     * is started again. After three cancellations it shows the error page.
     */
    @Test
    fun aCoilRequestCancelledWhileItsViewIsAttachedIsStartedAgain() {
        val gate = NeighborPreloadGate(first)
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val release = CompletableDeferred<Unit>()
        try {
            Coil.setImageLoader(
                ImageLoader.Builder(activity)
                    .components {
                        add(object : Interceptor {
                            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                                requests.incrementAndGet()
                                release.await()
                                return chain.proceed(chain.request)
                            }
                        })
                        add(Fetcher.Factory<Pair<Path, BasicFileAttributes>> { _, _, _ ->
                            val jpeg = TestJpegs.encode(TestJpegs.quadrants(64, 48))
                            Fetcher {
                                SourceResult(
                                    coil.decode.ImageSource(Buffer().write(jpeg), activity),
                                    "image/jpeg", DataSource.NETWORK
                                )
                            }
                        })
                    }
                    .build()
            )
            val adapter = ImageViewerAdapter(activity, {}, gate) {
                ImageInfo(
                    datedAttributes, 100, 100, "image/jpeg".asMimeType(),
                    LargeImageOrientation.NORMAL
                )
            }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)
            adapter.onBindViewHolder(holder, 0)
            awaitCount(requests, 1)

            coil.util.CoilUtils.dispose(holder.binding.image)
            idle()
            awaitCount(requests, 2)
            assertFalse(holder.binding.errorText.isVisible)

            // Cancelled again and again: after three restarts the page shows the error.
            repeat(3) {
                coil.util.CoilUtils.dispose(holder.binding.image)
                idle()
            }
            val deadline = System.currentTimeMillis() + 5_000
            while (!holder.binding.errorText.isVisible && System.currentTimeMillis() < deadline) {
                idle()
                Thread.sleep(10)
            }
            assertTrue(holder.binding.errorText.isVisible)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    private fun awaitCount(counter: java.util.concurrent.atomic.AtomicInteger, count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (counter.get() < count && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(10)
        }
        assertTrue("requests: ${counter.get()}, expected at least $count", counter.get() >= count)
    }

    /** A large image decoder that opens the file but cannot decode it, like HEIC on some devices. */
    private class UndecodableDecoder(
        private val width: Int,
        private val height: Int,
        val hang: CountDownLatch? = null
    ) : ImageRegionDecoder {
        @Volatile
        private var ready = false
        val decodeAttempts = java.util.concurrent.atomic.AtomicInteger()

        override fun init(context: Context, uri: Uri): Point {
            ready = true
            return Point(width, height)
        }

        override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
            decodeAttempts.incrementAndGet()
            hang?.await(30, TimeUnit.SECONDS)
            throw RuntimeException("Cannot decode region of r12-large.heic")
        }

        override fun isReady(): Boolean = ready

        override fun recycle() {
            ready = false
        }
    }

    /**
     * #130 B2: going back from the viewer did not recycle its pages, so a large image decoder
     * was never recycled and the tiles line, written on recycle, was missing after a zoom.
     */
    @Test
    fun leavingTheViewerRecyclesTheDecodersOfTheBoundPages() {
        val gate = NeighborPreloadGate(first)
        val decoder = ColorDecoder(Color.BLUE)
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder }
        ) {
            ImageInfo(
                datedAttributes, 9504, 6336, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL
            )
        }.apply { replace(listOf(first)) }
        val recyclerView = RecyclerView(activity)
        adapter.onAttachedToRecyclerView(recyclerView)
        val holder = attachedHolderFor(adapter)
        adapter.onBindViewHolder(holder, 0)
        drawUntil(holder.binding.root) { decoder.tiles.get() > 0 }
        assertTrue(decoder.tiles.get() > 0)
        assertFalse(decoder.recycled.get())

        // The fragment's view is destroyed; RecyclerView does not recycle the holder.
        adapter.onDetachedFromRecyclerView(recyclerView)
        idle()

        assertTrue(decoder.recycled.get())
    }

    /** Lays out and draws [view] until [done], as the view only decodes tiles when drawn. */
    private fun drawUntil(view: View, timeoutMillis: Long = 10_000, done: () -> Boolean) {
        val bitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        val deadline = System.currentTimeMillis() + timeoutMillis
        while (!done() && System.currentTimeMillis() < deadline) {
            idle()
            view.measure(
                View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
            )
            view.layout(0, 0, 400, 300)
            view.draw(Canvas(bitmap))
            Thread.sleep(10)
        }
    }

    private fun largeImageInfo() =
        // 8000 × 6000 like r12-large.heic: too large for a bitmap, so the large view.
        ImageInfo(datedAttributes, 8000, 6000, "image/heic".asMimeType(), LargeImageOrientation.NORMAL)

    /** B4: a large image whose tiles cannot be decoded shows the error page, not a spinner. */
    @Test
    fun aLargeImageWhoseTilesCannotBeDecodedShowsTheErrorPage() {
        val gate = NeighborPreloadGate(first)
        val decoder = UndecodableDecoder(8000, 6000)
        val reads = mutableListOf<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder }
        ) { path ->
            reads.add(path)
            largeImageInfo()
        }.apply { replace(listOf(first, second)) }
        val holder = attachedHolderFor(adapter)
        val neighbor = holderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        adapter.onBindViewHolder(neighbor, 1)
        advance(showDelay * 2)
        assertTrue(holder.binding.progress.isVisible)
        drawUntil(holder.binding.root) { holder.binding.errorText.isVisible }

        assertTrue(decoder.decodeAttempts.get() > 0)
        assertTrue(holder.binding.errorText.isVisible)
        assertEquals(genericError, holder.binding.errorText.text)
        assertFalse(holder.binding.progress.isVisible)
        assertFalse(holder.binding.largeImage.isVisible)
        // The page counts as loaded, so the neighbor waiting for it is let through.
        idle()
        assertTrue(reads.any { it === second })
    }

    /** A decoder that never returns ends in the error page once the decode timeout ran out. */
    @Test
    fun aLargeImageDecoderThatHangsShowsTheErrorPageAfterTheTimeout() {
        val gate = NeighborPreloadGate(first)
        val hang = CountDownLatch(1)
        val decoder = UndecodableDecoder(8000, 6000, hang)
        // Generous, because the test clock may jump by several seconds while the view animates.
        val timeout = 60_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder },
            largeImageDecodeTimeoutMillis = timeout
        ) { largeImageInfo() }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            drawUntil(holder.binding.root) { decoder.decodeAttempts.get() > 0 }
            assertTrue(decoder.decodeAttempts.get() > 0)
            advance(1000)
            advance(1000)
            assertFalse(holder.binding.errorText.isVisible)
            assertTrue(holder.binding.progress.isVisible)

            advance(timeout)

            assertTrue(holder.binding.errorText.isVisible)
            assertEquals(genericError, holder.binding.errorText.text)
            assertFalse(holder.binding.progress.isVisible)
            assertFalse(holder.binding.largeImage.isVisible)
        } finally {
            hang.countDown()
        }
    }

    /** Only decoding counts: a large image that is never drawn is not timed out. */
    @Test
    fun aLargeImageThatIsNotDrawnYetIsNotTimedOut() {
        val gate = NeighborPreloadGate(first)
        val decoder = UndecodableDecoder(8000, 6000)
        val timeout = 5_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder },
            largeImageDecodeTimeoutMillis = timeout
        ) { largeImageInfo() }.apply { replace(listOf(first)) }
        val holder = holderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(timeout * 3)

        assertEquals(0, decoder.decodeAttempts.get())
        assertFalse(holder.binding.errorText.isVisible)
    }

    /**
     * B5: ViewPager2 selects a page from a scroll callback, where changing the adapter logs an
     * IllegalStateException. The reload of a failed page waits for the next frame.
     */
    @Test
    fun aFailedPageIsReloadedAfterTheScrollCallback() {
        val gate = NeighborPreloadGate(first)
        var online = false
        val adapter = ImageViewerAdapter(activity, {}, gate) {
            if (!online) {
                throw IOException("offline")
            }
            CompletableDeferred<ImageInfo>().await()
        }.apply { replace(listOf(first, second)) }
        val recyclerView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
            this.adapter = adapter
        }
        activity.setContentView(recyclerView)
        recyclerView.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        )
        recyclerView.layout(0, 0, 400, 300)
        idle()
        val page = recyclerView.findViewHolderForAdapterPosition(0)
            as ImageViewerAdapter.ViewHolder
        assertTrue(page.binding.errorText.isVisible)

        online = true
        var changedInCallback = false
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                changedInCallback = changedInCallback || inScrollCallback
            }
        })
        recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                inScrollCallback = true
                adapter.reloadIfFailed(0)
                inScrollCallback = false
            }
        })
        ShadowLog.clear()
        // Part of a swipe, so the page stays laid out.
        recyclerView.scrollBy(50, 0)
        idle()

        assertFalse(changedInCallback)
        assertTrue(
            ShadowLog.getLogs().none { it.msg.orEmpty().contains("in a scroll callback") }
        )
        val reloaded = recyclerView.findViewHolderForAdapterPosition(0)
            as ImageViewerAdapter.ViewHolder
        assertFalse(reloaded.binding.errorText.isVisible)
    }

    private var inScrollCallback = false

    /** A large image decoder whose tiles are one color, and whose init can be held back. */
    private class ColorDecoder(
        private val color: Int,
        private val initGate: CountDownLatch? = null
    ) : ImageRegionDecoder {
        @Volatile
        private var ready = false
        val tiles = java.util.concurrent.atomic.AtomicInteger()
        val recycled = java.util.concurrent.atomic.AtomicBoolean()

        override fun init(context: Context, uri: Uri): Point {
            initGate?.await(30, TimeUnit.SECONDS)
            ready = true
            // Both like a 61 MP A7R V frame, so the view does not reset on a size change.
            return Point(9504, 6336)
        }

        override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap {
            tiles.incrementAndGet()
            return Bitmap.createBitmap(
                maxOf(1, sRect.width() / sampleSize), maxOf(1, sRect.height() / sampleSize),
                Bitmap.Config.ARGB_8888
            ).apply { eraseColor(color) }
        }

        override fun isReady(): Boolean = ready

        override fun recycle() {
            ready = false
            recycled.set(true)
        }
    }

    /**
     * B7: swiping fast through large images reuses a page's view while the decoder of its
     * previous image is still reading the file. That decoder must not end up in the view and
     * show the previous image on the new page.
     */
    @Test
    fun aDecoderOfThePreviousImageNeverShowsOnTheReboundPage() {
        val gate = NeighborPreloadGate(first)
        val previousInit = CountDownLatch(1)
        val previous = ColorDecoder(android.graphics.Color.RED, previousInit)
        val current = ColorDecoder(android.graphics.Color.GREEN)
        val adapter = ImageViewerAdapter(
            activity, {}, gate,
            newLargeImageDecoder = { path -> if (path === first) previous else current }
        ) {
            ImageInfo(
                datedAttributes, 9504, 6336, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL
            )
        }.apply { replace(listOf(first, second)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            idle()
            // Swiped on before the first image was read: the view is bound to the next one.
            gate.onPageSelected(second)
            adapter.onBindViewHolder(holder, 1)
            drawUntil(holder.binding.root) { current.tiles.get() > 0 }
            assertTrue(current.tiles.get() > 0)
            val currentTiles = current.tiles.get()

            // Now the read of the first image finishes.
            previousInit.countDown()
            drawUntil(holder.binding.root, timeoutMillis = 2_000) { previous.tiles.get() > 0 }
            idle()

            assertEquals(0, previous.tiles.get())
            assertTrue(previous.recycled.get())
            assertFalse(current.recycled.get())
            assertFalse(holder.binding.errorText.isVisible)
            assertTrue(current.tiles.get() >= currentTiles)
        } finally {
            previousInit.countDown()
        }
    }

    /** B7 as seen: the previous image's read finishes first, before the current one's. */
    @Test
    fun aDecoderOfThePreviousImageThatFinishesFirstIsNotShown() {
        val gate = NeighborPreloadGate(first)
        val previousInit = CountDownLatch(1)
        val currentInit = CountDownLatch(1)
        val previous = ColorDecoder(android.graphics.Color.RED, previousInit)
        val current = ColorDecoder(android.graphics.Color.GREEN, currentInit)
        val adapter = ImageViewerAdapter(
            activity, {}, gate,
            newLargeImageDecoder = { path -> if (path === first) previous else current }
        ) {
            ImageInfo(
                datedAttributes, 9504, 6336, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL
            )
        }.apply { replace(listOf(first, second)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            idle()
            gate.onPageSelected(second)
            adapter.onBindViewHolder(holder, 1)
            idle()

            previousInit.countDown()
            drawUntil(holder.binding.root, timeoutMillis = 2_000) { previous.tiles.get() > 0 }
            assertEquals(0, previous.tiles.get())
            assertTrue(holder.binding.progress.isVisible || !holder.binding.errorText.isVisible)

            currentInit.countDown()
            drawUntil(holder.binding.root) { current.tiles.get() > 0 }

            assertTrue(current.tiles.get() > 0)
            assertEquals(0, previous.tiles.get())
            assertTrue(previous.recycled.get())
            assertFalse(holder.binding.errorText.isVisible)
        } finally {
            previousInit.countDown()
            currentInit.countDown()
        }
    }

    /**
     * A selected page whose image info read hangs, e.g. a remote read that waits for the NFS RPC
     * timeout, shows the error page with a retry after the load timeout instead of a spinner that
     * stays.
     */
    @Test
    fun aSelectedPageThatKeepsLoadingShowsTheErrorPageAfterTheLoadTimeout() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
        ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        advance(showDelay * 2)
        assertTrue(holder.binding.progress.isVisible)
        assertFalse(holder.binding.errorText.isVisible)

        advance(timeout)

        assertTrue(holder.binding.errorText.isVisible)
        assertEquals(genericError, holder.binding.errorText.text)
        assertFalse(holder.binding.progress.isVisible)
    }

    /** A neighbor waits for the selected image, so its load timeout does not run meanwhile. */
    @Test
    fun aNeighborThatWaitsForTheSelectedImageIsNotTimedOut() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
        ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first, second)) }
        val neighbor = attachedHolderFor(adapter)

        adapter.onBindViewHolder(neighbor, 1)
        advance(timeout * 2)

        assertFalse(neighbor.binding.errorText.isVisible)
    }

    /** A horizontal RecyclerView with the adapter laid out, as ViewPager2 uses it. */
    private fun recyclerViewFor(adapter: ImageViewerAdapter, width: Int = 400): RecyclerView {
        val recyclerView = RecyclerView(activity).apply {
            layoutManager = LinearLayoutManager(activity, RecyclerView.HORIZONTAL, false)
            this.adapter = adapter
        }
        activity.setContentView(recyclerView)
        recyclerView.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY)
        )
        recyclerView.layout(0, 0, width, 300)
        idle()
        return recyclerView
    }

    /**
     * C1: a neighbor starts loading after the selected image, then is selected while its read
     * hangs. It gets the error page once it has stalled for the load timeout.
     */
    @Test
    fun aNeighborThatStartedLoadingAndIsThenSelectedShowsTheErrorPageAfterTheTimeout() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
        ) { path ->
            if (path === first) {
                imageInfo().also { gate.onPageLoaded(first) }
            } else {
                CompletableDeferred<ImageInfo>().await()
            }
        }.apply { replace(listOf(first, second)) }
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val current = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        val neighbor = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        // The neighbor is bound ahead, starts after the selected image, and its read hangs.
        adapter.onBindViewHolder(current, 0)
        adapter.onBindViewHolder(neighbor, 1)
        idle()
        advance(timeout / 3)
        assertFalse(neighbor.binding.errorText.isVisible)

        // Swiped to the neighbor while it loads.
        gate.onPageSelected(second)
        readPriority.onPageSelected(second)
        adapter.reloadIfFailed(1)
        idle()
        advance(timeout)

        assertTrue(neighbor.binding.errorText.isVisible)
    }

    /**
     * A holder whose neighbor page stalled is recycled and bound to another page. When that page
     * is selected right after its load started, it gets the full load timeout, not the error
     * page that the stall of the previous page had left pending.
     */
    @Test
    fun aStallOfThePreviousPageDoesNotTimeOutTheNextPageOfTheHolder() {
        val third = path("3.jpg")
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, swipeWindow = ViewerSwipeWindow(),
            loadTimeoutMillis = timeout
        ) { path ->
            if (path === first) {
                imageInfo().also { gate.onPageLoaded(first) }
            } else {
                CompletableDeferred<ImageInfo>().await()
            }
        }.apply { replace(listOf(first, second, third)) }
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val current = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        val neighbor = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        adapter.onBindViewHolder(current, 0)
        adapter.onBindViewHolder(neighbor, 1)
        idle()
        // The neighbor stalls while it is not selected.
        advance(timeout * 2)
        assertFalse(neighbor.binding.errorText.isVisible)

        // Its holder is recycled and bound to the next page, whose load starts.
        adapter.onViewRecycled(neighbor)
        adapter.onBindViewHolder(neighbor, 2)
        idle()
        gate.onPageSelected(third)
        readPriority.onPageSelected(third)
        adapter.reloadIfFailed(2)
        idle()

        assertFalse(neighbor.binding.errorText.isVisible)
        advance(timeout)
        assertTrue(neighbor.binding.errorText.isVisible)
    }

    /** Test 3: the timeout shows the error page, a late image replaces it, no second read. */
    @Test
    fun aLateImageAfterTheTimeoutReplacesTheErrorPageWithoutASecondRead() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val initGate = CountDownLatch(1)
        val decoder = ColorDecoder(Color.BLUE, initGate)
        var reads = 0
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder },
            readPriority = readPriority, loadTimeoutMillis = timeout
        ) {
            reads++
            largeImageInfo()
        }.apply { replace(listOf(first)) }
        val recyclerView = recyclerViewFor(adapter)
        val holder = recyclerView.findViewHolderForAdapterPosition(0)
            as ImageViewerAdapter.ViewHolder
        var reloads = 0
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                reloads++
            }
        })
        try {
            drawUntil(holder.binding.root) { holder.binding.largeImage.isVisible }
            advance(timeout)
            assertTrue(holder.binding.errorText.isVisible)

            // Tap on the error page while the load is still running.
            adapter.reloadIfFailed(0)
            idle()
            assertEquals(0, reloads)

            initGate.countDown()
            drawUntil(holder.binding.root) { !holder.binding.errorText.isVisible }

            assertFalse(holder.binding.errorText.isVisible)
            assertTrue(holder.binding.largeImage.isVisible)
            assertEquals(1, reads)
        } finally {
            initGate.countDown()
        }
    }

    /**
     * N-A: like the large image path, a Coil load (view=normal) that is still running counts as
     * active. A tap on the timeout error page does not throw it away and start it again, and the
     * image replaces the error page when it arrives.
     */
    @Test
    fun aTapOnTheTimeoutErrorPageDoesNotRestartACoilLoadThatIsStillRunning() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val release = CompletableDeferred<Unit>()
        val jpeg = TestJpegs.encode(TestJpegs.quadrants(64, 48))
        try {
            Coil.setImageLoader(
                ImageLoader.Builder(activity)
                    .components {
                        add(object : Interceptor {
                            override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                                release.await()
                                return chain.proceed(chain.request)
                            }
                        })
                        add(Fetcher.Factory<Pair<Path, BasicFileAttributes>> { _, options, _ ->
                            Fetcher {
                                SourceResult(
                                    coil.decode.ImageSource(Buffer().write(jpeg), activity),
                                    "image/jpeg", DataSource.NETWORK
                                )
                            }
                        })
                    }
                    .build()
            )
            var reads = 0
            val adapter = ImageViewerAdapter(
                activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
            ) {
                reads++
                ImageInfo(
                    datedAttributes, 100, 100, "image/jpeg".asMimeType(),
                    LargeImageOrientation.NORMAL
                )
            }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)
            var reloads = 0
            adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                    reloads++
                }
            })

            adapter.onBindViewHolder(holder, 0)
            idle()
            advance(timeout)
            assertTrue(holder.binding.errorText.isVisible)

            // Tap on the error page while Coil is still loading.
            adapter.reloadIfFailed(0)
            idle()
            assertEquals(0, reloads)

            release.complete(Unit)
            drawUntil(holder.binding.root) { !holder.binding.errorText.isVisible }

            assertFalse(holder.binding.errorText.isVisible)
            assertTrue(holder.binding.image.isVisible)
            assertEquals(1, reads)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /** N-B: without a preview, onReady() does not end the stall check of a large image. */
    @Test
    fun aLargeImageWithoutAPreviewStillShowsTheErrorPageWhenItStalls() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val hang = CountDownLatch(1)
        val decoder = UndecodableDecoder(8000, 6000, hang)
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder },
            readPriority = readPriority, loadTimeoutMillis = timeout,
            largeImageDecodeTimeoutMillis = 10 * timeout
        ) { largeImageInfo() }.apply { replace(listOf(first)) }
        val recyclerView = recyclerViewFor(adapter)
        val holder = recyclerView.findViewHolderForAdapterPosition(0)
            as ImageViewerAdapter.ViewHolder
        try {
            drawUntil(holder.binding.root) { decoder.decodeAttempts.get() > 0 }
            assertTrue(decoder.decodeAttempts.get() > 0)
            assertEquals(LoadPhase.LOADING, holder.load.phase)

            advance(timeout)

            assertTrue(holder.binding.errorText.isVisible)
        } finally {
            hang.countDown()
        }
    }

    private fun largeImageEventListener(
        holder: ImageViewerAdapter.ViewHolder
    ): SubsamplingScaleImageView.OnImageEventListener =
        SubsamplingScaleImageView::class.java
            .getDeclaredField("onImageEventListener")
            .apply { isAccessible = true }
            .get(holder.binding.largeImage) as SubsamplingScaleImageView.OnImageEventListener

    /**
     * N-B: the view calls onReady() not only for a preview but also once its base layer is ready,
     * e.g. before onImageLoaded() or when the view gets its size later. Without a preview nothing
     * of the image is known to be on screen, so onReady() must not end the stall check.
     */
    @Test
    fun onReadyWithoutAPreviewDoesNotEndTheStallCheckOfALargeImage() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val hang = CountDownLatch(1)
        val decoder = UndecodableDecoder(8000, 6000, hang)
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder },
            readPriority = readPriority, loadTimeoutMillis = timeout,
            largeImageDecodeTimeoutMillis = 10 * timeout
        ) { largeImageInfo() }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            idle()
            assertTrue(holder.binding.largeImage.isVisible)

            largeImageEventListener(holder).onReady()
            assertEquals(LoadPhase.LOADING, holder.load.phase)

            advance(timeout)

            assertTrue(holder.binding.errorText.isVisible)
        } finally {
            hang.countDown()
        }
    }

    private fun nfsFile(name: String): Path =
        Authority("192.0.2.1", 0, "/export", Authority.DEFAULT_UID, Authority.DEFAULT_GID)
            .createNfsRootPath().resolve(name)

    private fun coilLoaderHoldingFullImage(
        release: CompletableDeferred<Unit>,
        thumbnails: List<Pair<Path, Bitmap>> = emptyList()
    ): ImageLoader =
        ImageLoader.Builder(activity)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        release.await()
                        return chain.proceed(chain.request)
                    }
                })
                add(Fetcher.Factory<Pair<Path, BasicFileAttributes>> { _, _, _ ->
                    val jpeg = TestJpegs.encode(TestJpegs.quadrants(64, 48))
                    Fetcher {
                        SourceResult(
                            coil.decode.ImageSource(Buffer().write(jpeg), activity),
                            "image/jpeg", DataSource.NETWORK
                        )
                    }
                })
            }
            .build()
            .also { loader ->
                thumbnails.forEach { (path, bitmap) ->
                    loader.memoryCache!![ThumbnailPlaceholder.memoryCacheKey(path, datedAttributes)] =
                        MemoryCache.Value(bitmap)
                }
            }

    /**
     * R1 in the Coil path: the file list's thumbnail is the placeholder while the full image
     * loads. A stall must not cover it with the timeout error page.
     */
    @Test
    fun aCoilPageThatShowsTheCachedThumbnailIsNotCoveredByTheLoadTimeout() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val timeout = 15_000L
        try {
            Coil.setImageLoader(coilLoaderHoldingFullImage(release, listOf(first to thumbnail)))
            val adapter = ImageViewerAdapter(
                activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
            ) {
                ImageInfo(
                    datedAttributes, 100, 100, "image/jpeg".asMimeType(),
                    LargeImageOrientation.NORMAL
                )
            }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()
            assertEquals(LoadPhase.PREVIEW, holder.load.phase)

            advance(timeout * 3)

            assertFalse(holder.binding.errorText.isVisible)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * Regression for 2.1.16-rc3, thumb preview: a page that is bound outside the window, e.g. by
     * RecyclerView's prefetch, starts no network read, but still shows the file list's cached
     * thumbnail. The swipe window must not hide the preview.
     */
    @Test
    fun aPageBoundOutsideTheWindowStillShowsTheCachedThumbnail() {
        val fourth = path("4.jpg")
        val pages = listOf(first, second, path("3.jpg"), fourth)
        val gate = NeighborPreloadGate(first)
        val window = ViewerSwipeWindow().apply {
            setPages(pages)
            onPageSelected(0)
        }
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val reads = java.util.concurrent.CopyOnWriteArrayList<Path>()
        try {
            Coil.setImageLoader(coilLoaderHoldingFullImage(release, listOf(fourth to thumbnail)))
            val adapter = ImageViewerAdapter(
                activity, {}, gate, swipeWindow = window
            ) { path ->
                reads.add(path)
                release.await()
                ImageInfo(
                    datedAttributes, 100, 100, "image/jpeg".asMimeType(),
                    LargeImageOrientation.NORMAL
                )
            }.apply { replace(pages) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 3)
            idle()

            assertTrue("no network read outside the window", fourth !in reads)
            assertEquals(LoadPhase.PREVIEW, holder.load.phase)
            assertTrue(holder.binding.image.isVisible)
            assertSame(thumbnail, (holder.binding.image.drawable as BitmapDrawable).bitmap)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * R1 in the large image path: the view gets the file list's thumbnail as its preview. While
     * the base layer loads, a stall must not cover the preview.
     */
    @Test
    fun aLargeImagePageThatShowsTheThumbnailPreviewIsNotCoveredByTheLoadTimeout() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val initGate = CountDownLatch(1)
        val decoder = ColorDecoder(Color.BLUE, initGate)
        val timeout = 15_000L
        try {
            Coil.setImageLoader(coilLoaderHoldingFullImage(release, listOf(first to thumbnail)))
            val adapter = ImageViewerAdapter(
                activity, {}, gate, newLargeImageDecoder = { decoder },
                readPriority = readPriority, loadTimeoutMillis = timeout
            ) { largeImageInfo() }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()
            assertTrue(holder.binding.largeImage.isVisible)
            assertEquals(LoadPhase.PREVIEW, holder.load.phase)

            advance(timeout * 3)

            assertFalse(holder.binding.errorText.isVisible)
        } finally {
            initGate.countDown()
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * The holders of a path are found by path equality. The viewer list can be replaced with
     * equal path instances, e.g. after a delete, and a neighbor that stalled and is then selected
     * still gets the error page (C1).
     */
    @Test
    fun aStalledNeighborIsFoundByPathEqualityWhenItIsSelected() {
        val neighbor = nfsFile("2.jpg")
        val neighborAgain = nfsFile("2.jpg")
        assertEquals(neighbor, neighborAgain)
        assertFalse(neighbor === neighborAgain)
        val current = nfsFile("1.jpg")
        val gate = NeighborPreloadGate(current)
        val readPriority = ViewerReadPriority().apply { onPageSelected(current) }
        val timeout = 15_000L
        // The neighbor's info read hangs and is not given up on before it is selected. Giving up
        // is the preload info timeout (#291), which has tests of its own.
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout,
            preloadInfoTimeoutMillis = timeout * 10
        ) { path ->
            if (path == current) {
                imageInfo().also { gate.onPageLoaded(current) }
            } else {
                CompletableDeferred<ImageInfo>().await()
            }
        }.apply { replace(listOf(current, neighbor)) }
        val parent = FrameLayout(activity)
        activity.setContentView(parent)
        val currentHolder = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        val neighborHolder = adapter.onCreateViewHolder(parent, 0).also { parent.addView(it.itemView) }
        adapter.onBindViewHolder(currentHolder, 0)
        adapter.onBindViewHolder(neighborHolder, 1)
        idle()
        advance(timeout + 1000)
        assertFalse(neighborHolder.binding.errorText.isVisible)

        // The list is replaced with equal instances, and the user swipes to the neighbor.
        adapter.replace(listOf(nfsFile("1.jpg"), neighborAgain))
        gate.onPageSelected(neighborAgain)
        readPriority.onPageSelected(neighborAgain)
        adapter.reloadIfFailed(1)
        idle()

        assertTrue(neighborHolder.binding.errorText.isVisible)
    }

    /** R2: a load that keeps reading bytes is not stalled, however long it takes. */
    @Test
    fun aLoadThatKeepsReadingIsNotTimedOut() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        lateinit var adapter: ImageViewerAdapter
        adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
        ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first)) }
        val recyclerView = recyclerViewFor(adapter)
        val holder = recyclerView.findViewHolderForAdapterPosition(0)
            as ImageViewerAdapter.ViewHolder

        repeat(4) {
            advance(timeout * 2 / 3)
            holder.timing!!.addRead(0, 1024)
        }

        assertFalse(holder.binding.errorText.isVisible)
    }

    /** Test 2 / R1: a page that already shows a preview is not covered by the timeout. */
    @Test
    fun aPageThatShowsAPreviewIsNotCoveredByTheLoadTimeout() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val timeout = 15_000L
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, loadTimeoutMillis = timeout
        ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)

        adapter.onBindViewHolder(holder, 0)
        idle()
        holder.load.phase = LoadPhase.PREVIEW
        advance(timeout * 3)

        assertFalse(holder.binding.errorText.isVisible)
    }

    /**
     * A Coil image loader whose memory cache holds [thumbnails] of the file list, and whose
     * requests for the full image wait at [release].
     */
    private fun imageLoaderWithThumbnails(
        release: CompletableDeferred<Unit>,
        vararg thumbnails: Pair<Path, Bitmap>
    ): ImageLoader =
        ImageLoader.Builder(activity)
            .components {
                add(object : Interceptor {
                    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
                        release.await()
                        return chain.proceed(chain.request)
                    }
                })
                add(Fetcher.Factory<Pair<Path, BasicFileAttributes>> { _, _, _ ->
                    val jpeg = TestJpegs.encode(TestJpegs.quadrants(64, 48))
                    Fetcher {
                        SourceResult(
                            coil.decode.ImageSource(Buffer().write(jpeg), activity),
                            "image/jpeg", DataSource.NETWORK
                        )
                    }
                })
            }
            .build()
            .also { loader ->
                thumbnails.forEach { (path, bitmap) ->
                    loader.memoryCache!![ThumbnailPlaceholder.memoryCacheKey(path, datedAttributes)] =
                        coil.memory.MemoryCache.Value(bitmap)
                }
            }

    private fun shownBitmap(holder: ImageViewerAdapter.ViewHolder): Bitmap? =
        (holder.binding.image.drawable as? BitmapDrawable)?.bitmap

    /**
     * Regression: the thumbnail preview came later than in 2.1.13. The page waited for its image
     * info, which on a remote share waits for a viewer read turn, before Coil could show the
     * thumbnail as its placeholder. The cached thumbnail is now shown from the bind on, while the
     * image info is still being read.
     */
    @Test
    fun theCachedThumbnailIsShownWhileTheImageInfoIsStillRead() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release, first to thumbnail))
            val adapter = ImageViewerAdapter(
                activity, {}, gate, readPriority = readPriority
            ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()

            assertTrue(holder.binding.image.isVisible)
            assertSame(thumbnail, shownBitmap(holder))
            assertEquals(LoadPhase.PREVIEW, holder.load.phase)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    @Test
    fun aPageWithoutACachedThumbnailStaysBlackWhileTheImageInfoIsRead() {
        val gate = NeighborPreloadGate(first)
        val release = CompletableDeferred<Unit>()
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release))
            val adapter = ImageViewerAdapter(activity, {}, gate) {
                CompletableDeferred<ImageInfo>().await()
            }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()

            assertFalse(holder.binding.image.isVisible)
            assertEquals(LoadPhase.LOADING, holder.load.phase)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /** A holder reused for another image never keeps the thumbnail of the previous one. */
    @Test
    fun aReboundHolderDoesNotKeepTheThumbnailOfThePreviousImage() {
        val gate = NeighborPreloadGate(first)
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release, first to thumbnail))
            val adapter = ImageViewerAdapter(activity, {}, gate) {
                CompletableDeferred<ImageInfo>().await()
            }.apply { replace(listOf(first, second)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()
            assertSame(thumbnail, shownBitmap(holder))

            gate.onPageSelected(second)
            adapter.onBindViewHolder(holder, 1)
            idle()

            assertFalse(holder.binding.image.isVisible)
            assertEquals(null, shownBitmap(holder))
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * The normal view keeps the early thumbnail when Coil starts its request, also if the
     * attributes read now give another key than the one the file list stored the thumbnail under.
     */
    @Test
    fun coilKeepsTheEarlyThumbnailWhenItStartsWithOtherAttributes() {
        val gate = NeighborPreloadGate(first)
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val laterAttributes = Proxy.newProxyInstance(
            BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "lastModifiedTime" -> FileTime.fromMillis(5_000)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BasicFileAttributes
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release, first to thumbnail))
            val adapter = ImageViewerAdapter(activity, {}, gate) {
                ImageInfo(
                    laterAttributes, 100, 100, "image/jpeg".asMimeType(),
                    LargeImageOrientation.NORMAL
                )
            }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()
            advance(100)

            assertTrue(holder.binding.image.isVisible)
            assertSame(thumbnail, shownBitmap(holder))
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * The thumbnail is not in Coil's memory cache any more, but the file list stored it on disk.
     * The page shows it instead of the spinner while its image info is still read.
     */
    @Test
    fun theStoredThumbnailIsShownWhenTheMemoryCacheHasNone() {
        val page = nfsFile("1.jpg")
        val gate = NeighborPreloadGate(page)
        val readPriority = ViewerReadPriority().apply { onPageSelected(page) }
        val release = CompletableDeferred<Unit>()
        val thumbnail = Bitmap.createBitmap(32, 24, Bitmap.Config.ARGB_8888)
        val asked = java.util.concurrent.CopyOnWriteArrayList<Path>()
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release))
            val adapter = ImageViewerAdapter(
                activity, {}, gate, readPriority = readPriority, swipeWindow = ViewerSwipeWindow(),
                storedThumbnails = object : StoredThumbnails {
                    override fun mayHave(path: Path) = true

                    override fun read(context: android.content.Context, path: Path) =
                        ThumbnailPlaceholder.CachedThumbnail(
                            coil.memory.MemoryCache.Key("$path:1"), thumbnail, 1
                        ).also { asked.add(path) }
                }
            ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(page)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            val deadline = System.currentTimeMillis() + 5_000
            while (shownBitmap(holder) == null && System.currentTimeMillis() < deadline) {
                idle()
                Thread.sleep(10)
            }

            assertEquals(listOf(page), asked)
            assertTrue(holder.binding.image.isVisible)
            assertSame(thumbnail, shownBitmap(holder))
            assertEquals(LoadPhase.PREVIEW, holder.load.phase)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /** A local file has no stored thumbnail: the disk cache only keeps remote ones. */
    @Test
    fun aLocalPageDoesNotLookForAStoredThumbnail() {
        val gate = NeighborPreloadGate(first)
        val release = CompletableDeferred<Unit>()
        try {
            Coil.setImageLoader(imageLoaderWithThumbnails(release))
            val adapter = ImageViewerAdapter(
                activity, {}, gate,
                storedThumbnails = object : StoredThumbnails {
                    override fun mayHave(path: Path) = throw AssertionError("disk cache asked")

                    override fun read(context: android.content.Context, path: Path) =
                        throw AssertionError("disk cache read")
                }
            ) { CompletableDeferred<ImageInfo>().await() }.apply { replace(listOf(first)) }
            val holder = attachedHolderFor(adapter)

            adapter.onBindViewHolder(holder, 0)
            idle()

            assertFalse(holder.binding.image.isVisible)
        } finally {
            release.complete(Unit)
            Coil.reset()
        }
    }

    /**
     * A large JPEG whose file list thumbnail is not cached shows the thumbnail embedded in its
     * EXIF data while its base layer loads, instead of a bare spinner.
     */
    @Test
    fun aLargeImageWithoutACachedThumbnailShowsItsExifThumbnailAsThePreview() {
        val gate = NeighborPreloadGate(first)
        val hang = CountDownLatch(1)
        val decoder = UndecodableDecoder(8000, 6000, hang)
        val exifThumbnail = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888)
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder }
        ) {
            ImageInfo(
                datedAttributes, 8000, 6000, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL, exifThumbnail = exifThumbnail,
                exifThumbnailState = "160x120"
            )
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            idle()

            assertEquals(LoadPhase.PREVIEW, holder.load.phase)
            assertTrue(holder.binding.largeImage.isVisible)
        } finally {
            hang.countDown()
        }
    }

    @Test
    fun aLargeImageWithoutAnyThumbnailStaysLoading() {
        val gate = NeighborPreloadGate(first)
        val hang = CountDownLatch(1)
        val decoder = UndecodableDecoder(8000, 6000, hang)
        val adapter = ImageViewerAdapter(
            activity, {}, gate, newLargeImageDecoder = { decoder }
        ) {
            ImageInfo(
                datedAttributes, 8000, 6000, "image/jpeg".asMimeType(),
                LargeImageOrientation.NORMAL, exifThumbnailState = "absent"
            )
        }.apply { replace(listOf(first)) }
        val holder = attachedHolderFor(adapter)
        try {
            adapter.onBindViewHolder(holder, 0)
            idle()

            assertEquals(LoadPhase.LOADING, holder.load.phase)
        } finally {
            hang.countDown()
        }
    }
}
