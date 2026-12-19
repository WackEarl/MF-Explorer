/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.os.SystemClock
import java8.nio.file.DirectoryIteratorException
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.trash.TrashLocations
import me.zhanghai.android.files.util.valueCompat
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * Cache key combining the full path URI (including scheme and connection/host authority), the
 * folder's last-modified timestamp, and whether hidden files are included in the counts.
 */
data class FolderPreviewCacheKey(
    val pathUri: String,
    val lastModifiedMillis: Long,
    val showHiddenFiles: Boolean = false
) {
    companion object {
        fun of(
            path: Path,
            lastModifiedMillis: Long,
            showHiddenFiles: Boolean = false
        ): FolderPreviewCacheKey =
            FolderPreviewCacheKey(pathUriOf(path), lastModifiedMillis, showHiddenFiles)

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
 * last-modified timestamp, with a monotonic TTL so overwritten files inside a folder still refresh
 * even when the folder's mtime does not change.
 */
class FolderPreviewCache(
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    private val clockMillis: () -> Long = SystemClock::elapsedRealtime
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

    private val _invalidations = MutableStateFlow(0L)

    /**
     * Generation counter bumped whenever an invalidation actually removed entries, so visible
     * folder tiles can be rebound even when their [FileItem] (and thus the folder mtime) is
     * unchanged and DiffUtil would not rebind them.
     */
    val invalidations: StateFlow<Long> = _invalidations.asStateFlow()

    private fun onEntriesRemoved() {
        _invalidations.value += 1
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
        if (entries.isEmpty()) {
            return
        }
        if (removeIf(path, includeChildren = false)) {
            onEntriesRemoved()
        }
    }

    @Synchronized
    fun invalidateDirectoryAndChildren(path: Path) {
        if (entries.isEmpty()) {
            return
        }
        if (removeIf(path, includeChildren = true)) {
            onEntriesRemoved()
        }
    }

    private fun removeIf(path: Path, includeChildren: Boolean): Boolean {
        val uri = FolderPreviewCacheKey.pathUriOf(path)
        val prefix = if (uri.endsWith("/")) uri else "$uri/"
        var removed = false
        val iterator = entries.keys.iterator()
        while (iterator.hasNext()) {
            val keyUri = iterator.next().pathUri
            if (keyUri == uri || (includeChildren && keyUri.startsWith(prefix))) {
                iterator.remove()
                removed = true
            }
        }
        return removed
    }

    @Synchronized
    fun invalidateAffected(paths: Iterable<Path>) {
        if (entries.isEmpty()) {
            return
        }
        var removed = false
        for (path in paths) {
            removed = removeIf(path, includeChildren = true) or removed
            path.parent?.let { removed = removeIf(it, includeChildren = false) or removed }
        }
        if (removed) {
            onEntriesRemoved()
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
 * Scans a single directory level (non-recursive) up to [maxEntries], counting files and subfolders
 * and picking up to [maxCandidates] ranked non-empty preview files.
 *
 * - Returns `null` for the trash directory and any subfolder inside it (no preview and no counters).
 * - Suppresses preview images when the directory contains a `.nomedia` file (counters only).
 */
class DefaultFolderPreviewScanner(
    private val maxEntries: Int = DEFAULT_MAX_SCAN_ENTRIES,
    private val maxCandidates: Int = DEFAULT_MAX_PREVIEW_CANDIDATES,
    private val showHiddenFiles: () -> Boolean = { Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat },
    private val scanTimeoutMillis: Long = FolderPreviewLoader.DEFAULT_SCAN_TIMEOUT_MILLIS,
    private val clockMillis: () -> Long = SystemClock::elapsedRealtime,
    private val lookUpAttributes: (Path) -> BasicFileAttributes? = ::readAttributesNoFollowOrNull
) : FolderPreviewScanner {
    override suspend fun scan(directory: Path): FolderPreviewSummary? {
        if (TrashLocations.isInTrash(directory)) {
            return null
        }
        val includeHidden = showHiddenFiles()
        val deadlineMillis = if (scanTimeoutMillis > 0L) {
            clockMillis() + scanTimeoutMillis
        } else {
            Long.MAX_VALUE
        }
        val state = ScanAccumulator()
        var timedOut = false
        var keepScanning = true
        directory.newDirectoryStream().use { stream ->
            val iterator = stream.iterator()
            while (keepScanning && iterator.hasNext()) {
                currentCoroutineContext().ensureActive()
                if (clockMillis() >= deadlineMillis) {
                    timedOut = true
                    keepScanning = false
                } else {
                    keepScanning = collectNextEntry(iterator, state, includeHidden)
                }
            }
        }
        if (!timedOut && state.truncated) {
            lookUpKnownCovers(directory, state, deadlineMillis)
        }
        return if (timedOut) {
            null
        } else {
            val ranked = if (state.hasNoMedia) {
                emptyList()
            } else {
                rankFolderPreviews(state.candidates, directory.name, maxCandidates)
            }
            FolderPreviewSummary(
                previewCandidates = ranked,
                fileCount = state.fileCount,
                subfolderCount = state.subfolderCount,
                truncated = state.truncated
            )
        }
    }

    private fun collectNextEntry(
        iterator: Iterator<Path>,
        state: ScanAccumulator,
        includeHidden: Boolean
    ): Boolean {
        val child = nextEntryOrNull(iterator)
        val isNoMedia = child != null && child.name.equals(NO_MEDIA_FILE_NAME, ignoreCase = true)
        if (isNoMedia) {
            state.hasNoMedia = true
        }
        val isHidden = child != null && child.name.startsWith(".")
        return when {
            child == null -> true
            TrashLocations.isTrashDirectory(child) -> true
            isHidden && !includeHidden -> true
            state.totalVisible >= maxEntries -> {
                state.truncated = true
                false
            }
            else -> {
                readAttributesOrNull(child)?.let { state.record(child, it, isHidden) }
                true
            }
        }
    }

    /**
     * The scan stops after [maxEntries], so a cover listed later would be missed. Looks up the
     * known cover names directly instead: one lookup for the no-media marker and one per name in
     * [KNOWN_COVER_FILE_NAMES]. Hits only become preview candidates; counters stay as scanned.
     */
    private suspend fun lookUpKnownCovers(
        directory: Path,
        state: ScanAccumulator,
        deadlineMillis: Long
    ) {
        state.hasNoMedia = state.hasNoMedia ||
            lookUpAttributes(directory.resolve(NO_MEDIA_FILE_NAME)) != null
        if (state.hasNoMedia) {
            return
        }
        val knownNames = state.candidates.mapTo(HashSet()) { it.name.lowercase(Locale.ROOT) }
        for (name in KNOWN_COVER_FILE_NAMES) {
            currentCoroutineContext().ensureActive()
            if (clockMillis() >= deadlineMillis) {
                break
            }
            val lowerName = name.lowercase(Locale.ROOT)
            val child = directory.resolve(name)
            val attributes = if (lowerName in knownNames) null else lookUpAttributes(child)
            if (attributes != null && attributes.isRegularFile && attributes.size() > 0L) {
                knownNames += lowerName
                state.candidates.add(
                    FolderPreviewCandidate(
                        name = name,
                        isDirectory = false,
                        isHidden = false,
                        payload = child to attributes
                    )
                )
            }
        }
    }

    private fun nextEntryOrNull(iterator: Iterator<Path>): Path? =
        try {
            iterator.next()
        } catch (_: DirectoryIteratorException) {
            null
        }

    private fun readAttributesOrNull(child: Path): BasicFileAttributes? =
        readAttributesNoFollowOrNull(child)

    private class ScanAccumulator {
        val candidates = mutableListOf<FolderPreviewCandidate<Pair<Path, BasicFileAttributes>>>()
        var fileCount = 0
        var subfolderCount = 0
        var totalVisible = 0
        var truncated = false
        var hasNoMedia = false

        fun record(child: Path, attrs: BasicFileAttributes, isHidden: Boolean) {
            totalVisible++
            if (attrs.isDirectory) {
                subfolderCount++
            } else {
                fileCount++
                if (!isHidden && attrs.size() > 0L) {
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
    }

    companion object {
        const val DEFAULT_MAX_SCAN_ENTRIES = FOLDER_PREVIEW_SCAN_LIMIT
        private const val NO_MEDIA_FILE_NAME = ".nomedia"
    }
}

/**
 * Lazily lists folders for grid-view previews on a dedicated low-priority dispatcher with bounded
 * concurrency, host-aware TTL caching, scan timeouts, and silent fallback on errors or disabled
 * remote thumbnails.
 */
class FolderPreviewLoader(
    private val cache: FolderPreviewCache = sharedCache,
    private val scanner: FolderPreviewScanner = DefaultFolderPreviewScanner(),
    private val ioDispatcher: CoroutineDispatcher = FolderPreviewDispatchers.io,
    maxConcurrency: Int = DEFAULT_MAX_CONCURRENCY,
    private val scanTimeoutMillis: Long = DEFAULT_SCAN_TIMEOUT_MILLIS,
    private val readRemoteFilesForThumbnail: () -> Boolean = {
        Settings.READ_REMOTE_FILES_FOR_THUMBNAIL.valueCompat
    }
) {
    private val semaphore = Semaphore(maxConcurrency.coerceAtLeast(1))
    private val ftpSemaphore = Semaphore(DEFAULT_FTP_MAX_CONCURRENCY)

    /** See [FolderPreviewCache.invalidations]. */
    val invalidations: StateFlow<Long>
        get() = cache.invalidations

    fun invalidateDirectoryAndChildren(path: Path) {
        cache.invalidateDirectoryAndChildren(path)
    }

    fun peekCached(
        path: Path,
        lastModifiedMillis: Long,
        isRemotePath: Boolean = path.isRemotePath
    ): FolderPreviewSummary? {
        if (isRemotePath && !readRemoteFilesForThumbnail()) {
            return null
        }
        val key = FolderPreviewCacheKey.of(
            path, lastModifiedMillis, Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        )
        return cache.get(key)
    }

    suspend fun load(
        path: Path,
        lastModifiedMillis: Long,
        isRemotePath: Boolean,
        isFtpPath: Boolean = path.isFtpPath
    ): FolderPreviewSummary? {
        if (isRemotePath && !readRemoteFilesForThumbnail()) {
            return null
        }
        val key = FolderPreviewCacheKey.of(
            path, lastModifiedMillis, Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
        )
        return cache.get(key) ?: loadUncached(path, key, isFtpPath)
    }

    private suspend fun loadUncached(
        path: Path,
        key: FolderPreviewCacheKey,
        isFtpPath: Boolean
    ): FolderPreviewSummary? =
        if (isFtpPath) {
            ftpSemaphore.withPermit {
                semaphore.withPermit {
                    cache.get(key) ?: runScan(path, key, isFtpPath = true)
                }
            }
        } else {
            semaphore.withPermit {
                cache.get(key) ?: runScan(path, key, isFtpPath = false)
            }
        }

    private suspend fun runScan(
        path: Path,
        key: FolderPreviewCacheKey,
        isFtpPath: Boolean
    ): FolderPreviewSummary? {
        val summary = try {
            if (isFtpPath) {
                // Apache Commons Net FTPClient uses a pooled blocking control connection that
                // cannot be safely interrupted mid-listing. Let an already-started FTP listing
                // finish and cache its result, then drop it if the caller was cancelled while
                // scrolling.
                withContext(ioDispatcher + NonCancellable) {
                    scanner.scan(path)?.also { cache.put(key, it) }
                }
            } else {
                withContext(ioDispatcher) {
                    withTimeoutOrNull(scanTimeoutMillis) {
                        scanner.scan(path)?.also { cache.put(key, it) }
                    }
                }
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
        const val DEFAULT_FTP_MAX_CONCURRENCY = 1
        const val DEFAULT_SCAN_TIMEOUT_MILLIS = 8_000L
        val sharedCache = FolderPreviewCache()
    }
}

private fun readAttributesNoFollowOrNull(path: Path): BasicFileAttributes? =
    try {
        path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }
