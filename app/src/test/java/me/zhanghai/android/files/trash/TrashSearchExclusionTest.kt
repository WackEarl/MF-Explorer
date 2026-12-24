/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import me.zhanghai.android.files.provider.common.WalkFileTreeSearchable
import me.zhanghai.android.files.provider.common.InMemoryFileSystem
import me.zhanghai.android.files.provider.common.resetProviderHooks
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashSearchExclusionTest {
    // Other test classes install the hooks of the app and leave them behind; this class works on
    // the default of the hook, in a run on its own as in a run with the others.
    @Before
    fun setUp() {
        resetProviderHooks()
    }

    @After
    fun tearDown() {
        resetProviderHooks()
    }

    private val fileSystem = InMemoryFileSystem()
        .directory("/.mfexplorer-trash")
        .file("/.mfexplorer-trash/id1/report-trashed.txt")
        .file("/storage/docs/report.txt")
        .directory("/storage/docs/.mfexplorer-trash")
        .file("/storage/docs/.mfexplorer-trash/report-nested.txt")

    private fun search(directory: String, query: String): Set<String> {
        val results = mutableSetOf<String>()
        WalkFileTreeSearchable.search(fileSystem.path(directory), query, 0) { paths ->
            results += paths.map { it.toString() }
        }
        return results
    }

    @Test
    fun searchDoesNotFindTheTrashFolderOrAnythingInIt() {
        val results = search("/", "report")

        // A folder with the trash name outside a storage root belongs to the user.
        assertEquals(
            setOf("/storage/docs/report.txt", "/storage/docs/.mfexplorer-trash/report-nested.txt"),
            results
        )
    }

    @Test
    fun searchDoesNotFindTheTrashFolderByItsName() {
        assertEquals(
            setOf("/storage/docs/.mfexplorer-trash"),
            search("/", "mfexplorer")
        )
    }

    // Guard: a search started inside the trash finds nothing. This already held before T-9,
    // which only narrowed which folders count as trash.
    @Test
    fun searchStartedInsideTheTrashFindsNothing() {
        assertTrue(search("/.mfexplorer-trash", "report").isEmpty())
    }

    @Test
    fun theTrashFolderNameIsRecognized() {
        assertTrue(TrashLocations.isTrashDirectoryName(".mfexplorer-trash"))
        assertFalse(TrashLocations.isTrashDirectoryName(".mfexplorer-trash-other"))
        assertTrue(TrashLocations.isInTrash(fileSystem.path("/.mfexplorer-trash/id1/a")))
        assertFalse(TrashLocations.isInTrash(fileSystem.path("/storage/.mfexplorer-trash/id1/a")))
        assertFalse(TrashLocations.isInTrash(fileSystem.path("/storage/docs/a")))
    }
}
