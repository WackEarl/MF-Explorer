/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.common

import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #512: the default of [ProviderHooks.isInTrash] looks at the structure of the path only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashPathDefaultsTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun linux(path: String): Path = Paths.get(path)

    @Test
    fun aLinuxPathIsInTheTrashOnlyDirectlyUnderAStorageRoot() {
        val cases = mapOf(
            "/.mfexplorer-trash" to true,
            "/.mfexplorer-trash/id1/x" to true,
            "/storage/emulated/0/.mfexplorer-trash/a" to true,
            "/storage/1234-5678/.MFEXPLORER-TRASH/a" to true,
            // Directly under /storage/emulated, on purpose.
            "/storage/emulated/.mfexplorer-trash" to true,
            // /storage/docs is a direct child of /storage, so a storage root.
            "/storage/docs/.mfexplorer-trash/x" to true,
            "/storage/docs/sub/.mfexplorer-trash/x" to false,
            "/data/user/0/app/.mfexplorer-trash" to false,
            "/storage/.mfexplorer-trash" to false,
            "/storage/emulated/0/Download/a" to false,
            "/storage/emulated/0" to false,
            "/" to false
        )
        for ((path, expected) in cases) {
            assertEquals(path, expected, TrashPathDefaults.isInTrash(linux(path)))
        }
    }

    @Test
    fun aRelativePathIsNeverInTheTrash() {
        assertFalse(TrashPathDefaults.isInTrash(linux(".mfexplorer-trash/a")))
        assertFalse(TrashPathDefaults.isInTrash(linux("a/.mfexplorer-trash")))
    }

    @Test
    fun aPathOfAnotherFileSystemCountsOnlyUnderItsRoot() {
        val fileSystem = InMemoryFileSystem()
        assertTrue(TrashPathDefaults.isInTrash(fileSystem.path("/.mfexplorer-trash/id1")))
        assertFalse(TrashPathDefaults.isInTrash(fileSystem.path("/storage/.mfexplorer-trash/id1")))
        assertFalse(TrashPathDefaults.isInTrash(fileSystem.path("/storage/docs/a")))
    }

    @Test
    fun theNameIgnoresCase() {
        assertTrue(TrashPathDefaults.isDirectoryName(".MfExplorer-Trash"))
        assertFalse(TrashPathDefaults.isDirectoryName(".mfexplorer-trash-other"))
        assertFalse(TrashPathDefaults.isDirectoryName(null))
    }
}
