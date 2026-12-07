/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.io.IOException
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/** Loading a page again does not read the image info of an unchanged file again. */
class ImageInfoCacheTest {
    private fun path(name: String): Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) {
            proxy, method, args ->
            when (method.name) {
                "toString" -> name
                "hashCode" -> name.hashCode()
                "equals" -> proxy === args?.get(0)
                else -> throw AssertionError("$name touched: ${method.name}")
            }
        } as Path

    private val path = path("1.jpg")

    private fun attributes(size: Long, lastModifiedMillis: Long): BasicFileAttributes =
        Proxy.newProxyInstance(
            javaClass.classLoader, arrayOf(BasicFileAttributes::class.java)
        ) { _, method, _ ->
            when (method.name) {
                "size" -> size
                "lastModifiedTime" -> FileTime.from(lastModifiedMillis, TimeUnit.MILLISECONDS)
                else -> throw UnsupportedOperationException(method.name)
            }
        } as BasicFileAttributes

    private var reads = 0

    private fun read(attributes: BasicFileAttributes, width: Int = 3024): () -> ImageInfo = {
        reads++
        ImageInfo(attributes, width, 4032, "image/jpeg".asMimeType(), LargeImageOrientation.NORMAL)
    }

    @Test
    fun anUnchangedFileIsReadOnceAndGetsItsCurrentAttributes() {
        val cache = ImageInfoCache()
        val first = attributes(2_000_000, 1_000)
        val again = attributes(2_000_000, 1_000)

        cache.getOrRead(path, first, read(first))
        val info = cache.getOrRead(path, again, read(again))

        assertEquals(1, reads)
        assertEquals(3024, info.width)
        assertEquals(4032, info.height)
        assertSame("the attributes are part of Coil's key", again, info.attributes)
    }

    @Test
    fun aFileWithAnotherSizeOrModificationTimeIsReadAgain() {
        val cache = ImageInfoCache()
        val original = attributes(2_000_000, 1_000)
        val resized = attributes(2_000_001, 1_000)
        val touched = attributes(2_000_000, 2_000)

        cache.getOrRead(path, original, read(original))
        cache.getOrRead(path, resized, read(resized))
        cache.getOrRead(path, touched, read(touched))

        assertEquals(3, reads)
    }

    @Test
    fun boundsThatCouldNotBeReadAreNotRemembered() {
        val cache = ImageInfoCache()
        val attributes = attributes(10, 1_000)

        cache.getOrRead(path, attributes, read(attributes, width = -1))
        cache.getOrRead(path, attributes, read(attributes))

        assertEquals(2, reads)
    }

    @Test
    fun aFailedReadIsNotRemembered() {
        val cache = ImageInfoCache()
        val attributes = attributes(10, 1_000)

        runCatching { cache.getOrRead(path, attributes) { throw IOException("offline") } }
        cache.getOrRead(path, attributes, read(attributes))

        assertEquals(1, reads)
    }

    @Test
    fun theOldestEntryIsDroppedBeyondTheLimit() {
        val cache = ImageInfoCache(maxEntries = 1)
        val attributes = attributes(10, 1_000)
        val other = path("2.jpg")

        cache.getOrRead(path, attributes, read(attributes))
        cache.getOrRead(other, attributes, read(attributes))
        cache.getOrRead(path, attributes, read(attributes))

        assertEquals(3, reads)
    }
}
