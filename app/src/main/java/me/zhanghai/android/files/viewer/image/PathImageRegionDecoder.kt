/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.write

/**
 * Decodes the large image view's tiles from [path] itself, ignoring the URI the view passes in.
 *
 * The view's own decoder opens a content URI of our file provider. For a remote file, that is a
 * proxy file descriptor served by the system's AppFuse, and its open and close wait in vold under
 * a lock that is shared by the whole system. An open or unmount that hangs there survives the app
 * process. The system service watchdog then restarts the device, and until it does, no app
 * process can start. Swiping on from a large image closes its descriptor and opens the next one
 * right away, which is the pattern that hung. Reading the file here never makes a proxy
 * descriptor.
 *
 * Like the view's decoder for a content URI, [BitmapRegionDecoder] copies the stream into memory.
 * It is closed right after.
 *
 * If the region decoder cannot open the file, the whole image is decoded with sampling and
 * tiles are cropped from that bitmap, so a JPEG other apps can show is not left as an error page.
 */
internal class PathImageRegionDecoder(
    private val path: Path,
    private val regionDecoderFactory: (InputStream) -> BitmapRegionDecoder? = ::newRegionDecoder,
    private val decodeTile: (BitmapRegionDecoder, Rect, BitmapFactory.Options) -> Bitmap? =
        { decoder, rect, options -> decoder.decodeRegion(rect, options) },
    private val open: ((Path) -> InputStream)? = null
) : ImageRegionDecoder {
    /** Whether the view still shows this image. Set by the adapter for each bind. */
    @Volatile
    var isCurrent: () -> Boolean = { true }

    /**
     * Opens the file at an offset, which is not 0 for a read that continues a cancelled one. A
     * remote file is read in a turn of the viewer, the selected image first.
     */
    private val openStream: (Path, Long) -> InputStream = { path, offset ->
        if (open != null) {
            open.invoke(path).also { it.skipFully(offset) }
        } else {
            if (path.isRemotePathSafe) {
                ViewerReadPriority.shared.openBlocking(path, timing, isCurrent) {
                    path.newInputStreamAt(offset)
                }
            } else {
                path.newInputStreamAt(offset)
            }.let {
                ViewerSwipeWindow.shared.cancellable(it, ViewerSwipeWindow.shared.readFor(path))
            }
        }
    }

    /** Timing of the viewer load, if the debug log is on when the page starts loading. */
    @Volatile
    var timing: ViewerLoadTiming? = null

    /**
     * The attributes the file's bytes are cached under, so a later bind of the page does not
     * read the file again. Null keeps them out of [bytesCache], e.g. for a local file.
     */
    @Volatile
    var attributes: BasicFileAttributes? = null

    /** The size of the file, also of one that is not cached. Null or 0 if it is not known. */
    @Volatile
    var fileSize: Long? = null

    internal var bytesCache = ViewerFileBytesCache.shared

    /** Keeps the bytes of a file too large for [bytesCache] on disk, also of a cancelled read. */
    internal var largeFiles: ViewerLargeFileCache? = ViewerLargeFileCache.shared

    /** A file known to be larger than this is not read, see [ImageTooLargeException]. */
    internal var maxFileBytes: Long = maxViewerFileBytes()

    /** One image decodes at a time, the selected one first. Null decodes without a turn. */
    internal var decodePriority: ViewerReadPriority? = ViewerReadPriority.decodes

    // The view's own default is RGB_565, which shows banding in skies and other gradients. A
    // photo that the normal view would show with Coil in ARGB_8888 must not look worse here.
    private val bitmapConfig =
        SubsamplingScaleImageView.getPreferredBitmapConfig() ?: Bitmap.Config.ARGB_8888
    private val lock = ReentrantReadWriteLock(true)
    private var decoder: BitmapRegionDecoder? = null
    private var fallback: FullImageFallback.FallbackImage? = null
    @Volatile
    private var recycled = false

    // Tiles decoded for this image, written as one line of the debug log when it is recycled.
    private val regions = AtomicInteger()
    private val fullSizeRegions = AtomicInteger()
    private val regionNanos = AtomicLong()

    /** The file as read in [init], for the fallback of a tile that fails later. */
    private var fileBytes: ByteArray? = null

    private fun checkCurrent() {
        if (recycled || !isCurrent()) {
            throw StaleDecoderException(null)
        }
    }

    @Throws(IOException::class)
    override fun init(context: Context, uri: Uri): Point {
        // An open error of the file itself is thrown as it is. A region decoder that cannot
        // read a file other apps can show falls back to a sampled full-image decode.
        // The file is read once and kept, so a tile that fails later is cropped from a full
        // decode of these bytes without reading the file again, which on a remote share would
        // be a network read inside decodeRegion().
        val bytes = bytesCache.getOrRead(path, attributes) {
            readViewerFile(
                path, attributes, largeFiles, timing, fileSize, maxFileBytes
            ) { offset ->
                openStream(path, offset)
            }
        }
        checkCurrent()
        lock.write { fileBytes = bytes }
        return inDecodeTurn {
            checkCurrent()
            val region = try {
                regionDecoderFactory(ByteArrayInputStream(bytes))
            } catch (_: IOException) {
                null
            }
            if (region != null) {
                lock.write { this.decoder = region }
                return@inDecodeTurn Point(region.width, region.height)
            }
            val image = try {
                FullImageFallback.decode(bytes, bitmapConfig)
            } catch (e: IOException) {
                throw IOException("Cannot decode the image", e)
            }
            lock.write { fallback = image }
            Point(image.sourceWidth, image.sourceHeight)
        }
    }

    /**
     * Runs [block] in a decode turn of [path]. Waited for outside [lock], so that recycle() on
     * the main thread never waits for another image's decode.
     */
    private fun <T> inDecodeTurn(block: () -> T): T {
        val priority = decodePriority ?: return block()
        return priority.inTurnBlocking(path, timing, { !recycled && isCurrent() }, block)
    }

    override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap = inDecodeTurn {
        decodeRegionTimed(sRect, sampleSize)
    }

    private fun decodeRegionTimed(sRect: Rect, sampleSize: Int): Bitmap {
        val start = System.nanoTime()
        try {
            return decodeRegionUntimed(sRect, sampleSize)
        } finally {
            regionNanos.addAndGet(System.nanoTime() - start)
            regions.incrementAndGet()
            if (sampleSize == 1) {
                fullSizeRegions.incrementAndGet()
            }
        }
    }

    private fun decodeRegionUntimed(sRect: Rect, sampleSize: Int): Bitmap {
        val direct = lock.read { decodeWithCurrent(sRect, sampleSize) }
        if (direct != null) {
            return direct
        }
        // The region decoder opened the file, but this tile failed. Crop the tile from a
        // sampled full-image decode instead, so the base layer is not an error page.
        // An open error while reading the file again is thrown as it is.
        switchToFallback()
        return lock.read {
            decodeWithCurrent(sRect, sampleSize)
                ?: throw RuntimeException("Cannot decode a region of the image")
        }
    }

    private fun decodeWithCurrent(sRect: Rect, sampleSize: Int): Bitmap? {
        val fallback = fallback
        if (fallback != null) {
            if (fallback.bitmap.isRecycled) {
                throw IllegalStateException("Cannot decode region after decoder has been recycled")
            }
            return FullImageFallback.decodeRegion(fallback, sRect, sampleSize, bitmapConfig)
        }
        val decoder = decoder?.takeUnless { it.isRecycled }
            ?: throw IllegalStateException("Cannot decode region after decoder has been recycled")
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = bitmapConfig
        }
        return try {
            decodeTile(decoder, sRect, options)
        } catch (e: Exception) {
            if (e is IllegalStateException) {
                throw e
            }
            null
        }
    }

    private fun switchToFallback() {
        lock.write {
            if (recycled) {
                throw IllegalStateException("Cannot decode region after decoder has been recycled")
            }
            if (fallback != null) {
                return
            }
            decoder?.recycle()
            decoder = null
        }
        val bytes = lock.read { fileBytes } ?: readViewerFile(
            path, attributes, largeFiles, timing, fileSize, maxFileBytes
        ) { offset ->
            openStream(path, offset)
        }
        val image = try {
            FullImageFallback.decode(bytes, bitmapConfig)
        } catch (e: IOException) {
            throw IOException("Cannot decode the image", e)
        }
        lock.write {
            if (recycled || fallback != null) {
                image.recycle()
                if (recycled) {
                    throw IllegalStateException(
                        "Cannot decode region after decoder has been recycled"
                    )
                }
            } else {
                fallback = image
            }
        }
    }

    override fun isReady(): Boolean = lock.read {
        fallback?.bitmap?.isRecycled == false || decoder?.isRecycled == false
    }

    override fun recycle() {
        val usedFallback = lock.read { fallback != null }
        timing?.writeTiles(
            regions.getAndSet(0), regionNanos.getAndSet(0), fullSizeRegions.getAndSet(0),
            usedFallback
        )
        lock.write {
            recycled = true
            decoder?.recycle()
            decoder = null
            fallback?.recycle()
            fallback = null
            fileBytes = null
        }
    }
}

private fun newRegionDecoder(inputStream: InputStream): BitmapRegionDecoder? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        BitmapRegionDecoder.newInstance(inputStream)
    } else {
        @Suppress("DEPRECATION")
        BitmapRegionDecoder.newInstance(inputStream, false)
    }
