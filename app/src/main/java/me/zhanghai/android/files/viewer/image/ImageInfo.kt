/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import coil.size.Scale
import me.zhanghai.android.files.coil.ExifThumbnail
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.asMimeTypeOrNull
import me.zhanghai.android.files.file.lastModifiedInstant
import me.zhanghai.android.files.provider.common.AndroidFileTypeDetector
import me.zhanghai.android.files.provider.nfs.newViewerInputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.util.logFailure
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.IOException
import java.io.InputStream

internal class ImageInfo(
    val attributes: BasicFileAttributes,
    val width: Int,
    val height: Int,
    val mimeType: MimeType,
    val largeImageOrientation: LargeImageOrientation,
    /** Whether the bounds came from [ImageInfoCache] instead of the file. */
    val fromCache: Boolean = false,
    /**
     * The thumbnail embedded in the EXIF data of a JPEG for the large view, as Coil would show
     * it (EXIF orientation applied), read from the header bytes the info read anyway. A preview
     * while the image loads when no file list thumbnail is cached. Owned by the one load.
     */
    val exifThumbnail: Bitmap? = null,
    /**
     * For the debug log: `WxH` of [exifThumbnail], `unusable` for an embedded thumbnail that
     * does not show the whole image, `absent` for none, null if not looked for.
     */
    val exifThumbnailState: String? = null
) {
    /** How long reading this info took, for the debug log. Set by [loadImageInfo]. */
    @Volatile
    var readStats: ImageInfoReadStats? = null
    val shouldUseLargeImageView: Boolean
        get() {
            // See BitmapFactory.cpp encodedFormatToString()
            if (mimeType == MimeType.IMAGE_GIF) {
                return false
            }
            if (width <= 0 || height <= 0) {
                return false
            }
            // 4 bytes per pixel for ARGB_8888.
            if (width.toLong() * height * 4 > MAX_BITMAP_SIZE) {
                return true
            }
            if (width > 2048 || height > 2048) {
                val ratio = width.toFloat() / height
                if (ratio < 0.5 || ratio > 2) {
                    return true
                }
            }
            // A camera photo, e.g. 12 MP, is about 49 MB decoded at full size. Coil's memory
            // cache holds few of them and drops the file list's thumbnails for them, and a page
            // bound again reads the whole file from the share again. The large view keeps its
            // image out of Coil's cache, decodes it again from the bytes it read before (see
            // ViewerFileBytesCache), and shows every pixel of the file when zoomed in, as a
            // full-size base layer or as tiles at sample size 1. Only JPEGs: the region decoder
            // reads them on every API level, and they have no animation to lose.
            if (mimeType == MimeType.IMAGE_JPEG &&
                width.toLong() * height > LARGE_PHOTO_PIXELS) {
                return true
            }
            return false
        }

    companion object {
        // @see android.graphics.RecordingCanvas#MAX_BITMAP_SIZE
        private const val MAX_BITMAP_SIZE = 100 * 1024 * 1024

        /** More pixels than a phone screen has, so the normal view gains nothing from them. */
        private const val LARGE_PHOTO_PIXELS = 2048L * 2048
    }
}

/** Reads the bounds and, for the large image view, the EXIF orientation of [this]. */
@Throws(IOException::class)
internal fun Path.loadImageInfo(
    wrap: (InputStream) -> InputStream = { it }
): ImageInfo = loadImageInfo(
    ImageInfoCache.shared,
    { readAttributes(BasicFileAttributes::class.java) },
    { wrap(newViewerInputStream()) }
)

/**
 * [loadImageInfo] with its reads passed in. Times the attribute read (stat), the opens of the
 * file and the header reads, and keeps them as the info's [ImageInfo.readStats].
 */
@Throws(IOException::class)
internal fun Path.loadImageInfo(
    cache: ImageInfoCache,
    readAttributes: () -> BasicFileAttributes,
    open: () -> InputStream,
    clock: () -> Long = System::nanoTime,
    mimeTypeOf: (BasicFileAttributes) -> MimeType = {
        AndroidFileTypeDetector.getMimeType(this, it).asMimeType()
    }
): ImageInfo {
    val statStart = clock()
    val attributes = readAttributes()
    val statNanos = clock() - statStart
    val mimeType = mimeTypeOf(attributes)
    var openNanos = 0L
    var opens = 0
    val readStart = clock()
    val info = cache.getOrRead(this, attributes) {
        readImageInfo(attributes, mimeType) {
            val openStart = clock()
            val stream = open()
            openNanos += clock() - openStart
            opens++
            stream.source().buffer()
        }
    }
    val readNanos = clock() - readStart
    info.readStats = ImageInfoReadStats(
        statNanos = statNanos,
        openNanos = openNanos,
        opens = opens,
        headerNanos = (readNanos - openNanos).coerceAtLeast(0),
        cacheHit = info.fromCache
    )
    return info
}

/** Times of one read of an [ImageInfo], in nanoseconds. */
internal class ImageInfoReadStats(
    val statNanos: Long,
    val openNanos: Long,
    val opens: Int,
    val headerNanos: Long,
    val cacheHit: Boolean
)

/**
 * The image info of files read before, so loading a page again, e.g. after it was swiped away
 * and back or its load was cancelled, does not open the file and read its header again. On a
 * remote share that is an open and several reads, each waiting for the viewer's turn.
 *
 * The attributes are still read every time: they are part of Coil's cache key, and an entry only
 * counts for the same file size and modification time, so a file that changed is read again.
 */
internal class ImageInfoCache(private val maxEntries: Int = 256) {
    private data class Key(val path: String, val size: Long, val lastModifiedMillis: Long)

    private class Entry(
        val width: Int,
        val height: Int,
        val mimeType: MimeType,
        val largeImageOrientation: LargeImageOrientation
    )

    private val entries = object : LinkedHashMap<Key, Entry>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, Entry>?): Boolean =
            size > maxEntries
    }

    /** The cached info of [path] with [attributes], otherwise [read], which is then cached. */
    @Throws(IOException::class)
    fun getOrRead(path: Path, attributes: BasicFileAttributes, read: () -> ImageInfo): ImageInfo {
        val key = Key(
            path.toString(), attributes.size(), attributes.lastModifiedInstant.toEpochMilli()
        )
        synchronized(entries) { entries[key] }?.let {
            return ImageInfo(
                attributes, it.width, it.height, it.mimeType, it.largeImageOrientation,
                fromCache = true
            )
        }
        val info = read()
        // Bounds that could not be read are not remembered: the next attempt tries again.
        if (info.width > 0 && info.height > 0) {
            val entry = Entry(info.width, info.height, info.mimeType, info.largeImageOrientation)
            synchronized(entries) { entries[key] = entry }
        }
        return info
    }

    companion object {
        val shared = ImageInfoCache()
    }
}

/**
 * A JPEG keeps both the frame header and EXIF at its start, so it is opened once and both reads
 * peek at the same source: the header is fetched once and only as far as the decoders need it.
 *
 * Other formats are opened once per read and never peeked at. A WebP may keep its EXIF at the
 * end of the file, and a peeking read there would hold the whole file in memory.
 */
@Throws(IOException::class)
internal fun readImageInfo(
    attributes: BasicFileAttributes,
    mimeType: MimeType,
    open: () -> BufferedSource
): ImageInfo {
    if (mimeType == MimeType.IMAGE_JPEG) {
        return open().use { source ->
            readImageInfo(attributes, mimeType, { source.peek() }, { source.peek() }, source)
        }
    }
    return readImageInfo(attributes, mimeType, open, open, null)
}

private fun readImageInfo(
    attributes: BasicFileAttributes,
    mimeType: MimeType,
    openForBounds: () -> BufferedSource,
    openForOrientation: () -> BufferedSource,
    // Only for a JPEG, whose EXIF sits in the header bytes read anyway.
    jpegSource: BufferedSource?
): ImageInfo {
    val bitmapOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openForBounds().use { BitmapFactory.decodeStream(it.inputStream(), null, bitmapOptions) }
    val width = bitmapOptions.outWidth
    val height = bitmapOptions.outHeight
    val actualMimeType = bitmapOptions.outMimeType?.asMimeTypeOrNull() ?: mimeType
    val withoutOrientation = ImageInfo(
        attributes, width, height, actualMimeType, LargeImageOrientation.NORMAL
    )
    // Coil applies EXIF for the normal view. Only the large view needs it read here.
    if (!withoutOrientation.shouldUseLargeImageView) {
        return withoutOrientation
    }
    val orientation = try {
        openForOrientation().use {
            LargeImageOrientation.read(it.inputStream(), bitmapOptions.outMimeType)
        }
    } catch (e: Exception) {
        e.logFailure("ImageInfo", "Cannot read the image orientation")
        LargeImageOrientation.NORMAL
    }
    if (jpegSource == null || actualMimeType != MimeType.IMAGE_JPEG) {
        return ImageInfo(attributes, width, height, actualMimeType, orientation)
    }
    val exifThumbnail = try {
        ExifThumbnail.decodeDetailed(
            jpegSource, EXIF_PREVIEW_MAX_SIZE, EXIF_PREVIEW_MAX_SIZE, Scale.FIT
        )
    } catch (e: Exception) {
        // Only a preview.
        e.logFailure("ImageInfo", "Cannot read the EXIF thumbnail")
        ExifThumbnail.Decoded.UNUSABLE
    }
    val bitmap = exifThumbnail.bitmap
    val state = when {
        bitmap != null -> "${bitmap.width}x${bitmap.height}"
        exifThumbnail.isPresent -> "unusable"
        else -> "absent"
    }
    return ImageInfo(
        attributes, width, height, actualMimeType, orientation, exifThumbnail = bitmap,
        exifThumbnailState = state
    )
}

/** Larger than any embedded thumbnail, so it is decoded at its full size. */
private const val EXIF_PREVIEW_MAX_SIZE = 4096
