/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.os.Looper
import java.io.IOException
import java.io.InterruptedIOException
import java8.nio.file.Path
import me.zhanghai.android.files.trash.DeleteFromTrashJob
import me.zhanghai.android.files.trash.TrashStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Review #217, findings B-1 and B-2: a delete in the trash that fails asks the user (retry, skip,
 * cancel) instead of ending with an uninitialized service, and a cancel stops the job.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class DeleteWithPromptsTest {
    private val harness by lazy { FileJobTestHarness() }

    /** The number of dialogs the jobs asked for, counted before each request fails. */
    private var dialogRequests = 0

    @Before
    fun setUp() {
        ShadowToast.reset()
        ShadowBackgroundActivityStarter.reset()
        dialogRequests = 0
        ShadowBackgroundActivityStarter.beforeFailure = { dialogRequests++ }
    }

    private fun latestToast(): String {
        shadowOf(Looper.getMainLooper()).idle()
        return ShadowToast.getTextOfLatestToast()
    }

    private fun assertAskedInsteadOfCrashing() {
        assertEquals("dialogs asked for", 1, dialogRequests)
        val toast = latestToast()
        assertTrue(toast, ShadowBackgroundActivityStarter.FAILURE_MESSAGE in toast)
        assertFalse(toast, "lateinit" in toast || "has not been initialized" in toast)
    }

    private class DeleteWithPromptsJob(private val path: Path) : FileJob() {
        override fun run() {
            deleteRecursivelyWithPrompts(path)
        }
    }

    private fun trashWithTwoEntries(
        fs: me.zhanghai.android.files.testing.TestFileSystem
    ): Pair<Path, List<Path>> {
        val root = fs.path("/")
        val store = TrashStore(root)
        val containers = listOf("/one.txt", "/two.txt").map { name ->
            val moved = store.moveToTrash(fs.file(name, "x"))
            assertTrue("moved to the trash: $moved", moved is TrashStore.MoveResult.Moved)
            (moved as TrashStore.MoveResult.Moved).entry.container
        }
        return root to containers
    }

    @Test
    fun aFailingDeleteAsksTheUserInsteadOfCrashing() {
        val fs = harness.newFileSystem()
        val file = fs.file("/a/f.txt", "x")
        fs.onDelete = { throw IOException("boom") }

        harness.run(DeleteWithPromptsJob(file))

        assertAskedInsteadOfCrashing()
    }

    @Test
    fun emptyingTheTrashAsksWhenADeleteFails() {
        val fs = harness.newFileSystem()
        val (root, _) = trashWithTwoEntries(fs)
        fs.onDelete = { throw IOException("boom") }

        harness.run(DeleteFromTrashJob(root, null))

        assertAskedInsteadOfCrashing()
    }

    @Test
    fun cancellingTheDeleteStopsTheTrashJob() {
        val fs = harness.newFileSystem()
        val (root, containers) = trashWithTwoEntries(fs)
        var deletes = 0
        fs.onDelete = {
            deletes++
            throw InterruptedIOException("cancelled")
        }

        harness.run(DeleteFromTrashJob(root, null))

        assertEquals("delete calls", 1, deletes)
        // Both entries are still there: the first was not deleted, the second was not touched.
        for (container in containers) {
            harness.assertExists(fs, container.toString())
            harness.assertExists(fs, "$container/.trashinfo.json")
        }
    }

    /**
     * A trash entry whose metadata comes first in the folder, as a file system may list it: the
     * delete of the whole container then reaches the metadata before the item (ticket 495).
     */
    private fun entryWithMetadataFirst(
        fs: me.zhanghai.android.files.testing.TestFileSystem,
        id: String,
        oldLayout: Boolean = false
    ): String {
        val container = "/.mfexplorer-trash/$id"
        if (!fs.exists("/.mfexplorer-trash")) {
            fs.directory("/.mfexplorer-trash")
        }
        fs.directory(container)
        val layout = if (oldLayout) "" else "\"layout\":2,"
        fs.file(
            "$container/.trashinfo.json",
            "{\"version\":1,${layout}\"name\":\"x.txt\",\"originalPath\":\"docs/x.txt\"," +
                "\"deletedAt\":5}"
        )
        if (oldLayout) {
            fs.file("$container/x.txt", "x")
        } else {
            fs.directory("$container/item")
            fs.file("$container/item/x.txt", "x")
        }
        return container
    }

    /** Fails like a real file system: the file cannot be deleted and a folder with content neither. */
    private fun failOnTheItemFile(fs: me.zhanghai.android.files.testing.TestFileSystem) {
        fs.onDelete = { path ->
            if (path.endsWith("/x.txt") || fs.files().any { it.startsWith("$path/") }) {
                throw IOException("boom")
            }
        }
    }

    private fun assertEntryKept(
        fs: me.zhanghai.android.files.testing.TestFileSystem,
        root: Path,
        container: String,
        itemFile: String
    ) {
        harness.assertExists(fs, "$container/.trashinfo.json")
        harness.assertExists(fs, itemFile)
        val entry = TrashStore(root).list().single()
        assertEquals("docs/x.txt", entry.originalRelativePath)
    }

    @Test
    fun aSkippedItemKeepsTheMetadata() {
        val fs = harness.newFileSystem()
        val container = entryWithMetadataFirst(fs, "one")
        failOnTheItemFile(fs)

        harness.run(DeleteFromTrashJob(fs.path("/"), null))

        assertEquals("dialogs asked for", 1, dialogRequests)
        assertEntryKept(fs, fs.path("/"), container, "$container/item/x.txt")
    }

    @Test
    fun aSkippedItemAnsweredWithSkipKeepsTheEntry() {
        val fs = harness.newFileSystem()
        val container = entryWithMetadataFirst(fs, "one")
        failOnTheItemFile(fs)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        harness.run(DeleteFromTrashJob(fs.path("/"), null))

        // One dialog for the one file, not one more for each folder around it.
        assertEquals("dialogs asked for", 1, dialogRequests)
        assertEntryKept(fs, fs.path("/"), container, "$container/item/x.txt")
    }

    @Test
    fun aSkippedEntryDoesNotStopTheOthers() {
        val fs = harness.newFileSystem()
        val kept = entryWithMetadataFirst(fs, "one")
        val gone = entryWithMetadataFirst(fs, "two")
        fs.onDelete = { path ->
            if (path == "$kept/item/x.txt") {
                throw IOException("boom")
            }
        }
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        harness.run(DeleteFromTrashJob(fs.path("/"), null))

        harness.assertExists(fs, "$kept/.trashinfo.json")
        harness.assertExists(fs, "$kept/item/x.txt")
        harness.assertMissing(fs, gone)
    }

    @Test
    fun aCompletedDeleteRemovesTheWholeContainer() {
        val fs = harness.newFileSystem()
        val (root, containers) = trashWithTwoEntries(fs)

        harness.run(DeleteFromTrashJob(root, null))

        for (container in containers) {
            harness.assertMissing(fs, container.toString())
            harness.assertMissing(fs, "$container/.trashinfo.json")
            harness.assertMissing(fs, "$container/item")
        }
        assertEquals(0, dialogRequests)
    }

    @Test
    fun anOldLayoutEntryIsDeletedToo() {
        val fs = harness.newFileSystem()
        val container = entryWithMetadataFirst(fs, "old", oldLayout = true)

        harness.run(DeleteFromTrashJob(fs.path("/"), null))

        harness.assertMissing(fs, container)
        harness.assertMissing(fs, "$container/.trashinfo.json")
        harness.assertMissing(fs, "$container/x.txt")
    }

    @Test
    fun anOldLayoutEntryKeepsItsMetadataWhenTheDeleteFails() {
        val fs = harness.newFileSystem()
        val container = entryWithMetadataFirst(fs, "old", oldLayout = true)
        failOnTheItemFile(fs)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        harness.run(DeleteFromTrashJob(fs.path("/"), null))

        assertEntryKept(fs, fs.path("/"), container, "$container/x.txt")
    }
}
