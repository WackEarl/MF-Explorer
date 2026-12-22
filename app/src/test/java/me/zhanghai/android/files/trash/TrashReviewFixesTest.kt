/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
import java.io.IOException
import java.nio.file.Files as NioFiles
import java8.nio.file.Path
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.common.createDirectory
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAllBytes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Regression tests for the review findings T-2, T-6, T-7, T-8 and T-9 of PR #164. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashReviewFixesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var base: File
    private lateinit var fileSystem: JvmTestFileSystem
    private lateinit var root: Path
    private lateinit var store: TrashStore

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
        me.zhanghai.android.files.settings.Settings.ROOT_STRATEGY.putValue(
            me.zhanghai.android.files.provider.root.RootStrategy.NEVER
        )
        me.zhanghai.android.files.app.installProviderHooks()
        base = folder.newFolder("storage")
        fileSystem = JvmTestFileSystem(base)
        root = fileSystem.path("/")
        store = TrashStore(root)
    }

    private fun file(relative: String, content: String = "content"): Path {
        val path = root.resolve(relative)
        path.parent.createDirectoriesIfMissing()
        path.newOutputStream().use { it.write(content.toByteArray()) }
        return path
    }

    private fun read(path: Path) = String(path.readAllBytes())

    private fun moved(path: Path): TrashEntry {
        val result = store.moveToTrash(path)
        assertTrue("moved to trash: $result", result is TrashStore.MoveResult.Moved)
        return (result as TrashStore.MoveResult.Moved).entry
    }

    // T-2

    @Test
    fun anItemNamedLikeTheMetadataFileIsListedRestorableAndDeletable() {
        val path = file(".trashinfo.json", "user data")

        val entry = moved(path)

        val listed = store.list().single()
        assertEquals(".trashinfo.json", listed.name)
        assertEquals(".trashinfo.json", listed.originalRelativePath)
        assertEquals("user data", read(listed.item))
        assertEquals("user data", read(entry.item))

        val target = (store.prepareRestore(listed) as TrashStore.RestoreTarget.Ready).target
        assertEquals(path, target)
    }

    // Guard: an item named like the item subfolder must stay listed in the new layout.
    @Test
    fun anItemNamedLikeTheItemSubfolderIsListed() {
        moved(file(TrashStore.ITEM_DIRECTORY_NAME, "user data"))

        val listed = store.list().single()
        assertEquals(TrashStore.ITEM_DIRECTORY_NAME, listed.name)
        assertEquals("user data", read(listed.item))
    }

    @Test
    fun aFolderNamedLikeTheMetadataFileKeepsItsContents() {
        file(".trashinfo.json/inside.txt", "inside")

        moved(root.resolve(".trashinfo.json"))

        val listed = store.list().single()
        assertEquals("inside", read(listed.item.resolve("inside.txt")))
    }

    // T-7

    @Test
    fun theMetadataIsThereAsSoonAsTheItemIsInTheTrash() {
        val entry = moved(file("photos/a.jpg"))

        assertTrue(File(base, ".mfexplorer-trash/${entry.container.fileName}/.trashinfo.json").isFile)
        // T-7: written before the move, so an item in the trash always knows where it came from,
        // even if the process ends right after the move.
        assertEquals(listOf(true), fileSystem.metadataWrittenBeforeMove)
    }

    // Guard: when the trash folder itself cannot be created, the item stays in place.
    @Test
    fun whenTheMetadataCannotBeWrittenTheItemIsNotMoved() {
        val path = file("a.txt", "keep")
        // A file where the trash folder should be: the trash folder cannot be created.
        File(base, ".mfexplorer-trash").writeText("not a folder")

        val result = store.moveToTrash(path)

        assertTrue(result is TrashStore.MoveResult.NotMoved)
        assertEquals("keep", read(path))
    }

    @Test
    fun whenOnlyTheMetadataFileCannotBeWrittenTheItemIsNotMoved() {
        val path = file("a.txt", "keep")
        fileSystem.failMetadataWrites = true

        val result = store.moveToTrash(path)

        // T-7: the metadata is written before the move, so its failure leaves the item in place
        // instead of putting it into the trash without its original location.
        assertTrue(result is TrashStore.MoveResult.NotMoved)
        assertEquals("keep", read(path))
        assertTrue(store.list().isEmpty())
        assertEquals("no container left behind", 0, File(base, ".mfexplorer-trash").listFiles()!!.size)
    }

    @Test
    fun aContainerLeftBehindBeforeTheMoveIsNotListed() {
        val container = File(base, ".mfexplorer-trash/leftover")
        File(container, "item").mkdirs()
        File(container, ".trashinfo.json")
            .writeText("""{"name":"a.txt","originalPath":"a.txt","deletedAt":1}""")

        assertTrue(store.list().isEmpty())
    }

    // T-8

    @Test
    fun restoreRefusesAParentFolderThatIsASymbolicLink() {
        val path = file("photos/a.jpg", "image")
        val entry = moved(path)
        val outside = folder.newFolder("outside")
        val linked = NioFiles.delete(File(base, "photos").toPath()).let {
            try {
                NioFiles.createSymbolicLink(File(base, "photos").toPath(), outside.toPath())
                true
            } catch (e: Exception) {
                false
            }
        }
        assumeTrue("symbolic links are supported", linked)

        var failed = false
        try {
            store.prepareRestore(entry)
        } catch (e: IOException) {
            failed = true
        }

        assertTrue("restore through a symbolic link is refused", failed)
        assertFalse(File(outside, "a.jpg").exists())
        assertTrue(entry.item.exists())
    }

    // Guard: the symbolic link check of T-8 must not stop missing parent folders from being
    // created again.
    @Test
    fun restoreStillRecreatesMissingParentFolders() {
        val path = file("photos/2026/a.jpg", "image")
        val entry = moved(path)
        File(base, "photos/2026").delete()
        File(base, "photos").delete()

        val target = (store.prepareRestore(entry) as TrashStore.RestoreTarget.Ready).target

        assertEquals(path, target)
        assertTrue(File(base, "photos/2026").isDirectory)
    }

    // T-6

    @Test
    fun movingToTheTrashRemembersTheStorageRootForTheAutomaticEmptying() {
        defaultSharedPreferences.edit().clear().apply()
        assertTrue(TrashRoots.remembered().isEmpty())

        moved(file("a.txt"))

        // The test file system is not an installed provider, so check the stored URIs and that
        // reading them back does not fail.
        assertEquals(setOf(root.toUri().toString()), defaultSharedPreferences.getStringSet("trash_known_roots", null))
        TrashRoots.remembered()
        // Remembering the same root again does not duplicate it.
        moved(file("b.txt"))
        assertEquals(1, defaultSharedPreferences.getStringSet("trash_known_roots", null)!!.size)
    }

    // T-9

    @Test
    fun onlyATrashFolderInTheRootOfAStorageCountsAsTrash() {
        assertTrue(TrashLocations.isInTrash(root.resolve(".mfexplorer-trash")))
        assertTrue(TrashLocations.isInTrash(root.resolve(".mfexplorer-trash/id1/a.txt")))
        assertTrue(TrashLocations.isTrashDirectory(root.resolve(".mfexplorer-trash")))

        assertFalse(TrashLocations.isInTrash(root.resolve("sub/.mfexplorer-trash")))
        assertFalse(TrashLocations.isInTrash(root.resolve("sub/.mfexplorer-trash/a.txt")))
        assertFalse(TrashLocations.isTrashDirectory(root.resolve("sub/.mfexplorer-trash")))
        assertFalse(TrashLocations.isInTrash(root.resolve("sub/a.txt")))
    }

    @Test
    fun aUserFolderNamedLikeTheTrashOutsideTheRootCanUseTheTrash() {
        val folder = root.resolve("sub/.mfexplorer-trash")
        folder.createDirectoriesIfMissing()

        assertEquals(root, TrashLocations.storageRootOf(folder.resolve("a.txt"), listOf(root)))
        assertNull(TrashLocations.storageRootOf(root.resolve(".mfexplorer-trash/id1"), listOf(root)))
    }
}
