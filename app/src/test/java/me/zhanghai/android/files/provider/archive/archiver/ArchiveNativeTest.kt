/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java8.nio.channels.SeekableByteChannel
import java8.nio.file.Files
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.filejob.FileJobTestHarness
import me.zhanghai.android.files.provider.common.PosixFileMode
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.libarchive.Archive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Needs a libarchive-jni for the host on java.library.path, and is skipped without one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArchiveNativeTest {
    private lateinit var harness: FileJobTestHarness

    @Before
    fun setUp() {
        assumeTrue("No libarchive-jni", runCatching { Archive.readFree(Archive.readNew()) }.isSuccess)
        harness = FileJobTestHarness()
    }

    private val content = ByteArray(40000) { (it * 31 / 7).toByte() }

    private fun tar(vararg entries: TarEntry): ByteArray {
        val out = ByteArrayOutputStream()
        for (entry in entries) {
            out.writeTarEntry(entry)
        }
        out.write(ByteArray(1024))
        return out.toByteArray()
    }

    private class TarEntry(
        val name: String,
        val content: ByteArray = ByteArray(0),
        val type: Char = '0',
        val linkName: String = ""
    ) {
        constructor(name: String, content: String) : this(name, content.toByteArray())
    }

    private fun ByteArrayOutputStream.writeTarEntry(entry: TarEntry) {
        val header = ByteArray(512)
        fun put(offset: Int, value: String) {
            value.toByteArray().copyInto(header, offset)
        }
        put(0, entry.name)
        put(100, "0000644")
        put(108, "0000000")
        put(116, "0000000")
        put(124, "%011o".format(entry.content.size))
        put(136, "00000000000")
        put(148, "        ")
        put(156, entry.type.toString())
        put(157, entry.linkName)
        put(257, "ustar")
        put(263, "00")
        put(148, "%06o\u0000 ".format(header.sumOf { it.toInt() and 0xFF }))
        write(header)
        write(entry.content)
        write(ByteArray((512 - entry.content.size % 512) % 512))
    }

    private fun open(input: InputStream): ReadArchive =
        ReadArchive(input, emptyList()).apply { readEntry(Charsets.UTF_8)!! }

    private fun openContent(): ReadArchive =
        open(ByteArrayInputStream(tar(TarEntry("big.bin", content))))

    private class Sink : SeekableByteChannel {
        val output = ByteArrayOutputStream()
        override fun write(src: ByteBuffer): Int {
            val bytes = ByteArray(src.remaining())
            src.get(bytes)
            output.write(bytes)
            return bytes.size
        }
        override fun read(dst: ByteBuffer) = -1
        override fun position() = output.size().toLong()
        override fun position(newPosition: Long) = this
        override fun size() = output.size().toLong()
        override fun truncate(size: Long) = this
        override fun isOpen() = true
        override fun close() = Unit
    }

    private fun writeArchive(format: Int = Archive.FORMAT_TAR_PAX_RESTRICTED): WriteArchive =
        WriteArchive(Sink(), format, Archive.FILTER_NONE, null)

    private fun WriteArchive.header(size: Long) {
        Entry(
            "file", null, null, null, PosixFileType.REGULAR_FILE, size, null, null,
            PosixFileMode.FILE_DEFAULT, null
        ).use { writeEntry(it) }
    }

    // #693: the data stream

    @Test
    fun readHonorsOffsetAndLength() {
        openContent().use { archive ->
            val buffer = ByteArray(100)
            assertEquals(10, archive.newDataInputStream().read(buffer, 50, 10))
            val expected = ByteArray(100)
            content.copyInto(expected, 50, 0, 10)
            assertArrayEquals(expected, buffer)
        }
    }

    @Test
    fun readingNothingReturnsZero() {
        openContent().use { archive ->
            val stream = archive.newDataInputStream()
            assertEquals(0, stream.read(ByteArray(10), 5, 0))
            assertEquals(content[0].toInt() and 0xFF, stream.read())
        }
    }

    @Test
    fun bufferedMarkReadsTheRightBytes() {
        openContent().use { archive ->
            val stream = BufferedInputStream(archive.newDataInputStream(), 1024)
            stream.mark(30000)
            val bytes = ByteArray(20000)
            var offset = 0
            while (offset < bytes.size) {
                val count = stream.read(bytes, offset, bytes.size - offset)
                if (count < 0) {
                    break
                }
                offset += count
            }
            assertArrayEquals(content.copyOf(20000), bytes)
        }
    }

    @Test
    fun skipSkipsTheRequestedCount() {
        openContent().use { archive ->
            val stream = archive.newDataInputStream()
            assertEquals(2100, stream.skip(2100))
            assertEquals(content[2100].toInt() and 0xFF, stream.read())
        }
    }

    @Test
    fun closedReadArchiveCanBeClosedAgainButNotRead() {
        val archive = openContent()
        val stream = archive.newDataInputStream()
        archive.close()
        assertThrows(IOException::class.java) { stream.read() }
        assertThrows(IOException::class.java) { stream.read(ByteArray(10)) }
        assertThrows(IOException::class.java) { archive.readEntry(Charsets.UTF_8) }
        archive.close()
    }

    @Test
    fun closedWriteArchiveCanBeClosedAgainButNotWritten() {
        val archive = writeArchive()
        archive.header(10)
        val stream = archive.newDataOutputStream()
        archive.close()
        assertThrows(IOException::class.java) { stream.write(1) }
        assertThrows(IOException::class.java) { stream.write(ByteArray(10)) }
        assertThrows(IOException::class.java) { archive.header(1) }
        archive.close()
    }

    @Test
    fun closingDuringABlockedReadReturnsAtOnce() {
        val bytes = tar(TarEntry("big.bin", ByteArray(200000)))
        val isBlocked = CountDownLatch(1)
        val release = CountDownLatch(1)
        val input = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray): Int {
                if (pos > 50000) {
                    isBlocked.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                return read(b, 0, b.size)
            }
        }
        val archive = open(input)
        val reader = Thread {
            runCatching {
                val stream = archive.newDataInputStream()
                val buffer = ByteArray(8192)
                do {
                    val count = stream.read(buffer)
                } while (count != -1)
            }
        }
        reader.start()
        assertEquals(true, isBlocked.await(5, TimeUnit.SECONDS))
        val closer = Thread { archive.close() }
        closer.start()
        closer.join(2000)
        val isCloserWaiting = closer.isAlive
        release.countDown()
        reader.join(5000)
        assertFalse("close() waited for the read", isCloserWaiting)
        assertFalse(reader.isAlive)
    }

    // #692: tar hard links and repeated entries

    private fun rootOf(bytes: ByteArray, extension: String = "tar"): Path =
        harness.newFileSystem().file("/${javaClass.name}${System.nanoTime()}.$extension", bytes)
            .createArchiveRootPath()

    private fun Path.text(name: String): String =
        resolve(name).newInputStream().use { it.readBytes().toString(Charsets.UTF_8) }

    private fun hardLink(name: String, target: String) =
        TarEntry(name, type = '1', linkName = target)

    @Test
    fun hardLinksHaveTheContentOfTheirTarget() {
        val root = rootOf(
            tar(TarEntry("a", "hello"), hardLink("b", "a"), hardLink("c", "./b"))
        )
        assertEquals("hello", root.text("b"))
        assertEquals("hello", root.text("c"))
        assertEquals(5, root.resolve("c").size())
    }

    @Test
    fun hardLinkWithoutTargetCannotBeOpened() {
        val root = rootOf(
            tar(hardLink("a", "nowhere"), hardLink("self", "self"), TarEntry("b", "hello"))
        )
        assertThrows(IOException::class.java) { root.text("a") }
        assertThrows(IOException::class.java) { root.text("self") }
        assertEquals("hello", root.text("b"))
    }

    @Test
    fun appendedVersionWinsButNotForAnEarlierLink() {
        val root = rootOf(
            tar(TarEntry("a", "old"), hardLink("b", "a"), TarEntry("a", "newer"))
        )
        assertEquals("newer", root.text("a"))
        assertEquals("old", root.text("b"))
    }

    @Test
    fun zipStillShowsTheFirstVersion() {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, text) in listOf("a" to "first", "./a" to "second", "b" to "other")) {
                val data = text.toByteArray()
                zip.putNextEntry(
                    ZipEntry(name).apply {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    }
                )
                zip.write(data)
                zip.closeEntry()
            }
        }
        val root = rootOf(bytes.toByteArray(), "zip")
        assertEquals("first", root.text("a"))
        assertEquals("other", root.text("b"))
    }

    // #691: packing

    /** Packs one file of which the size is reported as [reportedSize]. */
    private fun pack(data: String, reportedSize: Long, format: Int): Pair<Throwable?, ByteArray> {
        val fileSystem = harness.newFileSystem()
        val file = fileSystem.file("/file", data)
        fileSystem.reportedSizes["/file"] = reportedSize
        val sink = Sink()
        var failure: Throwable? = null
        val thread = Thread {
            failure = runCatching {
                ArchiveWriter(sink, format, Archive.FILTER_NONE, null).use {
                    it.write(file, fileSystem.path("file"), 0, null)
                }
            }.exceptionOrNull()
        }
        thread.isDaemon = true
        thread.start()
        thread.join(10000)
        assertFalse("Packing hangs", thread.isAlive)
        return failure to sink.output.toByteArray()
    }

    private val formats = listOf(Archive.FORMAT_TAR_PAX_RESTRICTED, Archive.FORMAT_ZIP)

    private fun contentCopies(): List<String> =
        File(System.getProperty("java.io.tmpdir")!!).list()!!
            .filter { it.startsWith("archive-content") }

    private fun assertPackedContent(expected: String, data: String, format: Int) {
        val (failure, bytes) = pack(data, 0, format)
        assertNull(failure)
        ReadArchive(ByteArrayInputStream(bytes), emptyList()).use { archive ->
            archive.readEntry(Charsets.UTF_8)!!
            val content = archive.newDataInputStream().readBytes()
            assertEquals(expected, content.toString(Charsets.UTF_8))
        }
    }

    private fun assertFileChanged(data: String, reportedSize: Long, format: Int) {
        val failure = pack(data, reportedSize, format).first
        assertTrue("$failure", failure is IOException)
        assertEquals("The file changed while it was being archived", failure!!.message)
    }

    @Test
    fun growingFileFailsInTar() {
        assertFileChanged("0123456789", 4, Archive.FORMAT_TAR_PAX_RESTRICTED)
    }

    @Test
    fun growingFileFailsInZip() {
        assertFileChanged("0123456789", 4, Archive.FORMAT_ZIP)
    }

    @Test
    fun shrinkingFileFails() {
        for (format in formats) {
            assertFileChanged("0123456789", 20, format)
        }
    }

    @Test
    fun fileOfUnknownSizeIsPackedCompletely() {
        val before = contentCopies()
        val data = "0123456789".repeat(5000)
        for (format in formats) {
            assertPackedContent(data, data, format)
        }
        assertEquals(before, contentCopies())
    }

    @Test
    fun emptyFileStaysEmpty() {
        for (format in formats) {
            assertPackedContent("", "", format)
        }
    }

    @Test
    fun singleByteIsWritten() {
        val sink = Sink()
        WriteArchive(sink, Archive.FORMAT_TAR_PAX_RESTRICTED, Archive.FILTER_NONE, null).use {
            it.header(1)
            it.newDataOutputStream().write('A'.code)
        }
        ReadArchive(ByteArrayInputStream(sink.output.toByteArray()), emptyList()).use {
            it.readEntry(Charsets.UTF_8)!!
            assertEquals('A'.code, it.newDataInputStream().read())
        }
    }

    // #710: nonsense dates

    private fun paxTime(time: String): TarEntry {
        val record = " mtime=$time\n"
        var length = record.length
        while (length != record.length + length.toString().length) {
            length = record.length + length.toString().length
        }
        return TarEntry("pax", "$length$record".toByteArray(), 'x')
    }

    @Test
    fun nonsenseDatesCanBeListed() {
        for (time in listOf("99999999999999999", "-99999999999999999")) {
            val root = rootOf(tar(paxTime(time), TarEntry("a", "hello")))
            val file = root.resolve("a")
            Files.readAttributes(file, BasicFileAttributes::class.java).lastModifiedTime()
                .toMillis()
            assertEquals("hello", root.text("a"))
        }
    }
}

