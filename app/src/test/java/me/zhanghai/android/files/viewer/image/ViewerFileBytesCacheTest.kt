/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

class ViewerFileBytesCacheTest {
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

    private fun attributes(size: Long, lastModifiedMillis: Long = 1_000): BasicFileAttributes =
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

    private fun bytes(size: Int): () -> ByteArray = {
        reads++
        ByteArray(size)
    }

    private val photo = path("1.jpg")

    @Test
    fun anUnchangedFileIsReadOnce() {
        val cache = ViewerFileBytesCache(maxBytes = 100, maxEntryBytes = 100)

        cache.getOrRead(photo, attributes(10), bytes(10))
        cache.getOrRead(photo, attributes(10), bytes(10))

        assertEquals(1, reads)
    }

    @Test
    fun aChangedFileIsReadAgain() {
        val cache = ViewerFileBytesCache(maxBytes = 100, maxEntryBytes = 100)

        cache.getOrRead(photo, attributes(10), bytes(10))
        cache.getOrRead(photo, attributes(10, lastModifiedMillis = 2_000), bytes(10))
        cache.getOrRead(photo, attributes(11), bytes(11))

        assertEquals(3, reads)
    }

    @Test
    fun bytesThatDoNotMatchTheSizeAreNotKept() {
        val cache = ViewerFileBytesCache(maxBytes = 100, maxEntryBytes = 100)

        // The file changed while it was read.
        cache.getOrRead(photo, attributes(10), bytes(8))
        cache.getOrRead(photo, attributes(10), bytes(10))

        assertEquals(2, reads)
    }

    @Test
    fun withoutAttributesOrAboveTheEntryLimitNothingIsKept() {
        val cache = ViewerFileBytesCache(maxBytes = 100, maxEntryBytes = 20)

        cache.getOrRead(photo, null, bytes(10))
        cache.getOrRead(photo, null, bytes(10))
        cache.getOrRead(photo, attributes(30), bytes(30))
        cache.getOrRead(photo, attributes(30), bytes(30))

        assertEquals(4, reads)
    }

    @Test
    fun theLeastRecentlyUsedFilesAreDroppedBeyondTheTotalLimit() {
        val cache = ViewerFileBytesCache(maxBytes = 25, maxEntryBytes = 20)
        val second = path("2.jpg")
        val third = path("3.jpg")

        cache.getOrRead(photo, attributes(10), bytes(10))
        cache.getOrRead(second, attributes(10), bytes(10))
        // Used again, so the second is the oldest now.
        cache.getOrRead(photo, attributes(10), bytes(10))
        cache.getOrRead(third, attributes(10), bytes(10))
        assertEquals(3, reads)

        cache.getOrRead(photo, attributes(10), bytes(10))
        assertEquals(3, reads)
        cache.getOrRead(second, attributes(10), bytes(10))
        assertEquals(4, reads)
    }
}
