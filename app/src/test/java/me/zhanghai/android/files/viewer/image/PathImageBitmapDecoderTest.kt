/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.graphics.Color
import android.net.Uri
import java8.nio.file.Path
import me.zhanghai.android.files.testing.TestJpegs
import org.junit.Assert.assertEquals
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

/**
 * The large image view's base layer is decoded by its bitmap decoder from the URI it was given.
 * That URI is the dummy scheme mfx-large-image:, which no content provider serves.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class PathImageBitmapDecoderTest {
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

    // The scheme the view is given. Opening it through the content resolver fails.
    private val uri = Uri.parse("mfx-large-image:")

    private val jpeg = TestJpegs.encode(TestJpegs.quadrants(320, 240))

    @Test
    fun decodesThePathWhenTheUriIsTheDummyScheme() {
        val opened = mutableListOf<Path>()
        val decoder = PathImageBitmapDecoder(path) { opened.add(it); ByteArrayInputStream(jpeg) }

        val bitmap = decoder.decode(context, uri)

        assertEquals(1, opened.size)
        assertSame(path, opened.single())
        assertEquals(320, bitmap.width)
        assertEquals(240, bitmap.height)
        val pixel = bitmap.getPixel(240, 60)
        assertTrue(Color.green(pixel) > 200 && Color.red(pixel) < 60 && Color.blue(pixel) < 60)
    }

    @Test
    fun anOpenErrorIsThrownForTheViewToShow() {
        val failure = IOException("share offline")
        val decoder = PathImageBitmapDecoder(path) { throw failure }

        val error = runCatching { decoder.decode(context, uri) }.exceptionOrNull()

        assertSame(failure, error)
    }

    @Test
    fun aDecoderOfAnotherImageDoesNotDecode() {
        val decoder = PathImageBitmapDecoder(
            path, isCurrent = { false }, open = { ByteArrayInputStream(jpeg) }
        )

        val error = runCatching { decoder.decode(context, uri) }.exceptionOrNull()

        assertTrue(error is StaleDecoderException)
    }
}
