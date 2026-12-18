/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cache key combining the full path URI (including scheme and connection/host authority) with the
 * folder's last-modified timestamp.
 */
data class FolderPreviewCacheKey(
    val pathUri: String,
    val lastModifiedMillis: Long
) {
    companion object {
        fun of(path: Path, lastModifiedMillis: Long): FolderPreviewCacheKey =
            FolderPreviewCacheKey(pathUriOf(path), lastModifiedMillis)

        internal fun pathUriOf(path: Path): String =
            try {
                path.toUri().toString()
            } catch (_: UnsupportedOperationException) {
                path.toString()
            }
    }
}

data class FolderPreviewSummary(
    val previewCandidates: List<Pair<Path, BasicFileAttributes>>,
    val fileCount: Int,
    val subfolderCount: Int,
    val truncated: Boolean
) {
    constructor(
        previewPath: Path?,
        previewAttributes: BasicFileAttributes?,
        fileCount: Int,
        subfolderCount: Int,
        truncated: Boolean
    ) : this(
        previewCandidates = if (previewPath != null && previewAttributes != null) {
            listOf(previewPath to previewAttributes)
        } else {
            emptyList()
        },
        fileCount = fileCount,
        subfolderCount = subfolderCount,
        truncated = truncated
    )

    val previewPath: Path?
        get() = previewCandidates.firstOrNull()?.first

    val previewAttributes: BasicFileAttributes?
        get() = previewCandidates.firstOrNull()?.second
}

/**
 * Thread-safe bounded in-memory LRU cache keyed by full path URI (incl. host/authority) and
 * last-modified timestamp, with a TTL so overwritten files inside a folder still refresh even when
 * the folder's mtime does not change.
 */
class FolderPreviewCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clockMillis: () -> Long = System::currentTimeMillis
) {
    private data class CachedEntry(
        val summary: FolderPreviewSummary,
        val cachedAtMillis: Long
    )

    private val entries = object : LinkedHashMap<FolderPreviewCacheKey, CachedEntry>(
        INITIAL_CAPACITY,
        LOAD_FACTOR,
        true
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<FolderPreviewCacheKey, CachedEntry>?
        ): Boolean = size > maxEntries
    }

    @Synchronized
    fun get(key: FolderPreviewCacheKey): FolderPreviewSummary? {
        val entry = entries[key] ?: return null
        return if (clockMillis() - entry.cachedAtMillis >= ttlMillis) {
            entries.remove(key)
            null
        } else {
            entry.summary
        }
    }

    @Synchronized
    fun put(key: FolderPreviewCacheKey, value: FolderPreviewSummary) {
        entries[key] = CachedEntry(value, clockMillis())
    }

    @Synchronized
    fun invalidate(path: Path) {
        val uri = FolderPreviewCacheKey.pathUriOf(path)
        val iterator = entries.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().pathUri == uri) {
                iterator.remove()
            }
        }
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun size(): Int = entries.size

    companion object {
        const val DEFAULT_MAX_ENTRIES = 512
        const val DEFAULT_TTL_MILLIS = 10L * 60L * 1000L
        private const val INITIAL_CAPACITY = 64
        private const val LOAD_FACTOR = 0.75f
    }
}

fun interface FolderPreviewScanner {
    suspend fun scan(directory: Path): FolderPreviewSummary?
}

/**
 * Dedicated low-priority bounded dispatcher for folder preview listings, completely separate from
 * navigation directory listings in `BackgroundExecutor`.
 */
object FolderPreviewDispatchers {
    private val threadIndex = AtomicInteger(1)

    val io: CoroutineDispatcher = Executors.newFixedThreadPool(
        FolderPreviewLoader.DEFAULT_MAX_CONCURRENCY
    ) { runnable ->
        Thread(runnable, "folder-preview-${threadIndex.getAndIncrement()}").apply {
            isDaemon = true
            priority = Thread.MIN_PRIORITY
        }
    }.asCoroutineDispatcher()
}

/**
 * Scans a single directory level (non-recursive) up to [maxEntries], counting visible files and
 * subfolders and picking up to [maxCandidates] ranked preview files.
 *
 * - Returns `null` for the trash directory (no preview and no counters).
 * - Suppresses preview images when the directory contains a `.nomedia` file (counters only).
 */
class DefaultFolderPreviewScanner(
    private val maxEntries: Int = DEFAULT_MAX_SCAN_ENTRIES,
    private val maxCandidates: Int = DEFAULT_MAX_PREVIEW_CANDIDATES
) : FolderPreviewScanner {
    override suspend fun scan(directory: Path): FolderPreviewSummary? {
        if (TrashLocations.isTrashDirectory(directory)) {
            return null
        }
        val state = ScanAccumulator()
        directory.newDirectoryStream().use { stream ->
            val iterator = stream.iterator()
            while (iterator.hasNext()) {
                currentCoroutineContext().ensureActive()
                if (!collectNextEntry(iterator, state)) {
                    break
                }
            }
        }
        val ranked = if (state.hasNoMedia) {
            emptyList()
        } else {
            rankFolderPreviews(state.candidates, directory.name, maxCandidates)
        }
        return FolderPreviewSummary(
            previewCandidates = ranked,
            fileCount = state.fileCount,
            subfolderCount = state.subfolderCount,
            truncated = state.truncated
        )
    }

    private fun collectNextEntry(iterator: Iterator<Path>, state: ScanAccumulator): Boolean {
        val child = nextEntryOrNull(iterator)
        val shouldContinue = when {
            child == null -> true
            child.name.equals(NO_MEDIA_FILE_NAME, ignoreCase = true) -> {
                state.hasNoMedia = true
                true
            }
            TrashLocations.isTrashDirectory(child) || child.name.startsWith(".") -> true
            state.totalVisible >= maxEntries -> {
                state.truncated = true
                false
            }
            else -> {
                readAttributesOrNull(child)?.let { state.record(child, it) }
                true
            }
        }
        return shouldContinue
    }

    private fun nextEntryOrNull(iterator: Iterator<Path>): Path? =
        try {
            iterator.next()
        } catch (_: DirectoryIteratorException) {
            null
        }

    private fun readAttributesOrNull(child: Path): BasicFileAttributes? =
        try {
            child.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        }

    private class ScanAccumulator {
        val candidates = mutableListOf<FolderPreviewCandidate<Pair<Path, BasicFileAttributes>>>()
        var fileCount = 0
        var subfolderCount = 0
        var totalVisible = 0
        var truncated = false
        var hasNoMedia = false

        fun record(child: Path, attrs: BasicFileAttributes) {
            totalVisible++
            if (attrs.isDirectory) {
                subfolderCount++
            } else {
                fileCount++
                candidates.add(
                    FolderPreviewCandidate(
                        name = child.name,
                        isDirectory = false,
                        isHidden = false,
                        payload = child to attrs
                    )
                )
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_SCAN_ENTRIES = 1000
        private const val NO_MEDIA_FILE_NAME = ".nomedia"
    }
}

/**
 * Lazily lists folders for grid-view previews on a dedicated low-priority dispatcher with bounded
 * concurrency, host-aware TTL caching, and silent fallback on errors or disabled remote thumbnails.
 */
class FolderPreviewLoader(
    private val cache: FolderPreviewCache = sharedCache,
    private val scanner: FolderPreviewScanner = DefaultFolderPreviewScanner(),
    private val ioDispatcher: CoroutineDispatcher = FolderPreviewDispatchers.io,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val readRemoteFilesForThumbnail: () -> Boolean = {
        Settings.READ_REMOTE_FILES_FOR_THUMBNAIL.valueCompat
    }
) {
    private val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))

    fun peekCached(path: Path, lastModifiedMillis: Long): FolderPreviewSummary? =
        cache.get(FolderPreviewCacheKey.of(path, lastModifiedMillis))

    suspend fun load(
        path: Path,
        lastModifiedMillis: Long,
        isRemotePath: Boolean,
        isFtpPath: Boolean = path.isFtpPath
    ): FolderPreviewSummary? {
        if (isRemotePath && !readRemoteFilesForThumbnail()) {
            return null
        }
        val key = FolderPreviewCacheKey.of(path, lastModifiedMillis)
        return cache.get(key) ?: semaphore.withPermit {
            cache.get(key) ?: runScan(path, key, isFtpPath)
        }
    }

    private suspend fun runScan(
        path: Path,
        key: FolderPreviewCacheKey,
        isFtpPath: Boolean
    ): FolderPreviewSummary? {
        // Apache Commons Net FTPClient uses a pooled blocking control connection that cannot be
        // safely interrupted mid-listing. Let an already-started FTP listing finish and cache its
        // result, then drop it if the caller was cancelled while scrolling.
        val context = if (isFtpPath) ioDispatcher + NonCancellable else ioDispatcher
        val summary = try {
            withContext(context) {
                scanner.scan(path)?.also { cache.put(key, it) }
            }
        } catch (_: IOException) {
            null
        } catch (_: SecurityException) {
            null
        } catch (_: DirectoryIteratorException) {
            null
        }
        currentCoroutineContext().ensureActive()
        return summary
    }

    companion object {
        const val DEFAULT_MAX_CONCURRENCY = 3
        val sharedCache = FolderPreviewCache()
    }
}
