/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java8.nio.file.Path
import me.zhanghai.android.files.filelist.FolderPreviewCacheKey
import me.zhanghai.android.files.filelist.FolderPreviewLoader
import me.zhanghai.android.files.filelist.FolderPreviewSummary
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.PathChangeListener
import me.zhanghai.android.files.provider.common.PathChangeNotifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Whoever changes paths (a finished file job, the local watch service) drops the folder previews
 * of those paths and of their parent folders, on the calling thread, and counts it in
 * [me.zhanghai.android.files.filelist.FolderPreviewCache.invalidations].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PreviewCacheInvalidationTest {
    private lateinit var harness: FileJobTestHarness

    @Before
    fun setUp() {
        harness = FileJobTestHarness()
        FolderPreviewLoader.sharedCache.clear()
    }

    @After
    fun tearDown() {
        FolderPreviewLoader.sharedCache.clear()
    }

    private fun cachedFolder(path: Path): FolderPreviewCacheKey {
        val key = FolderPreviewCacheKey.of(path, 1L)
        FolderPreviewLoader.sharedCache.put(
            key, FolderPreviewSummary(null as Path?, null, fileCount = 1, subfolderCount = 0)
        )
        assertNotNull(FolderPreviewLoader.sharedCache.get(key))
        return key
    }

    private class PathsJob(private val paths: List<Path>) : FileJob() {
        override fun run() = Unit

        override fun previewCachePathsToInvalidate(): Collection<Path> = paths
    }

    @Test
    fun aFinishedJobDropsThePreviewsOfItsPaths() {
        val fs = harness.newFileSystem()
        fs.directory("/a")
        val key = cachedFolder(fs.path("/a"))
        val before = FolderPreviewLoader.sharedCache.invalidations.value

        harness.run(PathsJob(listOf(fs.path("/a/f.txt"))))

        assertNull(FolderPreviewLoader.sharedCache.get(key))
        assertEquals(before + 1, FolderPreviewLoader.sharedCache.invalidations.value)
    }

    @Test
    fun aJobWithoutPathsLeavesTheCacheAlone() {
        val fs = harness.newFileSystem()
        fs.directory("/a")
        val key = cachedFolder(fs.path("/a"))
        val before = FolderPreviewLoader.sharedCache.invalidations.value

        harness.run(PathsJob(emptyList()))

        assertNotNull(FolderPreviewLoader.sharedCache.get(key))
        assertEquals(before, FolderPreviewLoader.sharedCache.invalidations.value)
    }

    @Test
    fun aWatchEventDropsThePreviewsOfItsPath() {
        val fs = harness.newFileSystem()
        fs.directory("/a")
        val key = cachedFolder(fs.path("/a"))
        val before = FolderPreviewLoader.sharedCache.invalidations.value

        LocalWatchService.onEntryCreated(fs.path("/a/f.txt"))

        assertNull(FolderPreviewLoader.sharedCache.get(key))
        assertEquals(before + 1, FolderPreviewLoader.sharedCache.invalidations.value)
    }

    @Test
    fun aThrowingListenerDoesNotSkipTheJobCleanup() {
        val fs = harness.newFileSystem()
        val throwing = PathChangeListener { throw IllegalStateException("listener failed") }
        PathChangeNotifier.addListener(throwing)
        try {
            val job = CleanupJob(listOf(fs.path("/a/f.txt")))

            harness.run(job)

            assertTrue(job.finished)
            assertTrue(FileJobProgress.current().none { it.id == job.id })
        } finally {
            PathChangeNotifier.removeListener(throwing)
        }
    }

    private class CleanupJob(private val paths: List<Path>) : FileJob() {
        var finished = false

        override fun run() {
            FileJobProgress.upsert(id, "test", null, 1, 0, false, false)
        }

        override fun previewCachePathsToInvalidate(): Collection<Path> = paths

        override fun onFinished() {
            finished = true
        }
    }
}
