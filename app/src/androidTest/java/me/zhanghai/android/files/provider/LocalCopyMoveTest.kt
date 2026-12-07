/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.FileSystemException
import java8.nio.file.Path
import java8.nio.file.Paths
import java8.nio.file.StandardCopyOption
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.moveTo
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Copy and move of the local provider and between providers (an archive to local storage), which
 * run on the shared copy/move scaffold. Runs on a device: the local provider uses system calls.
 */
@RunWith(AndroidJUnit4::class)
class LocalCopyMoveTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        dir = File(context.cacheDir, "copy-move-test").apply {
            deleteRecursively()
            mkdirs()
        }
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun file(name: String, content: String? = null): File =
        File(dir, name).apply { content?.let { writeText(it) } }

    private val File.nioPath: Path
        get() = Paths.get(absolutePath)

    private fun leftovers(): List<String> = dir.list()!!.filter { ".mftmp" in it }

    @Test
    fun copyReplacesAnExistingFileWithoutLeavingATemporaryFile() {
        val source = file("source.txt", "new")
        val target = file("target.txt", "old")

        source.nioPath.copyTo(target.nioPath, StandardCopyOption.REPLACE_EXISTING)

        assertEquals("new", target.readText())
        assertEquals("new", source.readText())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun copyDoesNotReplaceWithoutReplaceExisting() {
        val source = file("source.txt", "new")
        val target = file("target.txt", "old")

        try {
            source.nioPath.copyTo(target.nioPath)
            fail("copied over an existing file")
        } catch (e: FileAlreadyExistsException) {
            // Expected.
        }
        assertEquals("old", target.readText())
    }

    @Test
    fun copyOntoTheSameFileIsANoOp() {
        val source = file("source.txt", "keep")

        source.nioPath.copyTo(source.nioPath, StandardCopyOption.REPLACE_EXISTING)

        assertEquals("keep", source.readText())
        assertEquals(emptyList<String>(), leftovers())
    }

    @Test
    fun moveRenamesAndReplacesAnExistingTarget() {
        val source = file("source.txt", "moved")
        val target = file("target.txt", "old")

        source.nioPath.moveTo(target.nioPath, StandardCopyOption.REPLACE_EXISTING)

        assertFalse(source.exists())
        assertEquals("moved", target.readText())
    }

    @Test
    fun moveDoesNotReplaceWithoutReplaceExisting() {
        val source = file("source.txt", "moved")
        val target = file("target.txt", "old")

        try {
            source.nioPath.moveTo(target.nioPath)
            fail("moved over an existing file")
        } catch (e: FileAlreadyExistsException) {
            // Expected.
        }
        assertTrue(source.exists())
        assertEquals("old", target.readText())
    }

    private fun archiveEntry(name: String, content: ByteArray): Path {
        val zip = file("$name.zip")
        ZipOutputStream(zip.outputStream()).use {
            it.putNextEntry(ZipEntry(name))
            it.write(content)
            it.closeEntry()
        }
        return zip.nioPath.createArchiveRootPath().resolve(name)
    }

    @Test
    fun copyFromAnArchiveToLocalStorage() {
        val content = ByteArray(64 * 1024) { it.toByte() }
        val source = archiveEntry("entry.bin", content)
        val target = file("entry.bin")

        source.copyTo(target.nioPath)

        assertArrayEquals(content, target.readBytes())
    }

    @Test
    fun moveOutOfAReadOnlyArchiveRemovesTheCopyAgain() {
        val source = archiveEntry("entry.bin", byteArrayOf(1, 2, 3))
        val target = file("entry.bin")

        try {
            source.moveTo(target.nioPath)
            fail("moved out of a read-only archive")
        } catch (e: FileSystemException) {
            // Expected: the archive entry cannot be deleted.
        } catch (e: UnsupportedOperationException) {
            // Also acceptable for a provider that cannot delete.
        }
        assertFalse("the copy was kept", target.exists())
    }
}
