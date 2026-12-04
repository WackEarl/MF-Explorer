/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import coil.memory.MemoryCache
import coil.request.ImageRequest
import coil.size.Size
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.coil.PathAttributesKeyer

/**
 * The viewer's request for the full image, with the file list's thumbnail as its placeholder.
 *
 * The full image has its own memory cache key. Under the list's key, Coil would hand out the
 * cached thumbnail as the original size whenever it is not marked as sampled, which is the case
 * for a thumbnail decoded from the disk cache at its stored size.
 */
internal fun ImageRequest.Builder.fullImage(
    path: Path,
    attributes: BasicFileAttributes,
    timing: ViewerLoadTiming? = null,
    load: ViewerPageWindow.Load? = null
): ImageRequest.Builder =
    data(path to attributes)
        .size(Size.ORIGINAL)
        .memoryCacheKey(fullImageMemoryCacheKey(path, attributes))
        .placeholderMemoryCacheKey(ThumbnailPlaceholder.memoryCacheKey(path, attributes))
        .setParameter(VIEWER_IMAGE_PARAMETER, true)
        .apply {
            // Not part of the memory cache key: the parameter has no cache key.
            // Also when the debug log is off: the byte count is the progress of the stall timer.
            if (timing != null) {
                setParameter(VIEWER_TIMING_PARAMETER, timing)
            }
            if (load != null) {
                setParameter(VIEWER_LOAD_PARAMETER, load)
            }
        }

internal fun fullImageMemoryCacheKey(path: Path, attributes: BasicFileAttributes): MemoryCache.Key =
    MemoryCache.Key(PathAttributesKeyer.key(path, attributes), mapOf(FULL_IMAGE_EXTRA to "true"))

private const val FULL_IMAGE_EXTRA = "mfx#full_image"

/** Marks the viewer's request for the full image, so its remote read takes a viewer turn. */
internal const val VIEWER_IMAGE_PARAMETER = "mfx#viewer_image"

/** The [ViewerLoadTiming] of the page, if the debug log is on when the page starts loading. */
internal const val VIEWER_TIMING_PARAMETER = "mfx#viewer_timing"

/** The [ViewerPageWindow.Load] of the bind, cancelled when its page leaves the window. */
internal const val VIEWER_LOAD_PARAMETER = "mfx#viewer_load"
