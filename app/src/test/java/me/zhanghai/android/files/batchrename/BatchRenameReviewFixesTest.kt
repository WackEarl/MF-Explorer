/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.io.File
import java8.nio.file.Path
import me.zhanghai.android.files.trash.TrashLocations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRenameReviewFixesTest {
    // M-2: skipped, failed and cancelled items are counted for the summary.
    @Test
    fun summaryCountsEveryOutcome() {
        val result = BatchRenameResult(
            listOf(
                BatchRenameOutcome.RENAMED, BatchRenameOutcome.SKIPPED, BatchRenameOutcome.SKIPPED,
                BatchRenameOutcome.FAILED, BatchRenameOutcome.UNCHANGED
            ),
            listOf("x", "b", "c", "d", "e"), false
        )
        val summary = BatchRenameSummary.of(result)
        assertEquals(1, summary.renamed)
        assertEquals(2, summary.skipped)
        assertEquals(1, summary.failed)
        assertEquals(0, summary.notRun)
        assertFalse(summary.canceled)
        assertTrue(summary.leftovers.isEmpty())
        assertFalse(summary.isPlainSuccess)
    }

    @Test
    fun summaryOfPlainSuccessAndOfNothingToDo() {
        val success = BatchRenameSummary.of(
            BatchRenameResult(
                listOf(BatchRenameOutcome.RENAMED, BatchRenameOutcome.UNCHANGED),
                listOf("x", "b"), false
            )
        )
        assertTrue(success.isPlainSuccess)
        val nothing = BatchRenameSummary.of(
            BatchRenameResult(listOf(BatchRenameOutcome.UNCHANGED), listOf("a"), false)
        )
        assertTrue(nothing.isEmpty)
    }

    @Test
    fun summaryReportsCancelAndLeftoverTemporaryNames() {
        val canceled = BatchRenameSummary.of(
            BatchRenameResult(
                listOf(BatchRenameOutcome.RENAMED, BatchRenameOutcome.NOT_RUN),
                listOf("x", "b"), true
            )
        )
        assertTrue(canceled.canceled)
        assertEquals(1, canceled.notRun)
        assertFalse(canceled.isPlainSuccess)
        val leftover = BatchRenameSummary.of(
            BatchRenameResult(
                listOf(BatchRenameOutcome.SKIPPED), listOf("mf-rename-1-2-a.txt"), false
            ),
            listOf("mf-rename-1-2-a.txt")
        )
        assertEquals(listOf("mf-rename-1-2-a.txt"), leftover.leftovers)
        assertFalse(leftover.isPlainSuccess)
    }

    // M-4: the trash folder and anything inside it cannot be batch renamed.
    @Test
    fun trashPathsAreRecognised() {
        assertTrue(TrashLocations.isInTrash(testPath("/.mfexplorer-trash")))
        assertTrue(TrashLocations.isInTrash(testPath("/.mfexplorer-trash/1/a.txt")))
        assertFalse(TrashLocations.isInTrash(testPath("/storage/emulated/0/DCIM")))
        assertFalse(TrashLocations.isInTrash(testPath("/.mfexplorer-trash-other")))
    }

    private fun testPath(path: String): Path = JvmTestFileSystem(File(".")).path(path)

    // M-5/M-7: which storages compare names case-insensitively and reject certain characters.
    @Test
    fun storageRulesFollowThePath() {
        assertTrue(BatchRenameStorageRules.isCaseInsensitive(isLinux = false, isSmb = true, isDocument = false, path = "smb://s/share/a"))
        assertTrue(BatchRenameStorageRules.hasRestrictedCharacters(isLinux = false, isSmb = true, isDocument = false, path = "smb://s/share/a"))
        assertFalse(BatchRenameStorageRules.isCaseInsensitive(isLinux = true, isSmb = false, isDocument = false, path = "/data/data/x"))
        assertTrue(BatchRenameStorageRules.isCaseInsensitive(isLinux = true, isSmb = false, isDocument = false, path = "/storage/emulated/0/DCIM"))
    }
}
