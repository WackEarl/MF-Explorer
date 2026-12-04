/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import java.io.IOException

/**
 * A full-image decode used when [android.graphics.BitmapRegionDecoder] cannot open the file,
 * for example a JPEG that other apps can show. The bitmap is sampled so that it stays within
 * the same 100 MiB limit as [ImageInfo.shouldUseLargeImageView].
 */
internal object FullImageFallback {
    // Same ceiling as ImageInfo: RecordingCanvas#MAX_BITMAP_SIZE.
    const val MAX_BITMAP_BYTES = 100L * 1024 * 1024

    fun sampleSize(width: Int, height: Int, maxBytes: Long = MAX_BITMAP_BYTES): Int {
        if (width <= 0 || height <= 0) {
            return 1
        }
        var sample = 1
        while (sampledBytes(width, height, sample) > maxBytes) {
            sample *= 2
        }
        return sample
    }

    fun sampledBytes(width: Int, height: Int, sampleSize: Int): Long {
        val w = (width / sampleSize).coerceAtLeast(1)
        val h = (height / sampleSize).coerceAtLeast(1)
        return w.toLong() * h * 4
    }

    @Throws(IOException::class)
    fun decode(bytes: ByteArray, preferredConfig: Bitmap.Config): FallbackImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        if (width <= 0 || height <= 0) {
            throw IOException("Cannot decode image bounds")
        }
        val sample = sampleSize(width, height)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = preferredConfig
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            ?: throw IOException("Cannot decode image")
        return FallbackImage(bitmap, sample, width, height)
    }

    fun decodeRegion(
        image: FallbackImage,
        sourceRect: Rect,
        sampleSize: Int,
        config: Bitmap.Config
    ): Bitmap {
        val bitmap = image.bitmap
        val bitmapSample = image.sampleSize
        val left = (sourceRect.left / bitmapSample).coerceIn(0, bitmap.width)
        val top = (sourceRect.top / bitmapSample).coerceIn(0, bitmap.height)
        val right = ((sourceRect.right + bitmapSample - 1) / bitmapSample)
            .coerceIn(left + 1, bitmap.width)
        val bottom = ((sourceRect.bottom + bitmapSample - 1) / bitmapSample)
            .coerceIn(top + 1, bitmap.height)
        val outWidth = (sourceRect.width() / sampleSize).coerceAtLeast(1)
        val outHeight = (sourceRect.height() / sampleSize).coerceAtLeast(1)
        if (right - left == outWidth && bottom - top == outHeight) {
            val cropped = Bitmap.createBitmap(bitmap, left, top, outWidth, outHeight)
            if (cropped.config == config) {
                return cropped
            }
            val converted = cropped.copy(config, false)
            if (converted !== cropped) {
                cropped.recycle()
            }
            return converted
        }
        val out = Bitmap.createBitmap(outWidth, outHeight, config)
        Canvas(out).drawBitmap(
            bitmap,
            Rect(left, top, right, bottom),
            Rect(0, 0, outWidth, outHeight),
            FILTER_PAINT
        )
        return out
    }

    private val FILTER_PAINT = Paint(Paint.FILTER_BITMAP_FLAG)

    class FallbackImage(
        val bitmap: Bitmap,
        val sampleSize: Int,
        val sourceWidth: Int,
        val sourceHeight: Int
    ) {
        fun recycle() {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }
}
