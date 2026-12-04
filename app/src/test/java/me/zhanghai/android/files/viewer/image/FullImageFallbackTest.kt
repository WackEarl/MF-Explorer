/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import me.zhanghai.android.files.testing.TestJpegs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class FullImageFallbackTest {
    @Test
    fun aTypicalTallCropFitsWithoutSampling() {
        // 1676x5460 from issue 274: under the 100 MiB full-bitmap ceiling.
        assertEquals(1, FullImageFallback.sampleSize(1676, 5460))
    }

    @Test
    fun aHugeImageIsSampledToStayUnderTheBitmapLimit() {
        assertEquals(8, FullImageFallback.sampleSize(40000, 30000))
        assertTrue(
            FullImageFallback.sampledBytes(40000, 30000, 8) <= FullImageFallback.MAX_BITMAP_BYTES
        )
        assertTrue(
            FullImageFallback.sampledBytes(40000, 30000, 4) > FullImageFallback.MAX_BITMAP_BYTES
        )
    }

    @Test
    fun decodeReadsTheWholeImageAndCropsATile() {
        val jpeg = TestJpegs.encode(TestJpegs.quadrants(320, 240))
        val image = FullImageFallback.decode(jpeg, Bitmap.Config.ARGB_8888)

        assertEquals(320, image.sourceWidth)
        assertEquals(240, image.sourceHeight)
        assertEquals(1, image.sampleSize)
        val tile = FullImageFallback.decodeRegion(
            image, Rect(160, 0, 320, 120), 2, Bitmap.Config.ARGB_8888
        )
        assertEquals(80, tile.width)
        assertEquals(60, tile.height)
        val pixel = tile.getPixel(40, 30)
        assertTrue(Color.green(pixel) > 200 && Color.red(pixel) < 60 && Color.blue(pixel) < 60)
    }
}
