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
        }
    }
}
