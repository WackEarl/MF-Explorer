/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.io.File
import java.io.IOException
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.trash.TrashLocations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Cosmetic findings N-1 to N-3 of the batch rename review. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatchRenameCosmeticFixesTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    // N-1: the trash folder is recognised regardless of case, as the trash itself does.
    @Test
    fun trashPathsAreRecognisedRegardlessOfCase() {
        assertTrue(TrashLocations.isInTrash(testPath("/.MFEXPLORER-TRASH")))
        assertTrue(TrashLocations.isInTrash(testPath("/.Mfexplorer-Trash/1/a.txt")))
        assertTrue(TrashLocations.isInTrash(testPath("/.MFExplorer-Trash/files/a")))
        assertTrue(TrashLocations.isInTrash(testPath("/.mfexplorer-trash")))
        assertFalse(TrashLocations.isInTrash(testPath("/storage/emulated/0/DCIM")))
        assertFalse(TrashLocations.isInTrash(testPath("/.mfexplorer-trash-other")))
        // A folder of that name outside the root of a storage belongs to the user.
        assertFalse(TrashLocations.isInTrash(testPath("/home/me/.mfexplorer-trash/a")))
    }

    private fun testPath(path: String): Path = JvmTestFileSystem(File(".")).path(path)

    // N-2: leftover temporary names are reported with their folder.
    @Test
    fun leftoversAreReportedWithTheirFolder() {
        assumeTrue(System.getProperty("user.name") != "root")
        val fs = JvmTestFileSystem(temporaryFolder.newFolder())
        val root = fs.path("/dir")
        java8.nio.file.Files.createDirectory(root)
        for (file in listOf("a.txt", "b.txt", "taken.txt")) {
            java8.nio.file.Files.write(root.resolve(file), "x".toByteArray())
        }
        val folder = File(temporaryFolder.root.listFiles()!!.first(), "dir")
        val conflicts = object : BatchRenameConflictHandler {
            override fun onConflict(
                parent: String, source: String, current: String, target: String,
                allowReplace: Boolean, suggestedName: String
            ): BatchRenameConflictDecision {
                folder.setWritable(false)
                throw IOException("target vanished")
            }

            override fun onError(
                parent: String, source: String, target: String, exception: IOException
            ): Boolean = false
        }
        try {
            val fileSystem = object : BatchRenameFileSystem {
                override fun exists(parent: String, name: String): Boolean =
                    java8.nio.file.Files.exists(
                        fs.path(parent).resolve(name), java8.nio.file.LinkOption.NOFOLLOW_LINKS
                    )

                override fun move(parent: String, from: String, to: String) {
                    val p: Path = fs.path(parent)
                    p.resolve(from).moveTo(p.resolve(to))
                }

                override fun isDirectory(parent: String, name: String): Boolean =
                    java8.nio.file.Files.isDirectory(fs.path(parent).resolve(name))

                override fun delete(parent: String, name: String) {
                    File(folder, name).deleteRecursively()
                }
            }
            val result = BatchRenameExecutor(fileSystem, conflicts, { "tmp-$it" }).execute(
                listOf(
                    BatchRenameEntry("/dir", "a.txt", "taken.txt"),
                    BatchRenameEntry("/dir", "b.txt", "c.txt")
                )
            )
            assertNotNull(result.error)
            assertEquals(listOf("/dir/tmp-0", "/dir/tmp-1"), result.leftoverTemporaryNames.sorted())
        } finally {
            folder.setWritable(true)
        }
    }

    // N-3: the mounted file system type decides, the path is only the fallback.
    @Test
    fun storageRulesUseTheFileSystemType() {
        // A FAT-formatted stick mounted below /mnt, and one mounted elsewhere.
        assertTrue(linux("/mnt/media_rw/1234-ABCD/DCIM", "vfat"))
        assertTrue(linux("/data/somewhere", "exfat"))
        // An ext4 volume below /storage is case-sensitive.
        assertFalse(linux("/storage/1234-ABCD/docs", "ext4"))
        assertFalse(linux("/mnt/usb", "f2fs"))
        // Types that say nothing about names fall back to the path.
        assertTrue(linux("/storage/emulated/0/DCIM", "fuse"))
        assertFalse(linux("/data/data/x", "fuse"))
        assertTrue(linux("/storage/emulated/0/DCIM", null))
        assertFalse(linux("/data/data/x", null))
        // Unchanged for the other providers.
        assertTrue(
            BatchRenameStorageRules.isCaseInsensitive(false, true, false, "smb://s/share/a", null)
        )
        assertTrue(
            BatchRenameStorageRules.hasRestrictedCharacters(
                true, false, false, "/data/somewhere", "vfat"
            )
        )
    }

    private fun linux(path: String, type: String?): Boolean =
        BatchRenameStorageRules.isCaseInsensitive(true, false, false, path, type)
}
