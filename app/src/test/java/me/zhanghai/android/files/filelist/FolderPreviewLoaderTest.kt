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
import me.zhanghai.android.files.provider.ftp.FtpFileSystemProvider
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.provider.ftp.client.Mode
import me.zhanghai.android.files.provider.ftp.client.Protocol
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.JvmTestFileSystem
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.util.valueCompat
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
        installTestEnvironment()
    }

    @Test
    fun cacheHitAndLastModifiedInvalidation() = runBlocking {
        val scans = AtomicInteger(0)
        val cache = FolderPreviewCache(maxEntries = 16)
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = { FolderPreviewSummary(null, null, scans.incrementAndGet(), 0) },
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
        val sumA = FolderPreviewSummary(null, null, 10, 1)
        val sumB = FolderPreviewSummary(null, null, 20, 2)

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
        val s = FolderPreviewSummary(null, null, 1, 0)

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
                FolderPreviewSummary(null, null, 1, 0)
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
                FolderPreviewSummary(null, null, 3, 1)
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
                FolderPreviewSummary(null, null, 7, 2)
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
            val scanner = DefaultFolderPreviewScanner(limits = FolderPreviewScanLimits(maxEntries = 100))
            val summary = scanner.scan(dirPath)!!
            assertEquals("cover.jpg", summary.previewPath?.name)
            assertEquals(listOf("cover.jpg", "photo1.png"), summary.previewCandidates.map { it.first.name })
            assertNotNull(summary.previewAttributes)
            assertEquals(2, summary.fileCount)
            assertEquals(1, summary.subfolderCount)
            assertEquals(false, !summary.isComplete)

            val capped = DefaultFolderPreviewScanner(limits = FolderPreviewScanLimits(maxEntries = 2)).scan(dirPath)!!
            assertEquals(true, !capped.isComplete)
            assertEquals(2, capped.fileCount + capped.subfolderCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defaultScannerLimitMatchesTheDisplayedCap() = runBlocking {
        assertEquals(200, DefaultFolderPreviewScanner.DEFAULT_MAX_SCAN_ENTRIES)
        assertEquals(FOLDER_PREVIEW_MAX_SCAN_ENTRIES, DefaultFolderPreviewScanner.DEFAULT_MAX_SCAN_ENTRIES)
        assertEquals(FOLDER_PREVIEW_COUNT_LIMIT - 1, DEFAULT_FOLDER_PREVIEW_COUNT_CAP)
        for (case in listOf(
            Quad(99, 99, false, "99"),
            Quad(100, 100, false, "99+"),
            Quad(200, 200, false, "99+"),
            Quad(201, 200, true, "99+")
        )) {
            val root = File.createTempFile("mf-folder-limit", "").apply {
                delete()
                mkdirs()
            }
            val entries = case.entries
            try {
                repeat(entries) { File(root, "f$it.txt").writeBytes(byteArrayOf(1)) }
                val summary = DefaultFolderPreviewScanner().scan(JvmTestFileSystem(root).path("/"))!!
                assertEquals("$entries entries", case.count, summary.fileCount)
                assertEquals("$entries entries", case.truncated, !summary.isComplete)
                val shown = formatFolderCount(summary.fileCount, summary.fileCountComplete)
                assertEquals("$entries entries", case.shown, shown)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    private data class Quad(val entries: Int, val count: Int, val truncated: Boolean, val shown: String)

    private fun bigFolder(fileCount: Int, vararg lastNames: String): File {
        val root = File.createTempFile("mf-folder-big", "").apply {
            delete()
            mkdirs()
        }
        repeat(fileCount) { File(root, "f%03d.txt".format(it)).writeBytes(byteArrayOf(1)) }
        for (name in lastNames) {
            File(root, name).writeBytes(byteArrayOf(1))
        }
        return root
    }

    /** Lists [lastNames] after everything else, as a file system may do for files added later. */
    private fun lastListed(vararg lastNames: String): Comparator<File> =
        compareBy<File> { it.name in lastNames }.thenBy { it.name }

    @Test
    fun coverBeyondTheScanLimitIsStillFound() = runBlocking {
        val root = bigFolder(249, "folder.jpg")
        try {
            val fs = JvmTestFileSystem(root, listingOrder = lastListed("folder.jpg"))
            val summary = DefaultFolderPreviewScanner().scan(fs.path("/"))!!
            assertEquals("folder.jpg", summary.previewCandidates.firstOrNull()?.first?.name)
            assertEquals(200, summary.fileCount)
            assertEquals(true, !summary.isComplete)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun countingScanner(lookups: MutableList<String>) = DefaultFolderPreviewScanner(
        lookUpAttributes = { path ->
            lookups += path.name
            try {
                java8.nio.file.Files.readAttributes(
                    path,
                    java8.nio.file.attribute.BasicFileAttributes::class.java,
                    java8.nio.file.LinkOption.NOFOLLOW_LINKS
                )
            } catch (_: java.io.IOException) {
                null
            }
        }
    )

    @Test
    fun noExtraLookupsAtOrBelowTheScanLimit() = runBlocking {
        for (count in listOf(99, 100, 200)) {
            val root = bigFolder(count)
            try {
                val lookups = mutableListOf<String>()
                val summary = countingScanner(lookups).scan(JvmTestFileSystem(root).path("/"))!!
                assertEquals(false, !summary.isComplete)
                assertEquals("$count entries", emptyList<String>(), lookups)
            } finally {
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun missingCoverBeyondTheLimitCostsABoundedNumberOfLookups() = runBlocking {
        val root = bigFolder(250)
        try {
            val lookups = mutableListOf<String>()
            val summary = countingScanner(lookups).scan(JvmTestFileSystem(root).path("/"))!!
            assertEquals(true, !summary.isComplete)
            assertEquals(200, summary.fileCount)
            assertTrue(summary.previewCandidates.isEmpty())
            assertEquals(1 + KNOWN_COVER_FILE_NAMES.size, lookups.size)
            assertEquals(17, lookups.size)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun noMediaBeyondTheLimitSuppressesTheLookedUpCover() = runBlocking {
        val root = bigFolder(249, "folder.jpg", ".nomedia")
        try {
            val lookups = mutableListOf<String>()
            val fs = JvmTestFileSystem(root, listingOrder = lastListed("folder.jpg", ".nomedia"))
            val summary = countingScanner(lookups).scan(fs.path("/"))!!
            assertTrue(summary.previewCandidates.isEmpty())
            assertEquals(listOf(".nomedia"), lookups)
            assertEquals(200, summary.fileCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun coverFoundByScanIsNotLookedUpOrDuplicated() = runBlocking {
        val root = bigFolder(149, "cover.jpg")
        try {
            val lookups = mutableListOf<String>()
            val coverFirst = compareBy<File> { it.name != "cover.jpg" }.thenBy { it.name }
            val fs = JvmTestFileSystem(root, listingOrder = coverFirst)
            val summary = countingScanner(lookups).scan(fs.path("/"))!!
            assertEquals(listOf("cover.jpg"), summary.previewCandidates.map { it.first.name })
            assertTrue("cover.jpg" !in lookups)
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

    @Test
    fun ftpScansAreSerializedToMaxOneConcurrent() = runBlocking {
        val active = AtomicInteger(0)
        val maxActive = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                val now = active.incrementAndGet()
                maxActive.updateAndGet { prev -> maxOf(prev, now) }
                delay(40)
                active.decrementAndGet()
                FolderPreviewSummary(null, null, 1, 0)
            },
            ioDispatcher = Dispatchers.Default,
            maxConcurrency = 3,
            readRemoteFilesForThumbnail = { true }
        )
        val jobs = (1..3).map { index ->
            async { loader.load(fakePath("ftp://nas/dir$index"), 1L, isRemotePath = true, isFtpPath = true) }
        }
        jobs.awaitAll()
        assertEquals(1, maxActive.get())
    }

    @Test
    fun defaultScannerSkipsZeroBytePreviewCandidates() = runBlocking {
        val root = File.createTempFile("mf-folder-zerobyte", "").apply {
            delete()
            mkdirs()
        }
        try {
            File(root, "cover.jpg").writeBytes(byteArrayOf())
            File(root, "folder.jpg").writeBytes(byteArrayOf())
            File(root, "poster.jpg").writeBytes(byteArrayOf())
            File(root, "photo.jpg").writeBytes(byteArrayOf(1, 2, 3))

            val fs = JvmTestFileSystem(root)
            val summary = DefaultFolderPreviewScanner().scan(fs.path("/"))!!
            assertEquals(4, summary.fileCount)
            assertEquals(listOf("photo.jpg"), summary.previewCandidates.map { it.first.name })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defaultScannerRanksAudioOnlyWhereItsCoverMayBeRead() = runBlocking {
        val root = File.createTempFile("mf-folder-audio", "").apply {
            delete()
            mkdirs()
        }
        try {
            File(root, "b-01.mp3").writeBytes(byteArrayOf(1))
            File(root, "b-02.mp3").writeBytes(byteArrayOf(1))
            val directory = JvmTestFileSystem(root).path("/")
            val asked = mutableListOf<Path>()
            val allowed = DefaultFolderPreviewScanner().apply { includeAudio = { asked.add(it) } }
            val refused = DefaultFolderPreviewScanner().apply { includeAudio = { false } }

            assertEquals(
                listOf("b-01.mp3", "b-02.mp3"),
                allowed.scan(directory)!!.previewCandidates.map { it.first.name }
            )
            assertEquals(listOf(directory), asked)
            val summary = refused.scan(directory)!!
            assertEquals(emptyList<String>(), summary.previewCandidates.map { it.first.name })
            assertEquals(2, summary.fileCount)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun audioCoverOfARemoteFolderFollowsTheRemoteThumbnailSetting() {
        val readRemote = Settings.READ_REMOTE_FILES_FOR_THUMBNAIL
        val previous = readRemote.valueCompat
        try {
            val remote = fakePath("smb://nas/share/Album", "/share/Album")
            readRemote.putValue(false)
            assertEquals(false, mayReadAudioCover(remote))
            readRemote.putValue(true)
            assertEquals(true, mayReadAudioCover(remote))
        } finally {
            readRemote.putValue(previous)
        }
    }

    @Test
    fun anFtpFolderNeverHasAnAudioCoverCandidateWhateverTheRemoteSetting() {
        val readRemote = Settings.READ_REMOTE_FILES_FOR_THUMBNAIL
        val previous = readRemote.valueCompat
        try {
            val authority = Authority(Protocol.FTP, "nas", 21, "user", Mode.PASSIVE, "UTF-8")
            val ftp = FtpFileSystemProvider.getOrNewFileSystem(authority).rootDirectory
            assertEquals(true, ftp.isFtpPath)
            readRemote.putValue(true)
            assertEquals(false, mayReadAudioCover(ftp))
            readRemote.putValue(false)
            assertEquals(false, mayReadAudioCover(ftp))
        } finally {
            readRemote.putValue(previous)
        }
    }

    @Test
    fun defaultScannerSkipsSubfoldersInsideTrash() = runBlocking {
        val root = File.createTempFile("mf-folder-in-trash", "").apply {
            delete()
            mkdirs()
        }
        try {
            val nestedInTrash = File(root, "${TrashLocations.DIRECTORY_NAME}/deleted-album").apply { mkdirs() }
            File(nestedInTrash, "cover.jpg").writeBytes(byteArrayOf(1))

            val fs = JvmTestFileSystem(root)
            assertNull(DefaultFolderPreviewScanner().scan(fs.path("/${TrashLocations.DIRECTORY_NAME}/deleted-album")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun defaultScannerCountsHiddenFilesWhenEnabledAndExcludesFromPreview() = runBlocking {
        val root = File.createTempFile("mf-folder-hidden", "").apply {
            delete()
            mkdirs()
        }
        val previous = me.zhanghai.android.files.settings.Settings.FILE_LIST_SHOW_HIDDEN_FILES.value
        me.zhanghai.android.files.settings.Settings.FILE_LIST_SHOW_HIDDEN_FILES.putValue(true)
        try {
            File(root, ".secret.jpg").writeBytes(byteArrayOf(1, 2))
            File(root, ".hidden-sub").apply { mkdirs() }
            File(root, "visible.txt").writeBytes(byteArrayOf(1))

            val fs = JvmTestFileSystem(root)
            val summary = DefaultFolderPreviewScanner().scan(fs.path("/"))!!
            assertEquals(2, summary.fileCount)
            assertEquals(1, summary.subfolderCount)
            assertTrue(summary.previewCandidates.isEmpty())
        } finally {
            me.zhanghai.android.files.settings.Settings.FILE_LIST_SHOW_HIDDEN_FILES.putValue(previous ?: false)
            root.deleteRecursively()
        }
    }

    @Test
    fun peekCachedRespectsRemoteThumbnailToggleOnWarmCache() = runBlocking {
        val readRemote = AtomicBoolean(true)
        val scans = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                scans.incrementAndGet()
                FolderPreviewSummary(null, null, 5, 1)
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { readRemote.get() }
        )
        val remotePath = fakePath("smb://nas/share/Photos")
        assertNotNull(loader.load(remotePath, 1_000L, isRemotePath = true))
        assertNotNull(loader.peekCached(remotePath, 1_000L, isRemotePath = true))

        readRemote.set(false)
        assertNull(loader.peekCached(remotePath, 1_000L, isRemotePath = true))
        assertNull(loader.load(remotePath, 1_000L, isRemotePath = true))
        assertEquals(1, scans.get())
    }

    @Test
    fun cacheDistinguishesDifferentUsersOnSameHost() {
        val cache = FolderPreviewCache()
        val alice = fakePath("smb://alice@nas/share")
        val bob = fakePath("smb://bob@nas/share")
        cache.put(FolderPreviewCacheKey.of(alice, 100L), FolderPreviewSummary(null, null, 3, 0))
        cache.put(FolderPreviewCacheKey.of(bob, 100L), FolderPreviewSummary(null, null, 9, 2))

        assertEquals(3, cache.get(FolderPreviewCacheKey.of(alice, 100L))?.fileCount)
        assertEquals(9, cache.get(FolderPreviewCacheKey.of(bob, 100L))?.fileCount)
    }

    @Test
    fun cacheTtlBoundaryExactExpiry() {
        val now = AtomicLong(5_000L)
        val cache = FolderPreviewCache(ttlMillis = 1_000L, clockMillis = { now.get() })
        val key = FolderPreviewCacheKey.of(fakePath("file:///photos"), 10L)
        cache.put(key, FolderPreviewSummary(null, null, 4, 1))

        now.set(5_999L)
        assertEquals(4, cache.get(key)?.fileCount)

        now.set(6_000L)
        assertNull(cache.get(key))
    }

    @Test
    fun cacheInvalidateDirectoryAndChildrenAndAffectedPaths() {
        val root = File.createTempFile("mf-folder-inv", "").apply {
            delete()
            mkdirs()
        }
        try {
            val fs = JvmTestFileSystem(root)
            val cache = FolderPreviewCache()
            val photos = fs.path("/photos")
            val vacation = fs.path("/photos/vacation")
            val sibling = fs.path("/photos2")
            val otherHost = fakePath("smb://nas/photos/vacation")
            val s = FolderPreviewSummary(null, null, 1, 0)

            cache.put(FolderPreviewCacheKey.of(photos, 1L), s)
            cache.put(FolderPreviewCacheKey.of(vacation, 1L), s)
            cache.put(FolderPreviewCacheKey.of(sibling, 1L), s)
            cache.put(FolderPreviewCacheKey.of(otherHost, 1L), s)

            cache.invalidateDirectoryAndChildren(photos)
            assertNull(cache.get(FolderPreviewCacheKey.of(photos, 1L)))
            assertNull(cache.get(FolderPreviewCacheKey.of(vacation, 1L)))
            assertNotNull(cache.get(FolderPreviewCacheKey.of(sibling, 1L)))
            assertNotNull(cache.get(FolderPreviewCacheKey.of(otherHost, 1L)))

            cache.put(FolderPreviewCacheKey.of(photos, 1L), s)
            cache.put(FolderPreviewCacheKey.of(vacation, 1L), s)
            val photoFile = fs.path("/photos/vacation/img.jpg")
            cache.invalidateAffected(listOf(photoFile))
            assertNull(cache.get(FolderPreviewCacheKey.of(vacation, 1L)))
            assertNotNull(cache.get(FolderPreviewCacheKey.of(photos, 1L)))
            assertNotNull(cache.get(FolderPreviewCacheKey.of(sibling, 1L)))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun scanTimeoutReturnsNullWithoutCachingAndReleasesPermit() = runBlocking {
        val cache = FolderPreviewCache()
        val fastPath = fakePath("file:///fast")
        val slowPath = fakePath("file:///slow")
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = { path ->
                if (path == slowPath) {
                    delay(500)
                }
                FolderPreviewSummary(null, null, 2, 0)
            },
            ioDispatcher = Dispatchers.Default,
            maxConcurrency = 1,
            scanTimeoutMillis = 50L,
            readRemoteFilesForThumbnail = { true }
        )

        assertNull(loader.load(slowPath, 1L, isRemotePath = false))
        assertNull(cache.get(FolderPreviewCacheKey.of(slowPath, 1L)))
        assertEquals(2, loader.load(fastPath, 1L, isRemotePath = false)?.fileCount)
    }
}

private fun installTestEnvironment() {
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
            "getParent" -> null
            "hashCode" -> uriString.hashCode()
            "equals" -> args?.firstOrNull()?.toString() == pathString
            else -> throw UnsupportedOperationException(method.name)
        }
    } as Path
    return proxy
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FolderPreviewFailureTest {
    @Before
    fun setUp() {
        installTestEnvironment()
    }

    @Test
    fun errorsFallBackSilentlyToNullAndAreRememberedBriefly() = runBlocking {
        val scans = AtomicInteger(0)
        val clock = AtomicLong(1_000L)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(clockMillis = clock::get, failureTtlMillis = 45_000L),
            scanner = {
                if (scans.incrementAndGet() == 1) {
                    throw IOException("Access denied")
                }
                FolderPreviewSummary(null, null, 2, 0)
            },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///protected")

        assertNull(loader.load(path, 500L, isRemotePath = false, isFtpPath = false))
        assertNull(loader.peekCached(path, 500L))
        assertNull(loader.load(path, 500L, isRemotePath = false, isFtpPath = false))
        assertEquals(1, scans.get())

        clock.addAndGet(45_000L)
        assertEquals(2, loader.load(path, 500L, isRemotePath = false, isFtpPath = false)?.fileCount)
        assertEquals(2, scans.get())
    }

    @Test
    fun aRuntimeExceptionOfTheScannerIsContained() = runBlocking {
        val scanner = FolderPreviewScanner { throw UnsupportedOperationException("boom") }
        // A fresh loader, cache and path per branch: a remembered failure would make the second
        // branch return null without scanning.
        for ((isFtpPath, uri) in listOf(false to "file:///boom-plain", true to "ftp://host/boom-ftp")) {
            val loader = FolderPreviewLoader(
                cache = FolderPreviewCache(),
                scanner = scanner,
                ioDispatcher = Dispatchers.Unconfined,
                readRemoteFilesForThumbnail = { true }
            )
            assertNull(loader.load(fakePath(uri), 1L, isRemotePath = false, isFtpPath = isFtpPath))
        }
    }

    @Test
    fun aTimeoutIsRememberedLikeAnError() = runBlocking {
        val scans = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                scans.incrementAndGet()
                delay(500)
                FolderPreviewSummary(null, null, 2, 0)
            },
            ioDispatcher = Dispatchers.Default,
            maxConcurrency = 1,
            scanTimeoutMillis = 50L,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///slow-share")

        assertNull(loader.load(path, 1L, isRemotePath = false))
        assertNull(loader.load(path, 1L, isRemotePath = false))
        assertEquals(1, scans.get())
    }

    @Test
    fun waitingCallsOfTheSameFolderSkipTheScanAfterItFailed() = runBlocking {
        val scans = AtomicInteger(0)
        val loader = FolderPreviewLoader(
            cache = FolderPreviewCache(),
            scanner = {
                scans.incrementAndGet()
                delay(100)
                throw IOException("hangs")
            },
            ioDispatcher = Dispatchers.Default,
            maxConcurrency = 1,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///hanging-share")

        val results = awaitAll(
            async { loader.load(path, 1L, isRemotePath = false) },
            async { loader.load(path, 1L, isRemotePath = false) }
        )
        assertEquals(listOf(null, null), results)
        assertEquals(1, scans.get())
    }

    /** Runs one failing scan, checks that it is remembered, then [forget]s it and scans again. */
    private fun assertForgotten(forget: (FolderPreviewCache, FolderPreviewLoader, Path) -> Unit) =
        runBlocking {
            val scans = AtomicInteger(0)
            val cache = FolderPreviewCache()
            val loader = FolderPreviewLoader(
                cache = cache,
                scanner = {
                    if (scans.incrementAndGet() == 1) {
                        throw IOException("down")
                    }
                    FolderPreviewSummary(null, null, 2, 0)
                },
                ioDispatcher = Dispatchers.Unconfined,
                readRemoteFilesForThumbnail = { true }
            )
            val path = fakePath("file:///forgotten")

            assertNull(loader.load(path, 1L, isRemotePath = false, isFtpPath = false))
            assertEquals(0, cache.size())
            assertNull(loader.load(path, 1L, isRemotePath = false, isFtpPath = false))
            assertEquals(1, scans.get())

            forget(cache, loader, path)
            assertEquals(
                2, loader.load(path, 1L, isRemotePath = false, isFtpPath = false)?.fileCount
            )
            assertEquals(2, scans.get())
        }

    @Test
    fun invalidationAndClearForgetRememberedFailures() {
        assertForgotten { _, loader, path -> loader.invalidateDirectoryAndChildren(path) }
        assertForgotten { cache, _, path -> cache.invalidate(path) }
        assertForgotten { cache, _, path -> cache.invalidateAffected(listOf(path)) }
        assertForgotten { cache, _, _ -> cache.clear() }
    }

    @Test
    fun aRememberedFailureDoesNotBumpTheInvalidationCounter() = runBlocking {
        val cache = FolderPreviewCache()
        val loader = FolderPreviewLoader(
            cache = cache,
            scanner = { throw IOException("down") },
            ioDispatcher = Dispatchers.Unconfined,
            readRemoteFilesForThumbnail = { true }
        )
        val path = fakePath("file:///quiet")
        assertNull(loader.load(path, 1L, isRemotePath = false, isFtpPath = false))
        val before = cache.invalidations.value

        loader.invalidateDirectoryAndChildren(path)

        assertEquals(before, cache.invalidations.value)
    }
}
