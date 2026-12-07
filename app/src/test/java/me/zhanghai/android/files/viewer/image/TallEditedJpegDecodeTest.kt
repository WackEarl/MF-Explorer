/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import androidx.exifinterface.media.ExifInterface
import coil.decode.BitmapFactoryDecoder
import coil.decode.ImageSource
import coil.request.Options
import coil.size.Size
import kotlinx.coroutines.runBlocking
import okio.Buffer
import android.graphics.BitmapRegionDecoder
import android.graphics.Color
import android.net.Uri
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Proxy

/**
 * A synthetic JPEG with the structure of the edited photo of issue 274: 1676x5460, baseline,
 * 4:2:0, an ICC profile and an EXIF orientation of 0. The photo itself is not in the repository.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class TallEditedJpegDecodeTest {
    private val context = RuntimeEnvironment.getApplication()

    private val datedAttributes = Proxy.newProxyInstance(
        BasicFileAttributes::class.java.classLoader, arrayOf(BasicFileAttributes::class.java)
    ) { _, method, _ -> throw UnsupportedOperationException(method.name) } as BasicFileAttributes

    private val path = Proxy.newProxyInstance(
        Path::class.java.classLoader, arrayOf(Path::class.java)
    ) { proxy, method, args ->
        // The decode turn compares paths. Nothing else of the path may be touched.
        when (method.name) {
            "toString" -> "tall.jpg"
            "equals" -> proxy === args?.get(0)
            "hashCode" -> 1
            else -> throw AssertionError(method.name)
        }
    } as Path

    private val uri = Uri.parse("mfx-large-image:")

    private val jpeg = tallJpeg()

    @Test
    fun bitmapFactoryDecodesTheTallJpegFromBytes() {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, bounds)
        assertEquals(1676, bounds.outWidth)
        assertEquals(5460, bounds.outHeight)
        val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        assertTrue("BitmapFactory returned null", bitmap != null)
    }

    @Test
    fun theBaseLayerDecoderDecodesTheTallJpeg() {
        val decoder = PathImageBitmapDecoder(path) { ByteArrayInputStream(jpeg) }
        val bitmap = decoder.decode(context, uri)
        assertEquals(1676, bitmap.width)
        assertEquals(5460, bitmap.height)
    }

    @Test
    fun theRegionDecoderDecodesTheTallJpeg() {
        val decoder = PathImageRegionDecoder(path) { ByteArrayInputStream(jpeg) }
        val size = decoder.init(context, uri)
        assertEquals(1676, size.x)
        assertEquals(5460, size.y)
        val tile = decoder.decodeRegion(android.graphics.Rect(0, 0, 1676, 5460), 4)
        assertTrue(tile.width > 0 && tile.height > 0)
    }

    @Test
    fun theRegionDecoderFallsBackForTheTallJpeg() {
        val decoder = PathImageRegionDecoder(
            path, regionDecoderFactory = { null }, open = { ByteArrayInputStream(jpeg) }
        )
        val size = decoder.init(context, uri)
        assertEquals(1676, size.x)
        assertEquals(5460, size.y)
    }

    private fun coilDecode(bytes: ByteArray): Bitmap {
        val result = runBlocking {
            BitmapFactoryDecoder(
                ImageSource(Buffer().write(bytes), context),
                Options(context, size = Size.ORIGINAL)
            ).decode()
        }
        return (result.drawable as BitmapDrawable).bitmap
    }

    /**
     * The error line of rc2 is Coil's "BitmapFactory returned a null bitmap", so the Coil decoder
     * is checked on the same synthetic file, also after the bounds and EXIF reads it does first.
     */
    @Test
    fun coilDecodesTheTallJpegAtOriginalSize() {
        val bitmap = coilDecode(jpeg)
        assertEquals(1676, bitmap.width)
        assertEquals(5460, bitmap.height)
    }

    @Test
    fun theImageInfoOfTheTallJpegChoosesTheLargeImageView() {
        val info = readImageInfo(datedAttributes, "image/jpeg".asMimeType()) {
            Buffer().write(jpeg)
        }
        assertEquals(1676, info.width)
        assertEquals(5460, info.height)
        assertTrue(info.shouldUseLargeImageView)
        assertEquals(
            LargeImageOrientation.NORMAL.rotation, info.largeImageOrientation.rotation
        )
    }

    /** Bounds and EXIF through a peek, then the full decode from the same stream. */
    @Test
    fun aStreamReusedAfterTheBoundsAndExifReadsStillDecodes() {
        val source = Buffer().write(jpeg)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        assertEquals(1676, bounds.outWidth)
        val exifOrientation = ExifInterface(source.peek().inputStream()).getAttributeInt(
            ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL
        )
        assertTrue("orientation $exifOrientation", exifOrientation == 0 || exifOrientation == 1)
        val bitmap = source.inputStream().use { BitmapFactory.decodeStream(it) }
        assertTrue("BitmapFactory returned null", bitmap != null)
        assertEquals(5460, bitmap!!.height)
    }

    @Test
    fun theExifOrientationOfZeroIsReadWithoutAnError() {
        val orientation = ExifInterface(ByteArrayInputStream(jpeg))
            .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        assertTrue("orientation $orientation", orientation == 0 || orientation == 1)
    }

    companion object {
        fun tallJpeg(): ByteArray {
            val width = 1676
            val height = 5460
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val row = IntArray(width)
            for (y in 0 until height) {
                for (x in 0 until width) {
                    row[x] = Color.rgb(x * 255 / width, y * 255 / height, 128)
                }
                bitmap.setPixels(row, 0, width, 0, y, width, 1)
            }
            val encoded = ByteArrayOutputStream().also {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it)
            }.toByteArray()
            return withSegments(encoded)
        }

        private fun withSegments(jpeg: ByteArray): ByteArray {
            val exif = exifOrientation(0)
            val icc = iccProfile()
            return jpeg.copyOfRange(0, 2) + exif + icc + jpeg.copyOfRange(2, jpeg.size)
        }

        /**
         * Big-endian TIFF with the orientation stored as LONG, as in the edited photo of issue
         * 274 (EXIF normally stores it as SHORT).
         */
        private fun exifOrientation(value: Int): ByteArray {
            val tiff = byteArrayOf('M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8)
            val count = byteArrayOf(0, 1)
            val entry = byteArrayOf(
                0x01, 0x12, // orientation
                0, 4, // LONG
                0, 0, 0, 1,
                0, 0, 0, value.toByte()
            )
            val next = byteArrayOf(0, 0, 0, 0)
            val payload = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff + count + entry + next
            val length = payload.size + 2
            return byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()) + payload
        }

        private fun iccProfile(): ByteArray {
            val header = "ICC_PROFILE\u0000".toByteArray(Charsets.US_ASCII) + byteArrayOf(1, 1)
            val body = ByteArray(128) // minimal profile header placeholder
            val payload = header + body
            val length = payload.size + 2
            return byteArrayOf(0xFF.toByte(), 0xE2.toByte(), (length shr 8).toByte(), length.toByte()) + payload
        }
    }
}
