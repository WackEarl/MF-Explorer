/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRenameStorageFoldersTest {
    @Test
    fun eachFolderIsAskedOnceAndAMatchInTheSecondOneCounts() {
        val paths = List(3000) { if (it < 1500) "/data/a/$it" else "/storage/b/$it" }
        val asked = mutableListOf<String>()

        val storage = BatchRenameStorageRules.ofFolders(paths, { it.substringBeforeLast('/') }) {
            asked += it
            val shared = it.startsWith("/storage")
            BatchRenameStorage(shared, shared)
        }

        assertEquals(listOf("/data/a", "/storage/b"), asked)
        assertTrue(storage.isCaseInsensitive)
        assertTrue(storage.hasRestrictedCharacters)
    }

    @Test
    fun aPathWithoutAParentStandsForItself() {
        val asked = mutableListOf<String>()

        BatchRenameStorageRules.ofFolders(listOf("/"), { null }) {
            asked += it
            BatchRenameStorage(false, false)
        }

        assertEquals(listOf("/"), asked)
    }
}
