/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import me.zhanghai.android.files.provider.common.toByteString
import org.junit.Assert.assertTrue
import org.junit.Test

/** The temporary file of a local copy is named like the ones of the remote providers. */
class LinuxTempSiblingTest {
    @Test
    fun theTemporaryFileIsAHiddenSiblingOfTheTarget() {
        val temp = LinuxCopyMove.tempSibling("/sdcard/Download/photo.jpg".toByteString()).toString()
        assertTrue(temp, Regex("""/sdcard/Download/\.photo\.jpg\.mftmp\d+""").matches(temp))
    }

    @Test
    fun aTargetWithoutParentGetsATemporaryFileWithoutParent() {
        val temp = LinuxCopyMove.tempSibling("photo.jpg".toByteString()).toString()
        assertTrue(temp, Regex("""\.photo\.jpg\.mftmp\d+""").matches(temp))
    }
}
