/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.io.IOException
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A source directory may only be deleted when everything in it was moved or deleted: some
 * providers, such as WebDAV, delete a directory together with what is still in it.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class SkippedFilesKeepDirectoryTest(private val deletesRecursively: Boolean) {
    private val harness by lazy { FileJobTestHarness() }
    private val sourceFs by lazy {
        harness.newFileSystem("src").also { it.deletesRecursively = deletesRecursively }
    }
    private val targetFs by lazy { harness.newFileSystem("dst") }

    private var dialogRequests = 0

    @Before
    fun setUp() {
        ShadowBackgroundActivityStarter.reset()
        ShadowBackgroundActivityStarter.beforeFailure = { dialogRequests++ }
        sourceFs.directory("/a")
        targetFs.directory("/b")
    }

    @After
    fun tearDown() {
        ShadowBackgroundActivityStarter.reset()
    }

    private fun TestFileSystem.tree(vararg entries: String) {
        for (entry in entries) {
            if (entry.endsWith("/")) {
                directory(entry.removeSuffix("/"))
            } else {
                file(entry, "$scheme:$entry")
            }
        }
    }

    private val TestFileSystem.scheme: String
        get() = provider().scheme

    private fun assertOriginal(fs: TestFileSystem, path: String) {
        harness.assertText(fs, path, "${fs.scheme}:$path")
    }

    private fun assertMoved(name: String) {
        harness.assertMissing(sourceFs, "/a/$name")
        harness.assertText(targetFs, "/b/$name", "src:/a/$name")
    }

    /** Merges directories, except those in [skipped], and answers a file conflict with [action]. */
    private fun answerConflicts(action: FileJobConflictAction, vararg skipped: String) {
        ShadowBackgroundActivityStarter.conflictAnswer = { args ->
            val isDirectory = args.sourceFile.attributesNoFollowLinks.isDirectory
            if (isDirectory && args.sourceFile.path.toString() !in skipped) {
                FileJobConflictAction.MERGE_OR_REPLACE
            } else {
                action
            }
        }
    }

    private fun moveFolder() {
        harness.run(MoveFileJob(listOf(sourceFs.path("/a/folder")), targetFs.path("/b")))
    }

    private fun mergeWithConflictOnTwo(action: FileJobConflictAction) {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/two.txt", "/a/folder/three.txt"
        )
        targetFs.tree("/b/folder/", "/b/folder/two.txt")
        answerConflicts(action)
        moveFolder()
    }

    private fun assertOnlyTwoStayed() {
        assertOriginal(sourceFs, "/a/folder/two.txt")
        harness.assertExists(sourceFs, "/a/folder")
        assertOriginal(targetFs, "/b/folder/two.txt")
        assertMoved("folder/one.txt")
        assertMoved("folder/three.txt")
    }

    @Test
    fun aSkippedFileStaysInTheSource() {
        mergeWithConflictOnTwo(FileJobConflictAction.SKIP)

        assertOnlyTwoStayed()
        assertEquals("dialogs asked for", 2, dialogRequests)
    }

    @Test
    fun aSkippedFileTwoLevelsDeepKeepsAllParents() {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/deep/",
            "/a/folder/sub/deep/two.txt", "/a/folder/gone/", "/a/folder/gone/three.txt"
        )
        targetFs.tree(
            "/b/folder/", "/b/folder/sub/", "/b/folder/sub/deep/", "/b/folder/sub/deep/two.txt"
        )
        answerConflicts(FileJobConflictAction.SKIP)

        moveFolder()

        assertOriginal(sourceFs, "/a/folder/sub/deep/two.txt")
        harness.assertExists(sourceFs, "/a/folder/sub/deep")
        harness.assertExists(sourceFs, "/a/folder/sub")
        harness.assertExists(sourceFs, "/a/folder")
        assertMoved("folder/one.txt")
        assertMoved("folder/gone/three.txt")
        harness.assertMissing(sourceFs, "/a/folder/gone")
    }

    @Test
    fun aSkippedSubdirectoryStaysWithItsContent() {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/two.txt"
        )
        targetFs.tree("/b/folder/", "/b/folder/sub/")
        answerConflicts(FileJobConflictAction.SKIP, "/a/folder/sub")

        moveFolder()

        assertOriginal(sourceFs, "/a/folder/sub/two.txt")
        harness.assertExists(sourceFs, "/a/folder/sub")
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertMissing(targetFs, "/b/folder/sub/two.txt")
        assertMoved("folder/one.txt")
    }

    private fun moveWithCopyErrorOnTwo(answer: FileJobErrorAction) {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/two.txt", "/a/folder/three.txt"
        )
        sourceFs.onRead = { path, _ ->
            if (path == "/a/folder/two.txt") {
                throw IOException("boom")
            }
        }
        ShadowBackgroundActivityStarter.answer = answer
        moveFolder()
    }

    private fun assertTwoStayedAfterCopyError() {
        assertEquals("dialogs asked for", 1, dialogRequests)
        assertOriginal(sourceFs, "/a/folder/two.txt")
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertMissing(targetFs, "/b/folder/two.txt")
        assertMoved("folder/one.txt")
        assertMoved("folder/three.txt")
    }

    @Test
    fun aFileSkippedAfterACopyErrorStays() {
        moveWithCopyErrorOnTwo(FileJobErrorAction.NEGATIVE)

        assertTwoStayedAfterCopyError()
    }

    @Test
    fun closingTheConflictDialogCountsAsSkipping() {
        mergeWithConflictOnTwo(FileJobConflictAction.CANCELED)

        assertOnlyTwoStayed()
    }

    @Test
    fun closingTheErrorDialogCountsAsSkipping() {
        moveWithCopyErrorOnTwo(FileJobErrorAction.CANCELED)

        assertTwoStayedAfterCopyError()
    }

    @Test
    fun cancellingTheMoveDeletesNothingMore() {
        mergeWithConflictOnTwo(FileJobConflictAction.CANCEL)

        assertEquals(
            listOf("delete /a/folder/one.txt"),
            sourceFs.operations.filter { it.startsWith("delete ") }
        )
        assertOriginal(sourceFs, "/a/folder/two.txt")
        assertOriginal(sourceFs, "/a/folder/three.txt")
        harness.assertExists(sourceFs, "/a/folder")
        assertMoved("folder/one.txt")
    }

    @Test
    fun skippingAllKeepsEverySkippedFile() {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/two.txt", "/a/folder/three.txt"
        )
        targetFs.tree("/b/folder/", "/b/folder/one.txt", "/b/folder/two.txt")
        answerConflicts(FileJobConflictAction.SKIP)
        ShadowBackgroundActivityStarter.answerIsAll = { args ->
            !args.sourceFile.attributesNoFollowLinks.isDirectory
        }

        moveFolder()

        // One for the directory and one for both files.
        assertEquals("dialogs asked for", 2, dialogRequests)
        assertOriginal(sourceFs, "/a/folder/one.txt")
        assertOriginal(sourceFs, "/a/folder/two.txt")
        harness.assertExists(sourceFs, "/a/folder")
        assertMoved("folder/three.txt")
    }

    @Test
    fun aCompleteMoveDeletesTheSource() {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/two.txt"
        )
        targetFs.tree("/b/folder/", "/b/folder/one.txt")
        answerConflicts(FileJobConflictAction.MERGE_OR_REPLACE)

        moveFolder()

        assertEquals(listOf("/", "/a"), sourceFs.files())
        assertMoved("folder/one.txt")
        assertMoved("folder/sub/two.txt")
    }

    @Test
    fun aSubdirectoryThatCouldNotBeDeletedKeepsItsParent() {
        sourceFs.tree(
            "/a/folder/", "/a/folder/sub/", "/a/folder/sub/one.txt"
        )
        failToDelete("/a/folder/sub")
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        moveFolder()

        assertEquals("dialogs asked for", 1, dialogRequests)
        harness.assertExists(sourceFs, "/a/folder/sub")
        harness.assertExists(sourceFs, "/a/folder")
        assertMoved("folder/sub/one.txt")
    }

    private fun failToDelete(failingPath: String) {
        sourceFs.onDelete = { path ->
            if (path == failingPath) {
                throw IOException("boom")
            }
        }
    }

    private fun deleteFolderFailingOnTwo(answer: FileJobErrorAction) {
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/two.txt",
            "/a/folder/three.txt"
        )
        failToDelete("/a/folder/sub/two.txt")
        ShadowBackgroundActivityStarter.answer = answer
        harness.run(DeleteFileJob(listOf(sourceFs.path("/a/folder"))))
    }

    private fun assertOnlyTwoIsLeftAfterDelete() {
        // One dialog for the file, none for the directories around it.
        assertEquals("dialogs asked for", 1, dialogRequests)
        assertOriginal(sourceFs, "/a/folder/sub/two.txt")
        harness.assertExists(sourceFs, "/a/folder/sub")
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertMissing(sourceFs, "/a/folder/one.txt")
        harness.assertMissing(sourceFs, "/a/folder/three.txt")
    }

    @Test
    fun aFileSkippedWhileDeletingKeepsItsDirectories() {
        deleteFolderFailingOnTwo(FileJobErrorAction.NEGATIVE)

        assertOnlyTwoIsLeftAfterDelete()
    }

    @Test
    fun closingTheDeleteErrorDialogCountsAsSkipping() {
        deleteFolderFailingOnTwo(FileJobErrorAction.CANCELED)

        assertOnlyTwoIsLeftAfterDelete()
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "deletesRecursively={0}")
        fun parameters(): List<Array<Any>> = listOf(arrayOf(true), arrayOf(false))
    }
}
