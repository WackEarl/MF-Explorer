/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.net.Uri
import java8.nio.file.Path
import me.zhanghai.android.files.testing.TestJpegs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.IOException
import java.lang.reflect.Proxy

/** The large image view reads the file itself, never through a proxy file descriptor. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PathImageRegionDecoderTest {
    private val context = RuntimeEnvironment.getApplication()

    private val path = Proxy.newProxyInstance(
        Path::class.java.classLoader, arrayOf(Path::class.java)
    ) { proxy, method, args ->
        // The decode turn compares paths. Nothing else of the path may be touched.
        when (method.name) {
            "toString" -> "image.jpg"
            "equals" -> proxy === args?.get(0)
            "hashCode" -> 1
            else -> throw AssertionError(method.name)
        }
    } as Path

    // Not served by anyone: a decoder that opened the URI would fail.
    private val uri = Uri.parse("content://nobody/image.jpg")

    private val jpeg = TestJpegs.encode(TestJpegs.quadrants(320, 240))

    private class TrackingStream(bytes: ByteArray) : ByteArrayInputStream(bytes) {
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    /** Review of #115: the message must not carry the path, the view logs it. */
    @Test
    fun anUndecodableFileFailsWithoutItsPathInTheMessage() {
        val secret = Proxy.newProxyInstance(
            Path::class.java.classLoader, arrayOf(Path::class.java)
        ) { proxy, method, args ->
            when (method.name) {
                "toString" -> "/mnt/private-share/IMG_0042.jpg"
                "hashCode" -> 42
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError(method.name)
            }
        } as Path
        val decoder = PathImageRegionDecoder(secret) {
            ByteArrayInputStream("not an image".toByteArray())
        }
        try {
            decoder.init(context, uri)
            org.junit.Assert.fail("Expected IOException")
        } catch (e: IOException) {
            val text = generateSequence<Throwable>(e) { it.cause }.joinToString { it.toString() }
            assertFalse(text, "private-share" in text || "IMG_0042" in text)
        }
    }

    /** #130 B2: a page released twice, e.g. on leaving the viewer, writes one tiles line. */
    @Test
    fun recyclingTwiceWritesTheTilesLineOnce() {
        val lines = mutableListOf<String>()
        val decoder = PathImageRegionDecoder(path) { ByteArrayInputStream(jpeg) }
        decoder.timing = ViewerLoadTiming(
            fileName = { "image.jpg" }, source = { "local" }, preload = false, enabled = true,
            sink = { lines += it }
        )
        decoder.init(context, uri)
        decoder.decodeRegion(Rect(0, 0, 160, 120), 1)
        decoder.decodeRegion(Rect(160, 0, 320, 120), 2)

        decoder.recycle()
        decoder.recycle()

        val tiles = lines.filter { " tiles " in it }
        assertEquals(lines.toString(), 1, tiles.size)
        assertTrue(tiles.single(), " regions=2 " in tiles.single())
        assertTrue(tiles.single(), " sample1=1 " in tiles.single())
    }

    @Test
    fun readsThePathAndClosesItsStream() {
        val opened = mutableListOf<Path>()
        val stream = TrackingStream(jpeg)
        val decoder = PathImageRegionDecoder(path) { opened.add(it); stream }

        val size = decoder.init(context, uri)

        assertEquals(1, opened.size)
        assertSame(path, opened.single())
        assertEquals(320, size.x)
        assertEquals(240, size.y)
        assertTrue(stream.closed)
        assertTrue(decoder.isReady)
        val tile = decoder.decodeRegion(Rect(160, 0, 320, 120), 2)
        assertEquals(80, tile.width)
        assertEquals(60, tile.height)
        // The top right quadrant, which is green.
        val pixel = tile.getPixel(40, 30)
        assertTrue(Color.green(pixel) > 200 && Color.red(pixel) < 60 && Color.blue(pixel) < 60)
    }

    @Test
    fun aRecycledDecoderIsNotReadyAndRefusesTiles() {
        val decoder = PathImageRegionDecoder(path) { ByteArrayInputStream(jpeg) }
        decoder.init(context, uri)

        decoder.recycle()

        assertFalse(decoder.isReady)
        val error = runCatching { decoder.decodeRegion(Rect(0, 0, 10, 10), 1) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun anOpenErrorIsThrownForTheViewToShow() {
        val failure = IOException("share offline")
        val decoder = PathImageRegionDecoder(path) { throw failure }

        val error = runCatching { decoder.init(context, uri) }.exceptionOrNull()

        assertSame(failure, error)
        assertFalse(decoder.isReady)
    }

    @Test
    fun fallsBackToAFullDecodeWhenTheRegionDecoderCannotOpenTheFile() {
        val decoder = PathImageRegionDecoder(path, regionDecoderFactory = { null }, open = { ByteArrayInputStream(jpeg) })

        val size = decoder.init(context, uri)

        assertEquals(320, size.x)
        assertEquals(240, size.y)
        assertTrue(decoder.isReady)
        val tile = decoder.decodeRegion(Rect(160, 0, 320, 120), 2)
        assertEquals(80, tile.width)
        assertEquals(60, tile.height)
        val pixel = tile.getPixel(40, 30)
        assertTrue(Color.green(pixel) > 200 && Color.red(pixel) < 60 && Color.blue(pixel) < 60)
    }

    @Test
    fun aRecycledFallbackDecoderIsNotReadyAndRefusesTiles() {
        val decoder = PathImageRegionDecoder(path, regionDecoderFactory = { null }, open = { ByteArrayInputStream(jpeg) })
        decoder.init(context, uri)

        decoder.recycle()

        assertFalse(decoder.isReady)
        val error = runCatching { decoder.decodeRegion(Rect(0, 0, 10, 10), 1) }.exceptionOrNull()
        assertTrue(error is IllegalStateException)
    }

    @Test
    fun aTileThatFailsIsCroppedFromASampledFullDecode() {
        val decoder = PathImageRegionDecoder(
            path,
            decodeTile = { _, _, _ -> throw RuntimeException("tile failed") },
            open = { ByteArrayInputStream(jpeg) }
        )
        decoder.init(context, uri)

        val tile = decoder.decodeRegion(Rect(160, 0, 320, 120), 2)

        assertEquals(80, tile.width)
        assertEquals(60, tile.height)
        val pixel = tile.getPixel(40, 30)
        assertTrue(Color.green(pixel) > 200 && Color.red(pixel) < 60 && Color.blue(pixel) < 60)
    }

    /** R6: the fallback of a failed tile uses the bytes read in init, not a second read. */
    @Test
    fun aTileFailureIsCroppedFromTheBytesReadInInitWithoutReadingAgain() {
        var opens = 0
        val decoder = PathImageRegionDecoder(
            path,
            decodeTile = { _, _, _ -> throw RuntimeException("tile failed") },
            open = {
                opens++
                if (opens == 1) ByteArrayInputStream(jpeg) else throw IOException("share offline")
            }
        )
        decoder.init(context, uri)

        val tile = decoder.decodeRegion(Rect(0, 0, 10, 10), 1)

        assertEquals(10, tile.width)
        assertEquals(10, tile.height)
        assertEquals(1, opens)
    }

    @Test
    fun aFailedRegionDecoderDoesNotHideAnOpenError() {
        val failure = IOException("share offline")
        val decoder = PathImageRegionDecoder(path, regionDecoderFactory = { null }, open = { throw failure })

        val error = runCatching { decoder.init(context, uri) }.exceptionOrNull()

        assertSame(failure, error)
        assertFalse(decoder.isReady)
    }

    @Test
    fun aFileAboveTheHeapLimitFailsInInitBeforeItIsRead() {
        val decoder = PathImageRegionDecoder(path) { throw AssertionError("must not be opened") }
        decoder.fileSize = 2_000
        decoder.maxFileBytes = 1_000
        decoder.bytesCache = ViewerFileBytesCache()
        decoder.largeFiles = null

        val error = runCatching { decoder.init(context, uri) }.exceptionOrNull()

        assertTrue("$error", error is ImageTooLargeException)
        assertFalse(decoder.isReady)
    }

    @Test
    fun aKnownSizeIsReadIntoOneExactArray() {
        val decoder = PathImageRegionDecoder(path) { ByteArrayInputStream(jpeg) }
        decoder.fileSize = jpeg.size.toLong()

        assertEquals(Point(320, 240), decoder.init(context, uri))
    }
}
