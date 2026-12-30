/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import com.davemorrissey.labs.subscaleview.decoder.ImageDecoder
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import me.zhanghai.android.files.util.LogRedaction
import java.io.IOException

/**
 * The large image view logs every decoder failure itself with [android.util.Log.e], stack trace
 * and causes included, before it calls our listener. A failure of opening the file usually names
 * its path, so the view gets [RedactedDecoderException] instead: its text and causes are
 * redacted, and [RedactedDecoderException.original] keeps the failure for our own handling, see
 * [unwrapDecoderFailure]. A [StaleDecoderException] keeps its type, with a redacted cause.
 */
internal class LogSafeRegionDecoder(private val decoder: ImageRegionDecoder) : ImageRegionDecoder {
    override fun init(context: Context, uri: Uri): Point = logSafe { decoder.init(context, uri) }

    override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap =
        logSafe { decoder.decodeRegion(sRect, sampleSize) }

    override fun isReady(): Boolean = decoder.isReady()

    override fun recycle() {
        decoder.recycle()
    }
}

/** [LogSafeRegionDecoder] for the view's bitmap decoder of the base layer. */
internal class LogSafeBitmapDecoder(internal val decoder: ImageDecoder) : ImageDecoder {
    override fun decode(context: Context, uri: Uri): Bitmap = logSafe { decoder.decode(context, uri) }
}

/** A decoder failure as the large image view gets it, so it logs no path. */
internal class RedactedDecoderException(val original: Exception) :
    Exception("Cannot decode the image", LogRedaction.copyForLog(original)) {
    init {
        stackTrace = original.stackTrace
    }
}

/** The failure a decoder threw, for a listener of the large image view. */
internal fun Exception.unwrapDecoderFailure(): Exception =
    (this as? RedactedDecoderException)?.original ?: this

/**
 * Runs [block] of a decoder, and throws its failure as the view may log it. The view does not
 * catch an [OutOfMemoryError] of [ImageRegionDecoder.init], so it becomes a failure as well.
 */
internal inline fun <T> logSafe(block: () -> T): T =
    try {
        block()
    } catch (e: StaleDecoderException) {
        throw if (e.cause == null) e else StaleDecoderException(LogRedaction.copyForLog(e.cause!!))
    } catch (e: RedactedDecoderException) {
        throw e
    } catch (e: Exception) {
        throw RedactedDecoderException(e)
    } catch (e: OutOfMemoryError) {
        throw RedactedDecoderException(IOException("Out of memory while decoding the image", e))
    }
