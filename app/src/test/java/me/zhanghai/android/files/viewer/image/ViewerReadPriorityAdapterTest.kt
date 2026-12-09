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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The viewer's read turns on a remote share, seen from the adapter: the image info of the page
 * the user looks at is not read behind pages the user has swiped past.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ViewerReadPriorityAdapterTest {
    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()

    private val attributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BasicFileAttributes

    private fun nfsFile(name: String): Path =
        Authority("192.0.2.1", 0, "/export", Authority.DEFAULT_UID, Authority.DEFAULT_GID)
            .createNfsRootPath().resolve(name)

    private val first = nfsFile("1.jpg")
    private val second = nfsFile("2.jpg")
    private val third = nfsFile("3.jpg")

    /** The reads that a simulated read looked up with [ViewerSwipeWindow.readFor]. */
    private val readerLookups: MutableSet<ViewerSwipeWindow.Read> = ConcurrentHashMap.newKeySet()

    private val imageInfo =
        ImageInfo(attributes, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun holderFor(adapter: ImageViewerAdapter): ImageViewerAdapter.ViewHolder =
        adapter.onCreateViewHolder(FrameLayout(activity), 0)

    /**
     * A page the user swiped past is still reading (a blocking NFS read does not stop when its
     * coroutine is cancelled). The selected page's image info waits for that read, and gets the
     * next turn before a page swiped past earlier that is also waiting.
     */
    @Test(timeout = 20_000)
    fun theSelectedPagesImageInfoReadsBeforeAWaitingPageSwipedPast() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        // The page swiped past holds the turn with a read that is still running.
        val release = mapOf(
            first to CompletableDeferred<Unit>(),
            second to CompletableDeferred<Unit>(),
            third to CompletableDeferred<Unit>()
        )
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority
        ) { path ->
            reads.add(path)
            release.getValue(path).await()
            imageInfo
        }.apply { replace(listOf(first, second, third)) }
        val firstHolder = holderFor(adapter)
        val secondHolder = holderFor(adapter)
        val thirdHolder = holderFor(adapter)

        // The first image is selected and its read is running, holding its turn.
        adapter.onBindViewHolder(firstHolder, 0)
        awaitReads(reads, 1)

        // Swiped on to the second image before the first was read. The first page keeps reading.
        gate.onPageSelected(second)
        readPriority.onPageSelected(second)
        adapter.onBindViewHolder(secondHolder, 1)
        idle()
        assertEquals(1, readPriority.waitingCount)

        // Swiped on to the third image. Both pages swiped past are ahead of it in the queue.
        gate.onPageSelected(third)
        readPriority.onPageSelected(third)
        adapter.onBindViewHolder(thirdHolder, 2)
        idle()
        assertEquals(2, readPriority.waitingCount)
        assertEquals(listOf<Path>(first), reads.toList())

        release.getValue(first).complete(Unit)
        awaitReads(reads, 2)

        // The selected image got the turn before the second image, which waited longer.
        assertEquals(listOf<Path>(first, third), reads.toList())

        release.getValue(third).complete(Unit)
        awaitReads(reads, 3)
        assertEquals(listOf<Path>(first, third, second), reads.toList())
        release.getValue(second).complete(Unit)
    }

    /**
     * Waits until the simulated read of [holder] runs with the [ViewerSwipeWindow.Read] of the
     * holder's bind, which a yield cancels. The simulated read adds its path to `reads` on the
     * main thread and looks its read up later on the IO thread, so [awaitReads] alone does not
     * say that the lookup has happened.
     */
    private fun awaitReaderBound(holder: ImageViewerAdapter.ViewHolder) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            idle()
            val bound = holder.read
            if (bound != null && bound in readerLookups) {
                return
            }
            Thread.sleep(10)
        }
        throw AssertionError("The simulated read did not look up the read of its bind")
    }

    private fun awaitReads(reads: List<Path>, count: Int) {
        val deadline = System.currentTimeMillis() + 5_000
        while (reads.size < count && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(10)
        }
        assertEquals(count, reads.size)
    }

    /**
     * Swiping on quickly: the page that was selected a moment ago is still reading, and the page
     * the user swiped to now waits behind it only until that read ends.
     */
    @Test(timeout = 20_000)
    fun theImageInfoOfTheNewSelectionWaitsOnlyForTheRunningRead() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val releaseFirst = CompletableDeferred<Unit>()
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority
        ) { path ->
            reads.add(path)
            if (path == first) {
                releaseFirst.await()
            }
            imageInfo
        }.apply { replace(listOf(first, second)) }
        val firstHolder = holderFor(adapter)
        val secondHolder = holderFor(adapter)

        adapter.onBindViewHolder(firstHolder, 0)
        awaitReads(reads, 1)

        // The first page stays bound, e.g. in RecyclerView's view cache, and keeps reading.
        gate.onPageSelected(second)
        readPriority.onPageSelected(second)
        adapter.onBindViewHolder(secondHolder, 1)
        idle()
        // The first page still holds its turn: the new selection waits.
        assertFalse(reads.contains(second))

        releaseFirst.complete(Unit)
        // The read of the first page runs on the IO dispatcher.
        val deadline = System.currentTimeMillis() + 5_000
        while (!reads.contains(second) && System.currentTimeMillis() < deadline) {
            idle()
            Thread.sleep(10)
        }

        assertTrue(reads.contains(second))
    }

    /**
     * Swiped on while the page before is still reading a large file. A blocking NFS read only
     * ends when its stream is closed. The page the user looks at now must not wait for all of
     * that read: the neighbor gives its turn up and loads again after the selected page.
     */
    @Test(timeout = 20_000)
    fun aNeighborThatIsStillReadingGivesItsTurnToTheNewSelection() {
        val gate = NeighborPreloadGate(first)
        val readPriority = ViewerReadPriority().apply { onPageSelected(first) }
        val swipeWindow = ViewerSwipeWindow()
        val releaseFirst = CompletableDeferred<Unit>()
        val reads = CopyOnWriteArrayList<Path>()
        val adapter = ImageViewerAdapter(
            activity, {}, gate, readPriority = readPriority, swipeWindow = swipeWindow
        ) { path ->
            reads.add(path)
            withContext(Dispatchers.IO) {
                // Like a read blocked on the share: cancelling the coroutine does not end it,
                // closing the stream of its read does.
                val read = swipeWindow.readFor(path)
                readerLookups += read
                while (path == first && !releaseFirst.isCompleted && !read.isCancelled) {
                    Thread.sleep(5)
                }
                read.checkCancelled()
            }
            imageInfo
        }.apply { replace(listOf(first, second, third)) }
        val firstHolder = holderFor(adapter)
        val secondHolder = holderFor(adapter)
        adapter.onBindViewHolder(firstHolder, 0)
        adapter.onPageSelected(0)
        awaitReads(reads, 1)
        // The read of the first page has to hold the read of its bind before the swipe. The
        // yield of the swipe cancels that read; a lookup after the yield finds the read of the
        // restarted load instead, which is not cancelled, and the first page keeps its turn.
        awaitReaderBound(firstHolder)

        // Swiped to the second image. The first stays in the window, as its neighbor.
        gate.onPageSelected(second)
        readPriority.onPageSelected(second)
        adapter.onPageSelected(1)
        adapter.onBindViewHolder(secondHolder, 1)

        // The second image reads without the first one's read having ended by itself.
        awaitReads(reads, 2)
        assertEquals(listOf<Path>(first, second), reads.toList())
        assertFalse(releaseFirst.isCompleted)
        releaseFirst.complete(Unit)
    }

    @Test
    fun aHolderHasReadItsWholeFileOnceItsLoadReadAsManyBytesAsTheFileHas() {
        val sized = Proxy.newProxyInstance(
            BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            if (method.name == "size") 1000L else throw UnsupportedOperationException(method.name)
        } as BasicFileAttributes
        val adapter = ImageViewerAdapter(activity, {}, NeighborPreloadGate(first)) { imageInfo }
        val holder = holderFor(adapter)
        assertFalse(holder.hasReadWholeFile)
        val timing = ViewerLoadTiming({ "1.jpg" }, { "nfs" }, preload = true, enabled = false)
        holder.timing = timing
        // No image info yet: the size of the file is not known.
        timing.addRead(1_000_000, 1000)
        assertFalse(holder.hasReadWholeFile)

        timing.imageInfo = ImageInfo(
            sized, 100, 100, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL
        )
        assertTrue(holder.hasReadWholeFile)

        val partly = ViewerLoadTiming({ "1.jpg" }, { "nfs" }, preload = true, enabled = false)
        partly.imageInfo = timing.imageInfo
        partly.addRead(1_000_000, 999)
        holder.timing = partly
        assertFalse(holder.hasReadWholeFile)
    }
}
