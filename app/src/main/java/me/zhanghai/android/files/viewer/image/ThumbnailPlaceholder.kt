/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.imageLoader
import coil.memory.MemoryCache
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.coil.PathAttributesKeyer
import me.zhanghai.android.files.coil.RemoteThumbnailDiskCache
import java.io.IOException

/**
 * The file list's thumbnail of an image, shown while the viewer loads the full image. Only what
 * is already in Coil's memory or disk cache is used; the file itself is never read for it.
 */
internal object ThumbnailPlaceholder {
    /** The key the file list's request stored its thumbnail under. */
    fun memoryCacheKey(path: Path, attributes: BasicFileAttributes): MemoryCache.Key =
        MemoryCache.Key(PathAttributesKeyer.key(path, attributes))

    /**
     * The file list's thumbnail of [path] in [memoryCache], found without the file's attributes.
     *
     * The key the file list stored it under ends in the file's last modified time, which the
     * viewer only knows after it has read the attributes from the share. The path part of the key
     * is known at once. Only a thumbnail is returned, never the viewer's own full image, which is
     * stored under the same path with an extra.
     */
    fun cachedThumbnail(memoryCache: MemoryCache?, path: Path): CachedThumbnail? {
        val cache = memoryCache ?: return null
        val prefix = "$path$KEY_SEPARATOR"
        var newest: CachedThumbnail? = null
        for (key in cache.keys) {
            if (key.extras.isNotEmpty() || !key.key.startsWith(prefix)) {
                continue
            }
            val lastModified = key.key.substring(prefix.length).toLongOrNull() ?: continue
            if (newest != null && lastModified <= newest.lastModified) {
                continue
            }
            val bitmap = cache[key]?.bitmap ?: continue
            newest = CachedThumbnail(key, bitmap, lastModified)
        }
        return newest
    }

    /**
     * The file list's thumbnail of the remote file [path] in Coil's [diskCache], for when it is
     * not in the memory cache any more, e.g. after full images pushed it out. Reads only the small
     * stored copy (see [RemoteThumbnailDiskCache]), never the file. Blocks, so call it off the
     * main thread.
     */
    @OptIn(ExperimentalCoilApi::class)
    fun storedThumbnail(diskCache: DiskCache?, path: Path): CachedThumbnail? {
        val cache = diskCache ?: return null
        val key = RemoteThumbnailDiskCache.storedKey(path) ?: return null
        val lastModified = RemoteThumbnailDiskCache.lastModifiedMillisOf(key) ?: return null
        val bitmap = try {
            cache.openSnapshot(key)?.use { BitmapFactory.decodeFile(it.data.toFile().path) }
        } catch (e: IOException) {
            // Only a placeholder.
            null
        } ?: return null
        return CachedThumbnail(
            MemoryCache.Key("$path$KEY_SEPARATOR$lastModified"), bitmap, lastModified
        )
    }

    /**
     * A thumbnail found by [cachedThumbnail]: its memory cache [key], so Coil can use it as the
     * placeholder of the full image request, and its [bitmap].
     */
    class CachedThumbnail(
        val key: MemoryCache.Key,
        val bitmap: Bitmap,
        internal val lastModified: Long
    )

    private const val KEY_SEPARATOR = ':'

    /**
     * [displayed] has the EXIF orientation applied, as Coil decodes it. The large image view
     * rotates its preview like the image and mirrors the whole view, so it needs the stored
     * pixel orientation back: mirror first, then rotate back.
     *
     * @return [displayed] itself if nothing needs to change, otherwise a new bitmap.
     */
    fun toStoredOrientation(displayed: Bitmap, orientation: LargeImageOrientation): Bitmap {
        if (orientation.rotation == 0 && !orientation.isMirrored) {
            return displayed
        }
        val matrix = Matrix().apply {
            if (orientation.isMirrored) {
                postScale(-1f, 1f)
            }
            postRotate(-orientation.rotation.toFloat())
        }
        // A hardware bitmap cannot be the source of a transformed copy on every API level.
        val source = if (displayed.config == Bitmap.Config.HARDWARE) {
            displayed.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            displayed
        }
        val stored = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        if (source !== displayed && source !== stored) {
            source.recycle()
        }
        return stored
    }
}

/** The file list's thumbnails in Coil's disk cache, as the viewer reads them. */
internal interface StoredThumbnails {
    /** Whether [path] may have a stored thumbnail. Cheap, may be called on the main thread. */
    fun mayHave(path: Path): Boolean

    /** The stored thumbnail of [path], or null. Blocks. */
    fun read(context: Context, path: Path): ThumbnailPlaceholder.CachedThumbnail?

    object Default : StoredThumbnails {
        override fun mayHave(path: Path): Boolean = RemoteThumbnailDiskCache.storedKey(path) != null

        override fun read(context: Context, path: Path): ThumbnailPlaceholder.CachedThumbnail? =
            ThumbnailPlaceholder.storedThumbnail(context.imageLoader.diskCache, path)
    }
}

