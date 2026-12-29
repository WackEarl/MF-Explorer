/*
 * Copyright (c) 2020 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.request.Options
import java8.nio.file.OpenOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import me.zhanghai.android.files.R
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.debuglog.DiagnosticLines
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.file.isImage
import me.zhanghai.android.files.file.isMedia
import me.zhanghai.android.files.file.isPdf
import me.zhanghai.android.files.file.isVideo
import me.zhanghai.android.files.file.lastModifiedInstant
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.viewer.image.isRemotePathSafe
import me.zhanghai.android.files.provider.common.AndroidFileTypeDetector
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.content.resolver.ResolverException
import me.zhanghai.android.files.provider.document.documentSupportsThumbnail
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.document.resolver.DocumentResolver
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.nfs.thumbnailOpenOptions
import me.zhanghai.android.files.provider.nfs.viewerOpenOptions
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.getDimensionPixelSize
import me.zhanghai.android.files.util.getPackageArchiveInfoCompat
import me.zhanghai.android.files.util.isGetPackageArchiveInfoCompatible
import me.zhanghai.android.files.util.isMediaMetadataRetrieverCompatible
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.rethrowIfCancelled
import me.zhanghai.android.files.util.runWithCancellationSignal
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.image.VIEWER_IMAGE_PARAMETER
import me.zhanghai.android.files.viewer.image.VIEWER_TIMING_PARAMETER
import me.zhanghai.android.files.viewer.image.ViewerLoadTiming
import me.zhanghai.android.files.viewer.image.ViewerReadPriority
import me.zhanghai.android.files.viewer.image.ViewerSwipeWindow
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.Closeable
import java.io.IOException

class PathAttributesKeyer : Keyer<Pair<Path, BasicFileAttributes>> {
    override fun key(data: Pair<Path, BasicFileAttributes>, options: Options): String =
        key(data.first, data.second)

    companion object {
        /** Also the memory cache key of a request without transformations or parameters. */
        fun key(path: Path, attributes: BasicFileAttributes): String =
            "$path:${attributes.lastModifiedInstant.toEpochMilli()}"
    }
}

/**
 * The result for an image read from [source]: the embedded EXIF thumbnail of a JPEG for a
 * thumbnail request, otherwise [source] for Coil to decode. Closes [source] unless it is handed
 * on, so the NFS thumbnail read ends as soon as only the header was needed.
 */
internal fun imageResult(
    source: BufferedSource,
    mimeType: MimeType,
    thumbnailSize: Pair<Int, Int>?,
    options: Options,
    dataSource: DataSource
): FetchResult {
    if (thumbnailSize != null && mimeType == MimeType.IMAGE_JPEG) {
        val (width, height) = thumbnailSize
        val thumbnail = try {
            ExifThumbnail.decode(source, width, height, options.scale)
        } catch (t: Throwable) {
            source.close()
            throw t
        }
        if (thumbnail != null) {
            source.close()
            return DrawableResult(thumbnail.toDrawable(options.context.resources), true, dataSource)
        }
    }
    return SourceResult(
        ImageSource(source, options.context),
        if (mimeType != MimeType.GENERIC) mimeType.value else null, dataSource
    )
}

class PathAttributesFetcher(
    private val data: Pair<Path, BasicFileAttributes>,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val appIconFetcherFactory: AppIconFetcher.Factory<Path>,
    private val pdfPageFetcherFactory: PdfPageFetcher.Factory<Path>,
    private val readRemoteFilesForThumbnail: () -> Boolean
) : Fetcher {
    /** Replaced by a test that counts the data source opens. */
    internal var retrieverProvider: ThumbnailRetrieverProvider = DefaultThumbnailRetrieverProvider

    private var thumbnailFrom = DiagnosticLines.ThumbnailFrom.FILE

    /**
     * [fetchUntimed], writing a line to the debug log for a thumbnail of a remote file: how long
     * it took and whether it came from the disk cache or the file.
     */
    override suspend fun fetch(): FetchResult? {
        val path = data.first
        if (!DebugLog.isEnabled || RemoteThumbnailDiskCache.thumbnailSize(options.size) == null ||
            !path.isRemotePath) {
            return fetchUntimed()
        }
        val start = System.nanoTime()
        var ok = false
        try {
            return fetchUntimed().also { ok = true }
        } catch (e: CancellationException) {
            // A thumbnail scrolled out of sight. Not a slow or failed fetch.
            ok = true
            throw e
        } finally {
            DebugLog.write(
                DiagnosticLines.thumbnail(
                    ViewerLoadTiming.sourceType(path),
                    runCatching { path.fileName?.toString() }.getOrNull(),
                    (System.nanoTime() - start) / 1_000_000, thumbnailFrom, ok
                )
            )
        }
    }

    private suspend fun fetchUntimed(): FetchResult? {
        val (path, attributes) = data
        val thumbnailSize = RemoteThumbnailDiskCache.thumbnailSize(options.size)
        val isThumbnail = thumbnailSize != null
        val isViewerImage = options.parameters.value<Boolean>(VIEWER_IMAGE_PARAMETER) == true
        val viewerTiming = if (isViewerImage) {
            options.parameters.value<ViewerLoadTiming>(VIEWER_TIMING_PARAMETER)
        } else {
            null
        }
        if (thumbnailSize != null) {
            val (width, height) = thumbnailSize
            if (path.isDocumentPath && attributes.documentSupportsThumbnail) {
                val thumbnail = runWithCancellationSignal { signal ->
                    try {
                        DocumentResolver.getThumbnail(
                            path as DocumentResolver.Path, width, height, signal
                        )
                    } catch (e: ResolverException) {
                        e.logFailure(TAG, "Cannot get the document thumbnail of $path")
                        null
                    }
                }
                if (thumbnail != null) {
                    return DrawableResult(
                        thumbnail.toDrawable(options.context.resources), true, path.dataSource
                    )
                }
            }
            if (path.isRemotePath) {
                // FTP doesn't support random access and requires one connection per parallel read.
                val shouldReadRemotePath = !path.isFtpPath
                    && readRemoteFilesForThumbnail()
                if (!shouldReadRemotePath) {
                    error("Cannot read $path for thumbnail")
                }
                // A stored copy is read before the remote file, and without waiting for one of
                // the few NFS thumbnail reads.
                RemoteThumbnailDiskCache.readStored(
                    path, attributes, width, height, options, imageLoader
                )?.let {
                    thumbnailFrom = DiagnosticLines.ThumbnailFrom.DISK
                    return it
                }
            }
        }
        // A thumbnail read stays out of the NFS read pipeline. The option is stored on the
        // channel at open, which also covers the image bytes Coil reads later on another thread.
        val openOptions = when {
            isThumbnail -> path.thumbnailOpenOptions
            isViewerImage -> path.viewerOpenOptions
            else -> emptyArray()
        }
        val mimeType = AndroidFileTypeDetector.getMimeType(data.first, data.second).asMimeType()
        when {
            mimeType.isApk && path.isGetPackageArchiveInfoCompatible -> {
                try {
                    return appIconFetcherFactory.create(path, options, imageLoader).fetch()
                } catch (e: Exception) {
                    e.rethrowIfCancelled()
                    e.logFailure(TAG, "Cannot load the app icon of $path")
                }
            }
            mimeType.isImage || mimeType == MimeType.GENERIC -> {
                val inputStream = when {
                    isThumbnail -> NfsThumbnailReads.newInputStream(path, *openOptions)
                    isViewerImage && path.isRemotePathSafe ->
                        // One viewer read of a remote file at a time, the selected image first.
                        ViewerReadPriority.shared.openSuspending(path, viewerTiming) {
                            path.newInputStream(*openOptions)
                        }.let {
                            ViewerSwipeWindow.shared.cancellable(it, ViewerSwipeWindow.shared.readFor(path))
                        }
                    viewerTiming != null ->
                        ViewerReadPriority.TimedInputStream(
                            path.newInputStream(*openOptions), viewerTiming
                        ).let {
                            ViewerSwipeWindow.shared.cancellable(it, ViewerSwipeWindow.shared.readFor(path))
                        }
                    else -> path.newInputStream(*openOptions)
                }
                return imageResult(
                    inputStream.source().buffer(), mimeType, thumbnailSize, options,
                    path.dataSource
                )
            }
            mimeType.isMedia && path.isMediaMetadataRetrieverCompatible -> {
                val result = fetchMedia(path, attributes, mimeType, openOptions, isThumbnail)
                if (result != null) {
                    return result
                }
            }
            mimeType.isPdf && (path.isLinuxPath || path.isDocumentPath) -> {
                try {
                    return pdfPageFetcherFactory.create(path, options, imageLoader).fetch()
                } catch (e: SecurityException) {
                    // PdfRenderer throws this for a password-protected document, but also when
                    // reading the file is not allowed, so only a message about a password names
                    // one. There is no page to show either way, so fall back to the icon. This is
                    // expected, so it is one info line, not a warning, and it does not name the
                    // file.
                    if (e.isPasswordRequired()) {
                        Log.i(TAG, "No PDF thumbnail: the document is password-protected")
                    } else {
                        Log.i(TAG, "No PDF thumbnail: the document cannot be rendered")
                    }
                } catch (e: Exception) {
                    e.rethrowIfCancelled()
                    e.logFailure(TAG, "Cannot render the PDF page of $path")
                }
            }
        }
        return null
    }

    /**
     * The embedded picture of a media file or, for a video, a frame; null if there is none.
     *
     * An audio file in a thumbnail request is read at most [AUDIO_THUMBNAIL_READ_BUDGET] bytes, and
     * one known to have no picture is not opened again ([AudioCoverMemo]). A video falls back to a
     * frame and is never remembered.
     */
    private suspend fun fetchMedia(
        path: Path,
        attributes: BasicFileAttributes,
        mimeType: MimeType,
        openOptions: Array<out OpenOption>,
        isThumbnail: Boolean
    ): FetchResult? {
        val noPictureKey = if (isThumbnail && mimeType.isAudio) {
            AudioCoverMemo.key(path, attributes)
        } else {
            null
        }
        if (noPictureKey != null && AudioCoverMemo.hasNoPicture(noPictureKey)) {
            thumbnailFrom = DiagnosticLines.ThumbnailFrom.MEMO
            return null
        }
        val readBudget = if (noPictureKey != null) AUDIO_THUMBNAIL_READ_BUDGET else Long.MAX_VALUE
        val job = currentCoroutineContext()[Job]
        // One retriever for the embedded picture and the frame: setting the data source parses the
        // container, which is the expensive part on a remote file.
        return retrieverProvider.use(readBudget) { retriever ->
            currentCoroutineContext().ensureActive()
            val isSet = try {
                retriever.setDataSource(path, *openOptions) { job?.isActive == false }
                true
            } catch (e: Exception) {
                e.rethrowIfCancelled()
                e.logFailure(TAG, "Cannot open $path for its media thumbnail")
                false
            }
            currentCoroutineContext().ensureActive()
            if (isSet) {
                readPictureOrFrame(retriever, path, mimeType, noPictureKey)
            } else {
                // A parser that fails because the budget ended its read fails again next time.
                if (noPictureKey != null && retriever.isReadBudgetReached) {
                    AudioCoverMemo.rememberNoPicture(noPictureKey)
                }
                null
            }
        }
    }

    private suspend fun readPictureOrFrame(
        retriever: ThumbnailRetriever,
        path: Path,
        mimeType: MimeType,
        noPictureKey: String?
    ): FetchResult? {
        var isPictureFailed = false
        val embeddedPicture = try {
            retriever.embeddedPicture
        } catch (e: Exception) {
            e.rethrowIfCancelled()
            e.logFailure(TAG, "Cannot read the embedded picture of $path")
            isPictureFailed = true
            null
        }
        // A null caused by a cancelled read is no answer about the file.
        currentCoroutineContext().ensureActive()
        if (embeddedPicture != null) {
            return SourceResult(
                ImageSource(embeddedPicture.inputStream().source().buffer(), options.context), null,
                path.dataSource
            )
        }
        if (noPictureKey != null && (!isPictureFailed || retriever.isReadBudgetReached)) {
            AudioCoverMemo.rememberNoPicture(noPictureKey)
        }
        return if (mimeType.isVideo) decodeVideoFrameOrNull(retriever, path) else null
    }

    private suspend fun decodeVideoFrameOrNull(retriever: ThumbnailRetriever, path: Path): FetchResult? =
        try {
            retriever.decodeVideoFrame(options)
        } catch (e: Exception) {
            e.rethrowIfCancelled()
            e.logFailure(TAG, "Cannot decode a video frame of $path")
            null
        }

    companion object {
        private const val TAG = "PathAttributesFetcher"
    }

    class Factory(
        private val context: Context,
        private val readRemoteFilesForThumbnail: () -> Boolean = {
            Settings.READ_REMOTE_FILES_FOR_THUMBNAIL.valueCompat
        }
    ) : Fetcher.Factory<Pair<Path, BasicFileAttributes>> {
        private val appIconFetcherFactory = object : AppIconFetcher.Factory<Path>(
            // This is used by FileListAdapter.
            context.getDimensionPixelSize(R.dimen.large_icon_size), context
        ) {
            override fun getApplicationInfo(data: Path): Pair<ApplicationInfo, Closeable?> {
                val (packageInfo, closeable) =
                    context.packageManager.getPackageArchiveInfoCompat(data, 0)
                val applicationInfo = packageInfo?.applicationInfo
                if (applicationInfo == null) {
                    closeable?.close()
                    throw IOException("ApplicationInfo is null")
                }
                return applicationInfo to closeable
            }
        }

        private val pdfPageFetcherFactory = object : PdfPageFetcher.Factory<Path>() {
            override fun openParcelFileDescriptor(data: Path): ParcelFileDescriptor =
                when {
                    data.isLinuxPath ->
                        ParcelFileDescriptor.open(data.toFile(), ParcelFileDescriptor.MODE_READ_ONLY)
                    data.isDocumentPath ->
                        DocumentResolver.openParcelFileDescriptor(data as DocumentResolver.Path, "r")
                    else -> throw IllegalArgumentException(data.toString())
                }
        }

        override fun create(
            data: Pair<Path, BasicFileAttributes>,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher =
            PathAttributesFetcher(
                data, options, imageLoader, appIconFetcherFactory, pdfPageFetcherFactory,
                readRemoteFilesForThumbnail
            )
    }
}

/** Whether a [SecurityException] of the PDF renderer is about a missing password. */
internal fun SecurityException.isPasswordRequired(): Boolean =
    message?.contains("password", ignoreCase = true) == true
