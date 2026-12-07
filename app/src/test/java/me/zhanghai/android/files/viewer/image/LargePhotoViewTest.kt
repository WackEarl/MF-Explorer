/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.testing.TestJpegs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Camera photos go to the large image view: it keeps a sampled base layer instead of a bitmap of
 * the full size, and zooming in still shows every pixel of the file, decoded as tiles. A page that
 * is bound again does not read the remote file again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LargePhotoViewTest {
    private val context = RuntimeEnvironment.getApplication()

    private val path = Proxy.newProxyInstance(
        Path::class.java.classLoader, arrayOf(Path::class.java)
    ) { proxy, method, args ->
        // The decode turn compares paths. Nothing else of the path may be touched.
        when (method.name) {
            "toString" -> "photo.jpg"
            "equals" -> proxy === args?.get(0)
            "hashCode" -> 1
            else -> throw AssertionError(method.name)
        }
    } as Path

    private val uri = Uri.parse("content://nobody/photo.jpg")

    private fun attributes(size: Long): BasicFileAttributes =
        Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "size" -> size
                "lastModifiedTime" -> FileTime.from(1_000, TimeUnit.MILLISECONDS)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BasicFileAttributes

    private fun info(width: Int, height: Int, mimeType: String) =
        ImageInfo(attributes(0), width, height, mimeType.asMimeType(), LargeImageOrientation.NORMAL)

    @Test
    fun aTwelveMegapixelJpegGoesToTheLargeView() {
        assertTrue(info(4032, 3024, "image/jpeg").shouldUseLargeImageView)
        assertTrue(info(3024, 4032, "image/jpeg").shouldUseLargeImageView)
        assertTrue(info(4672, 7008, "image/jpeg").shouldUseLargeImageView)
    }

    @Test
    fun smallerJpegsAndOtherFormatsStayInTheNormalView() {
        assertFalse(info(2048, 2048, "image/jpeg").shouldUseLargeImageView)
        assertFalse(info(1920, 1080, "image/jpeg").shouldUseLargeImageView)
        // An animated WebP or GIF would lose its animation in the large view.
        assertFalse(info(4032, 3024, "image/webp").shouldUseLargeImageView)
        assertFalse(info(4032, 3024, "image/gif").shouldUseLargeImageView)
        assertFalse(info(4032, 3024, "image/png").shouldUseLargeImageView)
    }

    @Test
    fun zoomedInTilesHaveEveryPixelOfTheFile() {
        val jpeg = TestJpegs.encode(TestJpegs.quadrants(4032, 3024, noise = true))
        val full = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        val decoder = PathImageRegionDecoder(path) { ByteArrayInputStream(jpeg) }
        val size = decoder.init(context, uri)
        assertEquals(4032, size.x)
        assertEquals(3024, size.y)

        // Fully zoomed in, the view asks for tiles at sample size 1: one pixel per file pixel.
        val region = Rect(2000, 1500, 2256, 1756)
        val tile = decoder.decodeRegion(region, 1)

        assertEquals(256, tile.width)
        assertEquals(256, tile.height)
        // Same pixels as the full-size decode, up to the rounding of the JPEG decoder at the
        // edge of a region.
        var maxDifference = 0
        for (y in 0 until 256 step 3) {
            for (x in 0 until 256 step 3) {
                val a = tile.getPixel(x, y)
                val b = full.getPixel(region.left + x, region.top + y)
                maxDifference = maxOf(
                    maxDifference, abs(Color.red(a) - Color.red(b)),
                    abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b))
                )
            }
        }
        assertTrue("largest channel difference $maxDifference", maxDifference <= 8)
        decoder.recycle()
    }

    @Test
    fun theLargeViewZoomsInToAtLeastOneScreenPixelPerFilePixel() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val binding = ImageViewerItemBinding.inflate(
            LayoutInflater.from(activity), FrameLayout(activity), false
        )

        assertTrue("max scale ${binding.largeImage.maxScale}", binding.largeImage.maxScale >= 1f)
    }

    @Test
    fun aPageBoundAgainDecodesFromTheCachedBytesWithoutReadingTheFile() {
        val jpeg = TestJpegs.encode(TestJpegs.quadrants(640, 480))
        val attributes = attributes(jpeg.size.toLong())
        val cache = ViewerFileBytesCache(maxBytes = 1024 * 1024, maxEntryBytes = 1024 * 1024)
        var opens = 0
        fun newDecoder() = PathImageRegionDecoder(path) {
            opens++
            ByteArrayInputStream(jpeg)
        }.apply {
            this.attributes = attributes
            bytesCache = cache
        }

        val first = newDecoder()
        first.init(context, uri)
        first.recycle()
        // Bound again, e.g. after RecyclerView recycled the holder: a new decoder.
        val again = newDecoder()
        val size = again.init(context, uri)

        assertEquals(1, opens)
        assertEquals(640, size.x)
        assertEquals(320, again.decodeRegion(Rect(0, 0, 640, 480), 2).width)
        again.recycle()
    }

    @Test
    fun theBaseLayerDecoderUsesTheSameCachedBytes() {
        val jpeg = TestJpegs.encode(TestJpegs.quadrants(640, 480))
        val attributes = attributes(jpeg.size.toLong())
        val cache = ViewerFileBytesCache(maxBytes = 1024 * 1024, maxEntryBytes = 1024 * 1024)
        var opens = 0
        val open: (Path) -> java.io.InputStream = {
            opens++
            ByteArrayInputStream(jpeg)
        }
        PathImageRegionDecoder(path, open = open).apply {
            this.attributes = attributes
            bytesCache = cache
        }.init(context, uri)

        val bitmap = PathImageBitmapDecoder(path, open = open).apply {
            this.attributes = attributes
            bytesCache = cache
        }.decode(context, uri)

        assertEquals(1, opens)
        assertEquals(640, bitmap.width)
    }
}
