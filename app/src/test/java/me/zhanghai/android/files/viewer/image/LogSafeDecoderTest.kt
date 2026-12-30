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
import java8.nio.file.NoSuchFileException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Review of #115 / #120: the large image view logs a decoder failure with its stack trace and
 * causes. What it gets must not name the file, while our listener still sees the failure.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class LogSafeDecoderTest {
    private val context = RuntimeEnvironment.getApplication()
    private val uri = Uri.parse("content://nobody/image.jpg")

    private val secretPath = "/mnt/user/private-share/holiday-2026/IMG_0042.jpg"
    private val secretHost = "nas.example.lan"

    /** What `Log.e(TAG, msg, e)` would print for [e]. */
    private fun logged(e: Throwable): String =
        StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString()

    private fun assertNoSecrets(text: String) {
        assertFalse(text, "private-share" in text)
        assertFalse(text, "IMG_0042" in text)
        assertFalse(text, secretHost in text)
    }

    private fun openFailure(): Exception =
        IOException("Cannot decode the image", NoSuchFileException("nfs://$secretHost$secretPath"))

    private fun failingRegionDecoder(failure: Exception) = object : ImageRegionDecoder {
        override fun init(context: Context, uri: Uri): Point = throw failure
        override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap = throw failure
        override fun isReady(): Boolean = true
        override fun recycle() {}
    }

    @Test
    fun theViewGetsARegionDecoderFailureWithoutPathOrHostAndTheListenerTheOriginal() {
        val failure = openFailure()
        val decoder = LogSafeRegionDecoder(failingRegionDecoder(failure))
        for (call in listOf<() -> Unit>(
            { decoder.init(context, uri) }, { decoder.decodeRegion(Rect(0, 0, 1, 1), 1) }
        )) {
            try {
                call()
                fail("Expected a failure")
            } catch (e: Exception) {
                assertNoSecrets(logged(e))
                assertTrue(logged(e), "NoSuchFileException" in logged(e))
                assertSame(failure, e.unwrapDecoderFailure())
            }
        }
    }

    @Test
    fun theViewGetsABitmapDecoderFailureWithoutPath() {
        val failure = openFailure()
        val decoder = LogSafeBitmapDecoder(object : ImageDecoder {
            override fun decode(context: Context, uri: Uri): Bitmap = throw failure
        })
        try {
            decoder.decode(context, uri)
            fail("Expected a failure")
        } catch (e: Exception) {
            assertNoSecrets(logged(e))
            assertSame(failure, e.unwrapDecoderFailure())
        }
    }

    @Test
    fun aStaleDecoderKeepsItsTypeWithARedactedCause() {
        val decoder = LogSafeRegionDecoder(
            failingRegionDecoder(StaleDecoderException(openFailure()))
        )
        try {
            decoder.init(context, uri)
            fail("Expected a failure")
        } catch (e: Exception) {
            assertTrue(e.toString(), e.unwrapDecoderFailure() is StaleDecoderException)
            assertNoSecrets(logged(e))
        }
    }

    /** The view catches no error of a region decoder's init(), so it would end the app. */
    @Test
    fun anOutOfMemoryErrorBecomesADecoderException() {
        val failure = OutOfMemoryError("test")
        val regionDecoder = LogSafeRegionDecoder(object : ImageRegionDecoder {
            override fun init(context: Context, uri: Uri): Point = throw failure
            override fun decodeRegion(sRect: Rect, sampleSize: Int): Bitmap = throw failure
            override fun isReady(): Boolean = true
            override fun recycle() = Unit
        })
        val bitmapDecoder = LogSafeBitmapDecoder(object : ImageDecoder {
            override fun decode(context: Context, uri: Uri): Bitmap = throw failure
        })
        for (call in listOf<() -> Unit>(
            { regionDecoder.init(context, uri) },
            { regionDecoder.decodeRegion(Rect(0, 0, 1, 1), 1) },
            { bitmapDecoder.decode(context, uri) }
        )) {
            val error = runCatching(call).exceptionOrNull()
            assertTrue("$error", error is RedactedDecoderException)
            val original = (error as RedactedDecoderException).original
            assertTrue("$original", original is IOException)
            assertSame(failure, original.cause)
        }
    }
}
