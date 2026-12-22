/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The copies that "Open with" leaves in the cache are deleted after a day. */
class OpenCacheTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val now = 1_800_000_000_000L
    private val hour = 60 * 60 * 1000L

    private fun file(parent: File, name: String, modified: Long): File =
        File(parent, name).also {
            it.parentFile!!.mkdirs()
            it.writeText("x")
            assertTrue(it.setLastModified(modified))
        }

    private fun clean(directory: File) = OpenCache.clean(directory, nowMillis = now)

    @Test
    fun aFileOlderThanADayIsDeletedAndANewerOneStays() {
        val directory = temporaryFolder.newFolder("open_cache")
        val old = file(directory, "old.bin", now - 48 * hour)
        val fresh = file(directory, "fresh.bin", now - hour)

        clean(directory)

        assertFalse(old.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun aFolderWithOnlyOldFilesGoesAndOneWithAFreshFileStays() {
        val directory = temporaryFolder.newFolder("open_cache")
        val oldFile = file(directory, "a/b/old.bin", now - 48 * hour)
        val mixedOld = file(directory, "c/old.bin", now - 48 * hour)
        val mixedFresh = file(directory, "c/fresh.bin", now - hour)

        clean(directory)

        assertFalse(oldFile.exists())
        assertFalse(File(directory, "a").exists())
        assertFalse(mixedOld.exists())
        assertTrue(mixedFresh.exists())
    }

    @Test
    fun aFileFromTheFutureIsNotOld() {
        val directory = temporaryFolder.newFolder("open_cache")
        val future = file(directory, "future.bin", now + 48 * hour)

        clean(directory)

        assertTrue(future.exists())
    }

    @Test
    fun aMissingFolderIsNotAnError() {
        clean(File(temporaryFolder.root, "missing"))
    }

    @Test
    fun theFolderItselfStaysWhenItIsEmptied() {
        val directory = temporaryFolder.newFolder("open_cache")
        file(directory, "old.bin", now - 48 * hour)
        directory.setLastModified(now - 48 * hour)

        clean(directory)

        assertTrue(directory.isDirectory)
        assertEquals(0, directory.list()!!.size)
    }
}
