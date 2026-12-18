/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrashViewerRemovalTest {
    @Test
    fun theImageStaysWhileTheTrashJobIsStillRunning() {
        assertFalse(shouldRemoveAfterTrashMove(jobFinished = false, fileStillExists = false))
        assertFalse(shouldRemoveAfterTrashMove(jobFinished = false, fileStillExists = true))
    }

    @Test
    fun theImageIsRemovedOnceItWasTrashedOrDeleted() {
        assertTrue(shouldRemoveAfterTrashMove(jobFinished = true, fileStillExists = false))
    }

    @Test
    fun theImageStaysWhenSkipKeepsTheFile() {
        assertFalse(shouldRemoveAfterTrashMove(jobFinished = true, fileStillExists = true))
    }
}
