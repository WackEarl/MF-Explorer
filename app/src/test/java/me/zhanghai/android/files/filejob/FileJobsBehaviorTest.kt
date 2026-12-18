/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.io.InterruptedIOException

/**
 * Architecture review T-1: unit tests for core filejob/ implementations using in-memory
 * [FileJobTestHarness] and [me.zhanghai.android.files.testing.TestFileSystem].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FileJobsBehaviorTest {
    private lateinit var harness: FileJobTestHarness

    @Before
    fun setUp() {
        harness = FileJobTestHarness()
    }

    @Test
    fun createFileJobCreatesRegularFile() {
        val fs = harness.newFileSystem()
        fs.directory("/work")

        harness.run(CreateFileJob(fs.path("/work/notes.txt"), createDirectory = false))

        harness.assertText(fs, "/work/notes.txt", "")
    }

    @Test
    fun createFileJobCreatesDirectory() {
        val fs = harness.newFileSystem()
        fs.directory("/work")

        harness.run(CreateFileJob(fs.path("/work/sub"), createDirectory = true))

        harness.assertExists(fs, "/work/sub")
    }

    @Test
    fun writeFileJobWritesContentAndNotifiesListener() {
        val fs = harness.newFileSystem()
        fs.directory("/work")
        val target = fs.path("/work/out.txt")
        var callbackResult: Boolean? = null

        harness.run(WriteFileJob(target, "hello world".toByteArray()) { callbackResult = it })

        harness.assertText(fs, "/work/out.txt", "hello world")
        assertEquals(true, callbackResult)
    }

    @Test
    fun renameFileJobRenamesSingleFile() {
        val fs = harness.newFileSystem()
        fs.directory("/work")
        val source = fs.file("/work/old.txt", "payload")

        harness.run(RenameFileJob(source, "new.txt"))

        harness.assertMissing(fs, "/work/old.txt")
        harness.assertText(fs, "/work/new.txt", "payload")
    }

    @Test
    fun deleteFileJobDeletesMultipleFilesAndNestedDirectories() {
        val fs = harness.newFileSystem()
        fs.directory("/work")
        val file1 = fs.file("/work/a.txt", "a")
        fs.directory("/work/dir")
        fs.file("/work/dir/nested.txt", "nested")
        val keep = fs.file("/work/keep.txt", "keep")

        harness.run(DeleteFileJob(listOf(file1, fs.path("/work/dir"))))

        harness.assertMissing(fs, "/work/a.txt")
        harness.assertMissing(fs, "/work/dir")
        harness.assertMissing(fs, "/work/dir/nested.txt")
        harness.assertText(fs, keep.toString(), "keep")
    }

    @Test
    fun copyFileJobCopiesFileAndDirectoryTree() {
        val fs = harness.newFileSystem()
        fs.directory("/src")
        val single = fs.file("/src/readme.txt", "read me")
        fs.directory("/src/folder")
        fs.file("/src/folder/inner.txt", "inside")
        val dst = fs.directory("/dst")

        harness.run(CopyFileJob(listOf(single, fs.path("/src/folder")), dst))

        harness.assertText(fs, "/src/readme.txt", "read me")
        harness.assertText(fs, "/dst/readme.txt", "read me")
        harness.assertText(fs, "/dst/folder/inner.txt", "inside")
    }

    @Test
    fun copyFileJobCopiesAcrossForeignFileSystems() {
        val srcFs = harness.newFileSystem("src")
        val dstFs = harness.newFileSystem("dst")
        srcFs.directory("/a")
        val file = srcFs.file("/a/report.txt", "cross-fs")
        val dst = dstFs.directory("/b")

        harness.run(CopyFileJob(listOf(file), dst))

        harness.assertText(srcFs, "/a/report.txt", "cross-fs")
        harness.assertText(dstFs, "/b/report.txt", "cross-fs")
    }

    @Test
    fun moveFileJobMovesFileWithinSameFileSystem() {
        val fs = harness.newFileSystem()
        fs.directory("/src")
        val file = fs.file("/src/photo.jpg", "jpeg-bytes")
        val dst = fs.directory("/dst")

        harness.run(MoveFileJob(listOf(file), dst))

        harness.assertMissing(fs, "/src/photo.jpg")
        harness.assertText(fs, "/dst/photo.jpg", "jpeg-bytes")
    }

    @Test
    fun moveFileJobMovesAcrossForeignFileSystems() {
        val srcFs = harness.newFileSystem("src")
        val dstFs = harness.newFileSystem("dst")
        srcFs.directory("/a")
        val file = srcFs.file("/a/doc.txt", "moved-across")
        val dst = dstFs.directory("/b")

        harness.run(MoveFileJob(listOf(file), dst))

        harness.assertMissing(srcFs, "/a/doc.txt")
        harness.assertText(dstFs, "/b/doc.txt", "moved-across")
    }

    @Test
    fun saveFileJobCopiesSourceBytesToTarget() {
        val fs = harness.newFileSystem()
        fs.directory("/in")
        fs.directory("/out")
        val source = fs.file("/in/data.bin", "binary-data")
        val target = fs.path("/out/saved.bin")

        harness.run(SaveFileJob(source, target))

        harness.assertText(fs, "/out/saved.bin", "binary-data")
    }

    @Test
    fun fileJobCleansUpProgressAfterSuccessInterruptionAndFailure() {
        val okJob = object : FileJob() {
            override fun run() {
                FileJobProgress.upsert(id, "ok", null, 1, 1, false, true)
            }
        }
        harness.run(okJob)
        assertNull(FileJobProgress.current().find { it.id == okJob.id })

        val interruptedJob = object : FileJob() {
            override fun run() {
                FileJobProgress.upsert(id, "interrupted", null, 1, 0, false, true)
                throw InterruptedIOException("cancelled")
            }
        }
        harness.run(interruptedJob)
        assertNull(FileJobProgress.current().find { it.id == interruptedJob.id })

        val failingJob = object : FileJob() {
            override fun run() {
                FileJobProgress.upsert(id, "failed", null, 1, 0, false, true)
                throw IOException("disk full")
            }
        }
        harness.run(failingJob)
        assertNull(FileJobProgress.current().find { it.id == failingJob.id })
        assertTrue(true)
    }
}
