/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java8.nio.file.StandardOpenOption
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.PosixFileModeBit
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.testing.TestPosix
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InterruptedIOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SafeFileWriteTest {
    private lateinit var harness: FileJobTestHarness
    private lateinit var fs: TestFileSystem

    @Before
    fun setUp() {
        harness = FileJobTestHarness()
        fs = harness.newFileSystem("safewrite${System.nanoTime()}")
        FileSystemProvider.installProvider(fs.path("/").fileSystem.provider())
        fs.directory("/dir")
        fs.file(PATH, "old")
    }

    private fun write(path: String = PATH) {
        writeFileSafely(fs.path(path)) { it.write("new".toByteArray()) }
    }

    private fun assertNoTemporaryFile() {
        assertEquals(emptyList<String>(), fs.files().filter { ".mftmp" in it })
    }

    private val isTemporary = { path: String -> ".mftmp" in path }

    private fun assertOldContentKept() {
        assertEquals("old", fs.content(PATH))
        assertNoTemporaryFile()
        assertFalse(fs.operations.any { it == "create $PATH" })
    }

    private val wasWrittenDirectly: Boolean
        get() = directOpens > 0

    private var directOpens = 0

    private fun countDirectOpens(alsoFail: (String, Set<java8.nio.file.OpenOption>) -> Unit =
        { _, _ -> }) {
        fs.onOpenOutput = { path, options ->
            if (path == PATH) {
                ++directOpens
            }
            alsoFail(path, options)
        }
    }

    @Test
    fun replacesAnExistingFileByRenaming() {
        countDirectOpens()
        write()

        assertEquals("new", fs.content(PATH))
        assertNoTemporaryFile()
        assertTrue(fs.operations.any { it.startsWith("move /dir/.a.txt.mftmp") })
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun writesANewFileDirectly() {
        write("/dir/b.txt")

        assertEquals("new", fs.content("/dir/b.txt"))
        assertEquals(listOf("create /dir/b.txt"), fs.operations)
    }

    @Test
    fun keepsTheOldContentWhenWritingFails() {
        countDirectOpens()
        fs.onWrite = { throw IOException("Network is gone") }

        assertThrows(IOException::class.java) { write() }
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun keepsTheOldContentWhenClosingFails() {
        countDirectOpens()
        fs.onClose = { throw IOException("Network is gone") }

        assertThrows(IOException::class.java) { write() }
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun doesNotWriteDirectlyWhenInterruptedWhileWriting() {
        countDirectOpens()
        fs.onWrite = { throw InterruptedIOException() }

        assertThrows(InterruptedIOException::class.java) { write() }
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun doesNotWriteDirectlyWhenInterruptedWhileCreating() {
        countDirectOpens { path, _ -> if (isTemporary(path)) throw InterruptedIOException() }

        assertThrows(InterruptedIOException::class.java) { write() }
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun doesNotWriteDirectlyWhenInterruptedWhileRenaming() {
        countDirectOpens()
        fs.onMove = { _, _ -> throw InterruptedIOException() }

        assertThrows(InterruptedIOException::class.java) { write() }
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun doesNotWriteDirectlyWhenARenameFailsOnACancelledThread() {
        countDirectOpens()
        fs.onMove = { _, _ ->
            Thread.currentThread().interrupt()
            throw IOException("Connection closed")
        }

        assertThrows(InterruptedIOException::class.java) { write() }
        assertTrue(Thread.interrupted())
        assertOldContentKept()
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun writesDirectlyWhenTheTemporaryFileCannotBeCreated() {
        countDirectOpens { path, _ -> if (isTemporary(path)) throw IOException("Denied") }
        write()

        assertEquals("new", fs.content(PATH))
        assertNoTemporaryFile()
        assertTrue(wasWrittenDirectly)
    }

    @Test
    fun writesDirectlyWhenRenamingFails() {
        countDirectOpens()
        fs.onMove = { _, _ -> throw IOException("Cannot rename onto a file") }
        write()

        assertEquals("new", fs.content(PATH))
        assertNoTemporaryFile()
        assertTrue(wasWrittenDirectly)
    }

    @Test
    fun writesASymbolicLinkDirectly() {
        fs.symbolicLinks += PATH
        write()

        assertEquals("new", fs.content(PATH))
        assertTrue(PATH in fs.symbolicLinks)
        assertEquals(emptyList<String>(), fs.operations)
    }

    @Test
    fun givesTheTemporaryFileThePermissionsBeforeTheContent() {
        val posix = TestPosix()
        fs.posix = posix
        posix.modes[PATH] = OWNER_ONLY
        val modesAtWrite = mutableListOf<Set<PosixFileModeBit>>()
        fs.onWrite = { modesAtWrite += posix.mode(it) }
        var temporaryOpens = emptyList<Set<java8.nio.file.OpenOption>>()
        countDirectOpens { path, options ->
            if (isTemporary(path)) temporaryOpens = temporaryOpens + listOf(options)
        }
        write()

        assertEquals(listOf(OWNER_ONLY), modesAtWrite.distinct())
        assertTrue(StandardOpenOption.TRUNCATE_EXISTING in temporaryOpens.last())
        assertEquals(OWNER_ONLY, posix.mode(PATH))
        assertEquals("new", fs.content(PATH))
        assertFalse(wasWrittenDirectly)
    }

    @Test
    fun writesAFileOfAnotherOwnerDirectly() {
        fs.posix = TestPosix().apply { owners[PATH] = 2000 }
        countDirectOpens()
        write()

        assertEquals("new", fs.content(PATH))
        assertNoTemporaryFile()
        assertTrue(wasWrittenDirectly)
        assertFalse(fs.operations.any { it.startsWith("move") })
    }

    @Test
    fun anInterruptedWriteJobTellsTheListenerOnce() {
        val results = mutableListOf<Boolean>()
        fs.onWrite = { throw InterruptedIOException() }

        harness.run(WriteFileJob(fs.path(PATH), "new".toByteArray()) { results += it })

        assertEquals(listOf(false), results)
        assertOldContentKept()
    }

    private companion object {
        const val PATH = "/dir/a.txt"
        val OWNER_ONLY = setOf(PosixFileModeBit.OWNER_READ, PosixFileModeBit.OWNER_WRITE)
    }
}
