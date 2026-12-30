/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.ImageDecoder
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java.io.IOException
import java.io.InputStream

/**
 * Decodes the large image view's base layer from [path] itself, ignoring the URI the view passes
 * in.
 *
 * The view uses a region decoder only for tiles. When the whole image fits into one bitmap, it
 * drops that decoder and loads the base layer with its bitmap decoder, which opens the URI
 * through the content resolver. The URI we give the view is a dummy (`mfx-large-image:`) with no
 * provider, so that load fails with "No content provider" even when the file itself can be
 * decoded. Reading [path] here never opens that URI.
 *
 * The bitmap is sampled so that it stays within the same 100 MiB limit as the tile fallback.
 * An open error of the file itself is thrown as it is, so a share that is offline stays an error.
 */
internal class PathImageBitmapDecoder(
    private val path: Path,
    private val isCurrent: () -> Boolean = { true },
    private val open: ((Path) -> InputStream)? = null
) : ImageDecoder {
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

    /** The attributes the file's bytes are cached under, see [PathImageRegionDecoder.attributes]. */
    @Volatile
    var attributes: BasicFileAttributes? = null

    /** The size of the file, see [PathImageRegionDecoder.fileSize]. */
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

    @Throws(Exception::class)
    override fun decode(context: Context, uri: Uri): Bitmap {
        if (!isCurrent()) {
            throw StaleDecoderException(null)
        }
        val bytes = bytesCache.getOrRead(path, attributes) {
            readViewerFile(
                path, attributes, largeFiles, timing, fileSize, maxFileBytes
            ) { offset ->
                openStream(path, offset)
            }
        }
        if (!isCurrent()) {
            throw StaleDecoderException(null)
        }
        val decode = {
            if (!isCurrent()) {
                throw StaleDecoderException(null)
            }
            try {
                FullImageFallback.decode(bytes, bitmapConfig)
            } catch (e: IOException) {
                throw IOException("Cannot decode the image", e)
            }
        }
        val priority = decodePriority
        val image = if (priority != null) {
            priority.inTurnBlocking(path, timing, isCurrent, decode)
        } else {
            decode()
        }
        if (!isCurrent()) {
            image.recycle()
            throw StaleDecoderException(null)
        }
        return image.bitmap
    }
}
