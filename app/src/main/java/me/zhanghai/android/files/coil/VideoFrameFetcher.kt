/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.os.Build
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.DecodeUtils
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.ImageRequest
import coil.request.Options
import coil.request.Parameters
import me.zhanghai.android.files.compat.getFrameAtTimeCompat
import me.zhanghai.android.files.compat.getScaledFrameAtTimeCompat
import me.zhanghai.android.files.util.withMediaMetadataRetriever
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class VideoFrameFetcher(
    private val options: Options,
    private val setDataSource: MediaMetadataRetriever.() -> Unit
) : Fetcher {
    override suspend fun fetch(): FetchResult =
        withMediaMetadataRetriever { retriever ->
            retriever.setDataSource()
            retriever.decodeVideoFrame(options)
        }

    abstract class Factory<T : Any> : Fetcher.Factory<T> {
        override fun create(data: T, options: Options, imageLoader: ImageLoader): Fetcher =
            VideoFrameFetcher(options) { setDataSource(data) }

        protected abstract fun MediaMetadataRetriever.setDataSource(data: T)
    }
}

/** Decodes the thumbnail frame from a retriever whose data source is already set. */
fun MediaMetadataRetriever.decodeVideoFrame(options: Options): DrawableResult {
    val rotation =
        extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
            ?.toIntOrNull() ?: 0
    var srcWidth: Int
    var srcHeight: Int
    when (rotation) {
        90, 270 -> {
            srcWidth =
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
            srcHeight =
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
        }
        else -> {
            srcWidth =
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    ?.toIntOrNull() ?: 0
            srcHeight =
                extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    ?.toIntOrNull() ?: 0
        }
    }
    val durationMillis =
        extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?.toLongOrNull() ?: 0L
    // 1/3 is the first percentage tried by totem-video-thumbnailer.
    // @see https://gitlab.gnome.org/GNOME/totem/-/blob/master/src/totem-video-thumbnailer.c#L543
    val framePercent = videoFramePercent(options.parameters)
    val frameMicros = TimeUnit.MICROSECONDS.convert(
        (framePercent * durationMillis).roundToLong(), TimeUnit.MILLISECONDS
    )
    val frameOption = videoFrameOption(options.parameters)
    val bitmapParams = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        MediaMetadataRetriever.BitmapParams().apply { preferredConfig = options.config }
    } else {
        null
    }
    val outBitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1
        && srcWidth > 0 && srcHeight > 0) {
        val dstWidth = options.size.widthPx(options.scale) { srcWidth }
        val dstHeight = options.size.heightPx(options.scale) { srcHeight }
        val rawScale = DecodeUtils.computeSizeMultiplier(
            srcWidth = srcWidth,
            srcHeight = srcHeight,
            dstWidth = dstWidth,
            dstHeight = dstHeight,
            scale = options.scale
        )
        val scale = if (options.allowInexactSize) {
            rawScale.coerceAtMost(1.0)
        } else {
            rawScale
        }
        val width = (scale * srcWidth).roundToInt()
        val height = (scale * srcHeight).roundToInt()
        getScaledFrameAtTimeCompat(
            frameMicros, frameOption, width, height, bitmapParams
        )
    } else {
        getFrameAtTimeCompat(frameMicros, frameOption, bitmapParams)?.also {
            srcWidth = it.width
            srcHeight = it.height
        }
    }
    val dstWidth = options.size.widthPx(options.scale) { srcWidth }
    val dstHeight = options.size.heightPx(options.scale) { srcHeight }
    val rawScale = DecodeUtils.computeSizeMultiplier(
        srcWidth = srcWidth,
        srcHeight = srcHeight,
        dstWidth = dstWidth,
        dstHeight = dstHeight,
        scale = options.scale
    )
    checkNotNull(outBitmap) { "Failed to decode frame at $frameMicros microseconds" }
    val scale = if (options.allowInexactSize) {
        rawScale.coerceAtMost(1.0)
    } else {
        rawScale
    }
    val width = (scale * srcWidth).roundToInt()
    val height = (scale * srcHeight).roundToInt()
    val isValidSize = if (options.allowInexactSize) {
        outBitmap.width <= width && outBitmap.height <= height
    } else {
        outBitmap.width == width && outBitmap.height == height
    }
    val isValidConfig = outBitmap.config?.isHardware != true || options.config.isHardware
    val bitmap = if (isValidSize && isValidConfig) {
        outBitmap
    } else {
        val config = options.config.toSoftware()
        createBitmap(width, height, config).applyCanvas {
            scale(scale.toFloat(), scale.toFloat())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            drawBitmap(outBitmap, 0f, 0f, paint)
            outBitmap.recycle()
        }
    }
    return DrawableResult(
        drawable = bitmap.toDrawable(options.context.resources),
        isSampled = scale < 1.0,
        dataSource = DataSource.DISK
    )
}

/**
 * The video frame parameters of coil-video, with the same keys, so requests keep working without
 * that module. The keys stay the same, so parameters set by existing code keep working.
 */

private const val VIDEO_FRAME_PERCENT_KEY = "coil#video_frame_percent"
private const val VIDEO_FRAME_OPTION_KEY = "coil#video_frame_option"

/** Sets the time of the frame to extract from a video, as a fraction of the duration. */
fun ImageRequest.Builder.videoFramePercent(framePercent: Double): ImageRequest.Builder {
    require(framePercent in 0.0..1.0) { "framePercent must be in the range [0.0, 1.0]." }
    return setParameter(VIDEO_FRAME_PERCENT_KEY, framePercent)
}

/** Sets how the frame is picked, one of the MediaMetadataRetriever.OPTION_* constants. */
fun ImageRequest.Builder.videoFrameOption(option: Int): ImageRequest.Builder {
    require(
        option == MediaMetadataRetriever.OPTION_PREVIOUS_SYNC ||
            option == MediaMetadataRetriever.OPTION_NEXT_SYNC ||
            option == MediaMetadataRetriever.OPTION_CLOSEST_SYNC ||
            option == MediaMetadataRetriever.OPTION_CLOSEST
    ) { "Invalid video frame option: $option." }
    return setParameter(VIDEO_FRAME_OPTION_KEY, option)
}

fun Parameters.videoFramePercent(): Double? = value(VIDEO_FRAME_PERCENT_KEY)

fun Parameters.videoFrameOption(): Int? = value(VIDEO_FRAME_OPTION_KEY)

/** The position of the frame to decode as a fraction of the duration, 1/3 unless set. */
internal fun videoFramePercent(parameters: Parameters): Double =
    parameters.videoFramePercent() ?: (1.0 / 3.0)

/** How the frame is picked, [MediaMetadataRetriever.OPTION_CLOSEST_SYNC] unless set. */
internal fun videoFrameOption(parameters: Parameters): Int =
    parameters.videoFrameOption() ?: MediaMetadataRetriever.OPTION_CLOSEST_SYNC
