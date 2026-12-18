/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.trash.JvmTestFileSystem
import me.zhanghai.android.files.trash.TrashLocations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPreviewLoaderTest {
    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun fakePath(uriString: String, pathString: String = uriString): Path {
        lateinit var proxy: Path
        proxy = Proxy.newProxyInstance(
            Path::class.java.classLoader,
            arrayOf(Path::class.java)
        ) { _, method, args ->
            when (method.name) {
                "toUri" -> URI.create(uriString)
                "toString" -> pathString
                "hashCode" -> uriString.hashCode()
                "equals" -> args?.firstOrNull()?.toString() == pathString
                else -> throw UnsupportedOperationException(method.name)
            }
        } as Path
        return proxy
    }

    @Test
    fun cacheHitAndLastModifiedInvalidation() = runBlocking {
        val scans = AtomicInteger(0)
        val cache = FolderPreviewCache(maxEntries = 16)
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = { FolderPreviewSummary(null, null, scans.incrementAndGet(), 0, false) },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///storage/emulated/0/Pictures")

        val first = loader.load(path, lastModifiedMillis = 1000L, isRemotePath = false, isFtpPath = false)
        val second = loader.load(path, lastModifiedMillis = 1000L, isRemotePath = false, isFtpPath = false)
        assertEquals(1, scans.get())
        assertEquals(first, second)
        assertEquals(first, loader.peekCached(path, 1000L))

        val third = loader.load(path, lastModifiedMillis = 2000L, isRemotePath = false, isFtpPath = false)
        assertEquals(2, scans.get())
        assertEquals(2, third?.fileCount)
    }

    @Test
    fun cacheDistinguishesDifferentHostsAndExpiresAfterTtl() {
        val clock = AtomicLong(1_000L)
        val cache = FolderPreviewCache(
            maxEntries = 8,
            ttlMillis = 60_000L,
            clockMillis = clock::get
        )
        val hostA = fakePath("smb://host-a/share/photos", "/share/photos")
        val hostB = fakePath("smb://host-b/share/photos", "/share/photos")
        val sumA = FolderPreviewSummary(null, null, 10, 1, false)
        val sumB = FolderPreviewSummary(null, null, 20, 2, false)

        cache.put(FolderPreviewCacheKey.of(hostA, 500L), sumA)
        cache.put(FolderPreviewCacheKey.of(hostB, 500L), sumB)
        assertEquals(10, cache.get(FolderPreviewCacheKey.of(hostA, 500L))?.fileCount)
        assertEquals(20, cache.get(FolderPreviewCacheKey.of(hostB, 500L))?.fileCount)

        clock.addAndGet(60_000L)
        assertNull(cache.get(FolderPreviewCacheKey.of(hostA, 500L)))
        assertNull(cache.get(FolderPreviewCacheKey.of(hostB, 500L)))
    }

    @Test
    fun cacheEvictsOldestEntriesAndInvalidatesByPath() {
        val cache = FolderPreviewCache(maxEntries = 2)
        val p1 = fakePath("file:///a")
        val p2 = fakePath("file:///b")
        val p3 = fakePath("file:///c")
        val s = FolderPreviewSummary(null, null, 1, 0, false)

        cache.put(FolderPreviewCacheKey.of(p1, 1L), s)
        cache.put(FolderPreviewCacheKey.of(p2, 1L), s)
        cache.put(FolderPreviewCacheKey.of(p3, 1L), s)
        assertNull(cache.get(FolderPreviewCacheKey.of(p1, 1L)))
        assertNotNull(cache.get(FolderPreviewCacheKey.of(p2, 1L)))
        assertNotNull(cache.get(FolderPreviewCacheKey.of(p3, 1L)))

        cache.invalidate(p2)
        assertNull(cache.get(FolderPreviewCacheKey.of(p2, 1L)))
        assertEquals(1, cache.size())
    }

    @Test
    fun limitsConcurrentScans() = runBlocking {
        val active = AtomicInteger(0)
        val peak = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                val now = active.incrementAndGet()
                peak.accumulateAndGet(now, ::maxOf)
                delay(30)
                active.decrementAndGet()
                FolderPreviewSummary(null, null, 1, 0, false)
            },
            ioDispatcher = Dispatchers.Default,
            maxConcurrency = 2,
            readRemoteFilesForThumbnail = { true }
        )

        val jobs = (1..6).map { idx ->
            async { loader.load(fakePath("file:///dir/$idx"), 100L, isRemotePath = false, isFtpPath = false) }
        }
        jobs.awaitAll()
        assertTrue("Peak concurrency was ${peak.get()}, expected <= 2", peak.get() <= 2)
    }

    @Test
    fun respectsRemoteThumbnailSetting() = runBlocking {
        val scans = AtomicInteger(0)
        var allowRemote = false
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                scans.incrementAndGet()
                FolderPreviewSummary(null, null, 3, 1, false)
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { allowRemote }
        )
        val path = fakePath("smb://server/share/photos")

        assertNull(loader.load(path, 100L, isRemotePath = true, isFtpPath = false))
        assertEquals(0, scans.get())

        allowRemote = true
        val result = loader.load(path, 100L, isRemotePath = true, isFtpPath = false)
        assertNotNull(result)
        assertEquals(1, scans.get())
    }

    @Test
    fun errorsFallBackSilentlyToNullWithoutCachingFailure() = runBlocking {
        val scans = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                if (scans.incrementAndGet() == 1) {
                    throw IOException("Access denied")
                }
                FolderPreviewSummary(null, null, 2, 0, false)
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///protected")

        assertNull(loader.load(path, 500L, isRemotePath = false, isFtpPath = false))
        assertNull(loader.peekCached(path, 500L))
        assertEquals(2, loader.load(path, 500L, isRemotePath = false, isFtpPath = false)?.fileCount)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsRethrown() = runBlocking {
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = { throw CancellationException("cancelled") },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        loader.load(fakePath("file:///cancel"), 100L, isRemotePath = false, isFtpPath = false)
        Unit
    }

    @Test
    fun ftpScanFinishesCleanlyAndCachesWhenCallerCancelled() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val finishGate = CompletableDeferred<Unit>()
        val completed = AtomicBoolean(false)
        val cache = FolderPreviewCache()
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = {
                started.complete(Unit)
                finishGate.await()
                completed.set(true)
                FolderPreviewSummary(null, null, 7, 2, false)
            },
            ioDispatcher = Dispatchers.Default,
            readRemoteFilesForThumbnail = { true }
        )
        val ftpPath = fakePath("ftp://example/photos")

        val job = launch {
            loader.load(ftpPath, 100L, isRemotePath = true, isFtpPath = true)
        }
        started.await()
        job.cancel()
        finishGate.complete(Unit)
        job.join()

        assertTrue(job.isCancelled)
        assertTrue(completed.get())
        assertEquals(7, loader.peekCached(ftpPath, 100L)?.fileCount)
    }

    @Test
    fun defaultScannerCountsSingleLevelAndTruncates() = runBlocking {
        val root = File.createTempFile("mf-folder-preview", "").apply {
            delete()
            mkdirs()
        }
        try {
            File(root, ".hidden.jpg").writeBytes(byteArrayOf(1))
            File(root, "cover.jpg").writeBytes(byteArrayOf(1))
            File(root, "photo1.png").writeBytes(byteArrayOf(1))
            val sub = File(root, "sub").apply { mkdirs() }
            File(sub, "nested.jpg").writeBytes(byteArrayOf(1))

            val fs = JvmTestFileSystem(root)
            val dirPath = fs.path("/")
            val scanner = DefaultFolderPreviewScanner(maxEntries = 100)
            val summary = scanner.scan(dirPath)!!
            assertEquals("cover.jpg", summary.previewPath?.name)
            assertEquals(listOf("cover.jpg", "photo1.png"), summary.previewCandidates.map { it.first.name })
            assertNotNull(summary.previewAttributes)
            assertEquals(2, summary.fileCount)
            assertEquals(1, summary.subfolderCount)
            assertEquals(false, summary.truncated)

            val capped = DefaultFolderPreviewScanner(maxEntries = 2).scan(dirPath)!!
            assertEquals(true, capped.truncated)
            assertEquals(2, capped.fileCount + capped.subfolderCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defaultScannerSuppressesPreviewForNoMediaAndSkipsTrash() = runBlocking {
        val root = File.createTempFile("mf-folder-nomedia", "").apply {
            delete()
            mkdirs()
        }
        try {
            val noMediaDir = File(root, "private").apply { mkdirs() }
            File(noMediaDir, ".nomedia").writeBytes(byteArrayOf())
            File(noMediaDir, "cover.jpg").writeBytes(byteArrayOf(1))
            val trashDir = File(root, TrashLocations.DIRECTORY_NAME).apply { mkdirs() }
            File(trashDir, "cover.jpg").writeBytes(byteArrayOf(1))

            val fs = JvmTestFileSystem(root)
            val scanner = DefaultFolderPreviewScanner()

            val noMediaSummary = scanner.scan(fs.path("/private"))!!
            assertTrue(noMediaSummary.previewCandidates.isEmpty())
            assertEquals(1, noMediaSummary.fileCount)

            assertNull(scanner.scan(fs.path("/${TrashLocations.DIRECTORY_NAME}")))
        } finally {
            root.deleteRecursively()
        }
    }
}
