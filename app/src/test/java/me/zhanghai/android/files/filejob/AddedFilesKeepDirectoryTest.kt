/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.io.IOException
import java8.nio.file.spi.FileSystemProvider
import me.zhanghai.android.files.provider.common.RecursiveDeleteProvider
import me.zhanghai.android.files.provider.document.DocumentFileSystemProvider
import me.zhanghai.android.files.provider.webdav.WebDavFileSystemProvider
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A file that is added to a directory after it was listed must not be deleted together with the
 * directory by a provider that deletes recursively.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class AddedFilesKeepDirectoryTest {
    private val harness by lazy { FileJobTestHarness() }
    private val sourceFs by lazy {
        harness.newFileSystem("src").also { it.deletesRecursively = true }
    }
    private val targetFs by lazy { harness.newFileSystem("dst") }

    private var dialogRequests = 0
    private val deleteCalls = mutableListOf<String>()
    private val listCalls = mutableListOf<String>()

    @Before
    fun setUp() {
        ShadowBackgroundActivityStarter.reset()
        ShadowBackgroundActivityStarter.beforeFailure = { dialogRequests++ }
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE
        sourceFs.directory("/a")
        sourceFs.directory("/a/folder")
        sourceFs.file("/a/folder/one.txt", "one")
        sourceFs.file("/a/folder/two.txt", "two")
        targetFs.directory("/b")
        sourceFs.onList = { listCalls += it }
    }

    @After
    fun tearDown() {
        ShadowBackgroundActivityStarter.reset()
    }

    /** Adds [added] while [trigger] is deleted, so after its directory has been listed. */
    private fun addWhileDeleting(trigger: String, added: String) {
        sourceFs.onDelete = { path ->
            deleteCalls += path
            if (path == trigger) {
                sourceFs.file(added, "new")
            }
        }
    }

    private fun move() {
        harness.run(MoveFileJob(listOf(sourceFs.path("/a/folder")), targetFs.path("/b")))
    }

    private fun delete() {
        harness.run(DeleteFileJob(listOf(sourceFs.path("/a/folder"))))
    }

    private fun assertOnlyStayed(vararg paths: String) {
        assertEquals(listOf("/", "/a", "/a/folder") + paths, sourceFs.files())
        assertEquals("dialogs asked for", 1, dialogRequests)
    }

    private fun assertMoved() {
        harness.assertText(targetFs, "/b/folder/one.txt", "one")
        harness.assertText(targetFs, "/b/folder/two.txt", "two")
    }

    @Test
    fun aFileAddedDuringAMoveStays() {
        addWhileDeleting("/a/folder/one.txt", "/a/folder/new.txt")

        move()

        assertOnlyStayed("/a/folder/new.txt")
        assertMoved()
    }

    @Test
    fun aFileAddedDuringADeleteStays() {
        addWhileDeleting("/a/folder/one.txt", "/a/folder/new.txt")

        delete()

        assertOnlyStayed("/a/folder/new.txt")
    }

    @Test
    fun aFileAddedToASubdirectoryKeepsAllParentsWithOneDialog() {
        sourceFs.directory("/a/folder/sub")
        sourceFs.file("/a/folder/sub/three.txt", "three")
        addWhileDeleting("/a/folder/sub/three.txt", "/a/folder/sub/new.txt")

        move()

        assertOnlyStayed("/a/folder/sub", "/a/folder/sub/new.txt")
        assertMoved()
    }

    @Test
    fun aFileAddedUnderTheNameOfAMovedFileStays() {
        addWhileDeleting("/a/folder/two.txt", "/a/folder/one.txt")

        move()

        assertOnlyStayed("/a/folder/one.txt")
        assertEquals("new", sourceFs.content("/a/folder/one.txt"))
        assertMoved()
    }

    @Test
    fun retryingDeletesTheFolderOnceTheAddedFileIsGone() {
        addWhileDeleting("/a/folder/one.txt", "/a/folder/new.txt")
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.POSITIVE
        ShadowBackgroundActivityStarter.beforeFailure = {
            dialogRequests++
            sourceFs.provider().delete(sourceFs.path("/a/folder/new.txt"))
        }

        move()

        assertEquals(listOf("/", "/a"), sourceFs.files())
        assertEquals("dialogs asked for", 1, dialogRequests)
        assertMoved()
    }

    @Test
    fun aFailingSecondListingKeepsTheFolderWithoutDeletingIt() {
        addWhileDeleting("", "")
        // The scan and the move list the folder first; the third listing is the check.
        sourceFs.onList = { path ->
            listCalls += path
            if (path == "/a/folder" && listCalls.count { it == path } == 3) {
                throw IOException("boom")
            }
        }

        move()

        assertOnlyStayed()
        assertFalse("/a/folder" in deleteCalls)
        assertMoved()
    }

    @Test
    fun aMoveWithNothingAddedDeletesTheSource() {
        move()

        assertEquals(listOf("/", "/a"), sourceFs.files())
        assertEquals("dialogs asked for", 0, dialogRequests)
        assertEquals("listings", 3, listCalls.count { it == "/a/folder" })
        assertMoved()
    }

    @Test
    fun aProviderThatDeletesOnlyEmptyDirectoriesIsNotListedAgain() {
        sourceFs.deletesRecursively = false

        move()

        assertEquals("listings", 2, listCalls.count { it == "/a/folder" })
        assertMoved()
    }

    @Test
    fun webDavAndDocumentProvidersDeleteRecursively() {
        val providers = listOf<FileSystemProvider>(
            WebDavFileSystemProvider, DocumentFileSystemProvider
        )

        for (provider in providers) {
            assertTrue((provider as? RecursiveDeleteProvider)?.deletesRecursively == true)
        }
    }
}
