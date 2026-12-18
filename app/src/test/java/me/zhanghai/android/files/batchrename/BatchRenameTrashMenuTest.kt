/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** Batch rename is not offered in the trash or for items in it. */
class BatchRenameTrashMenuTest {
    @Test
    fun batchRenameMenuItemIsHiddenForTrashPaths() {
        val source = File("src/main/java/me/zhanghai/android/files/filelist/FileListFragment.kt")
        assertTrue("source not found from ${File("").absolutePath}", source.isFile)
        val text = source.readText()
        val start = text.indexOf("menu.findItem(R.id.action_batch_rename).isVisible =")
        assertTrue("batch rename menu condition not found", start >= 0)
        // The condition runs from the assignment to the closing parenthesis of the block.
        val end = text.indexOf("\n        }", start)
        val condition = text.substring(start, end)
        assertTrue(condition, "!TrashLocations.isInTrash(viewModel.currentPath)" in condition)
        assertTrue(condition, "files.none { TrashLocations.isInTrash(it.path) }" in condition)
        assertTrue("BatchRenameTrash must not be used any more", "BatchRenameTrash" !in text)
    }
}
