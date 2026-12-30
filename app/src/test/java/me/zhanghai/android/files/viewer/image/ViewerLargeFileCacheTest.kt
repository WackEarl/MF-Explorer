/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import java8.nio.file.attribute.FileTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.lang.reflect.Proxy
import java.util.concurrent.TimeUnit

/**
 * A large image that is swiped away while it is read was read from byte 0 again on every visit,
 * so on a slow share it never finished. The bytes of a cancelled read are kept on disk and the
 * next read continues after them.
 */
class ViewerLargeFileCacheTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val directory by lazy { folder.newFolder("large") }

    private fun cache(
        maxBytes: Long = 1_000,
        minFileBytes: Long = 10,
        enabled: Boolean = true
    ) = ViewerLargeFileCache(
        directory = { directory },
        maxBytes = maxBytes,
        minFileBytes = minFileBytes,
        isEnabled = { enabled },
        reserveBytes = 0,
        busyWaitMillis = 50
    )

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

    private fun content(size: Int, seed: Int = 7) = ByteArray(size) { (it * 31 + seed).toByte() }

    /** The share: counts the bytes it serves, and is cancelled after [cancelAfter] bytes. */
    private inner class Share(private val bytes: ByteArray) {
        val offsets = mutableListOf<Long>()
        var served = 0
        var cancelAfter = Int.MAX_VALUE

        fun open(offset: Long): InputStream {
            offsets += offset
            val source = ByteArrayInputStream(bytes, offset.toInt(), bytes.size - offset.toInt())
            return object : InputStream() {
                private var servedHere = 0

                override fun read(): Int {
                    val one = ByteArray(1)
                    return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xFF
                }

                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (servedHere >= cancelAfter) {
                        throw InterruptedIOException("cancelled")
                    }
                    val count = source.read(b, off, minOf(len, cancelAfter - servedHere, 16))
                    if (count > 0) {
                        servedHere += count
                        served += count
                    }
                    return count
                }
            }
        }
    }

    private fun ViewerLargeFileCache.read(
        path: Path,
        attributes: BasicFileAttributes,
        share: Share
    ): ByteArray? = readOrNull(path, attributes, null, share::open)

    private fun cancelled(block: () -> Unit) {
        val error = runCatching(block).exceptionOrNull()
        assertTrue("expected a cancel, got $error", error is InterruptedIOException)
    }

    private val photo = path("1.jpg")

    @Test
    fun aCancelledReadContinuesWhereItStopped() {
        val bytes = content(200)
        val share = Share(bytes).apply { cancelAfter = 80 }
        val cache = cache()

        cancelled { cache.read(photo, attributes(200), share) }
        share.cancelAfter = Int.MAX_VALUE
        share.served = 0
        val read = cache.read(photo, attributes(200), share)

        assertArrayEquals(bytes, read)
        assertEquals(listOf(0L, 80L), share.offsets)
        assertEquals(120, share.served)
    }

    @Test
    fun severalCancelsAddUp() {
        val bytes = content(200)
        val share = Share(bytes).apply { cancelAfter = 50 }
        val cache = cache()

        repeat(3) { cancelled { cache.read(photo, attributes(200), share) } }
        share.cancelAfter = Int.MAX_VALUE
        val read = cache.read(photo, attributes(200), share)

        assertArrayEquals(bytes, read)
        assertEquals(listOf(0L, 50L, 100L, 150L), share.offsets)
        assertEquals(200, share.served)
    }

    @Test
    fun aFileReadToItsEndIsNotReadFromTheShareAgain() {
        val bytes = content(200)
        val share = Share(bytes)
        val cache = cache()

        cache.read(photo, attributes(200), share)
        val again = cache.read(photo, attributes(200), share)

        assertArrayEquals(bytes, again)
        assertEquals(listOf(0L), share.offsets)
    }

    @Test
    fun aChangedModificationTimeStartsAgainAtByteZero() {
        val share = Share(content(200)).apply { cancelAfter = 80 }
        val cache = cache()

        cancelled { cache.read(photo, attributes(200, lastModifiedMillis = 1), share) }
        share.cancelAfter = Int.MAX_VALUE
        cache.read(photo, attributes(200, lastModifiedMillis = 2), share)

        assertEquals(listOf(0L, 0L), share.offsets)
    }

    @Test
    fun aChangedSizeStartsAgainAtByteZero() {
        val cache = cache()
        val before = Share(content(200)).apply { cancelAfter = 80 }
        cancelled { cache.read(photo, attributes(200), before) }

        val after = Share(content(150, seed = 3))
        val read = cache.read(photo, attributes(150), after)

        assertArrayEquals(content(150, seed = 3), read)
        assertEquals(listOf(0L), after.offsets)
    }

    @Test
    fun aFileShorterOrLongerThanItsAttributesIsNotKept() {
        val cache = cache()
        assertNull(cache.read(photo, attributes(200), Share(content(150))))
        assertNull(cache.read(path("2.jpg"), attributes(100), Share(content(150))))
        assertEquals(0, entries().size)
    }

    @Test
    fun smallFilesAndFilesAboveTheLimitAreLeftToTheCaller() {
        val cache = cache(maxBytes = 300, minFileBytes = 100)
        assertNull(cache.read(photo, attributes(99), Share(content(99))))
        assertNull(cache.read(photo, attributes(301), Share(content(301))))
        assertEquals(0, entries().size)
    }

    @Test
    fun withTheSettingOffNothingIsKept() {
        val share = Share(content(200))
        assertNull(cache(enabled = false).read(photo, attributes(200), share))
        assertEquals(emptyList<Long>(), share.offsets)
        assertEquals(0, entries().size)
    }

    @Test
    fun theLeastRecentlyUsedFilesAreDroppedAtTheLimit() {
        val cache = cache(maxBytes = 250)
        val first = Share(content(100, 1))
        cache.read(path("1.jpg"), attributes(100), first)
        File(directory, entries().single()).setLastModified(1_000)
        cache.read(path("2.jpg"), attributes(100), Share(content(100, 2)))
        cache.read(path("3.jpg"), attributes(100), Share(content(100, 3)))

        assertTrue(entries().sumOf { File(directory, it).length() } <= 250)
        // The oldest one is gone and is read from the share again.
        cache.read(path("1.jpg"), attributes(100), first)
        assertEquals(listOf(0L, 0L), first.offsets)
    }

    @Test
    fun entryNamesDoNotContainThePath() {
        cache().read(path("holiday.jpg"), attributes(200), Share(content(200)))
        assertTrue(entries().none { "holiday" in it })
    }

    @Test
    fun aReadOfAFileThatStaysBusyIsLeftToTheCaller() {
        val cache = cache()
        var inner: ByteArray? = byteArrayOf()
        val share = Share(content(200))
        cache.readOrNull(photo, attributes(200), null) { offset ->
            inner = cache.read(photo, attributes(200), Share(content(200)))
            share.open(offset)
        }
        assertNull(inner)
    }

    @Test
    fun aReadWaitsForACancelledReadThatIsStillEndingAndContinuesAfterIt() {
        val bytes = content(200)
        val cache = cache()
        val first = Share(bytes).apply { cancelAfter = 80 }
        val opened = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val ending = Thread {
            runCatching {
                cache.readOrNull(photo, attributes(200), null) { offset ->
                    opened.countDown()
                    // The cancel has happened, but the read's thread has not ended yet.
                    release.await()
                    first.open(offset)
                }
            }
        }.apply { start() }
        opened.await()
        val second = Share(bytes)
        Thread { Thread.sleep(10); release.countDown() }.start()

        val read = cache.read(photo, attributes(200), second)
        ending.join()

        assertArrayEquals(bytes, read)
        assertEquals(listOf(80L), second.offsets)
    }

    @Test
    fun clearDeletesTheEntries() {
        val cache = cache()
        cache.read(photo, attributes(200), Share(content(200)))
        cache.clear()
        assertEquals(0, entries().size)
    }

    @Test
    fun skipFullySkipsExactlyAndFailsAtTheEnd() {
        val input = ByteArrayInputStream(content(10))
        input.skipFully(4)
        assertEquals(content(10)[4].toInt() and 0xFF, input.read())
        assertTrue(runCatching { input.skipFully(100) }.isFailure)
    }

    /** Reads a file of 1000 bytes whose size is said to be [size]. */
    private fun readWithSize(size: Long, maxBytes: Long = 2_000): ByteArray =
        readViewerFile(photo, null, null, null, knownSizeBytes = size, maxBytes = maxBytes) {
            // The share serves at most 16 bytes per read.
            Share(content(1_000)).open(it)
        }

    @Test
    fun aFileOfTheKnownSizeIsReadWhole() {
        assertArrayEquals(content(1_000), readWithSize(1_000))
    }

    /** The size of a content URI is what another app says, and may be wrong. */
    @Test
    fun aFileShorterThanItsKnownSizeIsReadWhole() {
        assertArrayEquals(content(1_000), readWithSize(1_001))
        assertArrayEquals(content(1_000), readWithSize(2_000))
    }

    @Test
    fun aFileLongerThanItsKnownSizeIsReadWhole() {
        assertArrayEquals(content(1_000), readWithSize(999))
        assertArrayEquals(content(1_000), readWithSize(1))
        assertArrayEquals(content(1_000), readWithSize(999, maxBytes = 1_000))
    }

    @Test
    fun aFileLongerThanItsKnownSizeIsRefusedAboveTheLimit() {
        for (size in listOf(1L, 500L, 999L)) {
            val error = runCatching { readWithSize(size, maxBytes = 999) }.exceptionOrNull()
            assertTrue("size $size: $error", error is ImageTooLargeException)
        }
    }

    /** The cache leaves such a file to the caller, which reads it again. */
    @Test
    fun aFileOfAnotherSizeThanItsAttributesIsReadWholeWithTheCacheOn() {
        for (size in listOf(100L, 200L)) {
            val share = Share(content(150))
            val read = readViewerFile(
                photo, attributes(size), cache(), null, knownSizeBytes = size, maxBytes = 1_000,
                open = share::open
            )
            assertArrayEquals("size $size", content(150), read)
            assertEquals(listOf(0L, 0L), share.offsets)
            assertEquals(0, entries().size)
        }
    }

    @Test
    fun maxViewerFileBytesIsHalfOfTheHeap() {
        assertEquals(256L, maxViewerFileBytes(512L))
    }

    @Test
    fun readViewerFileRefusesAFileAboveTheLimitWithoutOpeningIt() {
        val error = runCatching {
            readViewerFile(photo, null, null, null, knownSizeBytes = 1_001, maxBytes = 1_000) {
                throw AssertionError("must not be opened")
            }
        }.exceptionOrNull()
        assertTrue("$error", error is ImageTooLargeException)
    }

    @Test
    fun readViewerFileReadsAFileAtTheLimit() {
        val read = readViewerFile(
            photo, null, null, null, knownSizeBytes = 1_000, maxBytes = 1_000
        ) { ByteArrayInputStream(content(1_000)) }
        assertArrayEquals(content(1_000), read)
    }

    /** FTP, SFTP, WebDAV and content URIs report 0 when the server or provider has no size. */
    @Test
    fun readViewerFileReadsAFileOfUnknownSizeWhole() {
        for (size in listOf(null, 0L)) {
            val read = readViewerFile(
                photo, null, null, null, knownSizeBytes = size, maxBytes = 1_000
            ) { ByteArrayInputStream(content(200)) }
            assertArrayEquals("size $size", content(200), read)
        }
        val read = readViewerFile(
            photo, attributes(0), cache(), null, knownSizeBytes = 0, maxBytes = 1_000
        ) { ByteArrayInputStream(content(200)) }
        assertArrayEquals(content(200), read)
    }

    private fun entries(): List<String> = directory.list()?.toList() ?: emptyList()
}
