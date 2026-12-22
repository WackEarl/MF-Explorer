/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
import java.io.IOException
import java8.nio.file.Files
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAllBytes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var root: Path
    private var now = 1_700_000_000_000L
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
        me.zhanghai.android.files.settings.Settings.ROOT_STRATEGY.putValue(me.zhanghai.android.files.provider.root.RootStrategy.NEVER)
        me.zhanghai.android.files.app.installProviderHooks()
        val base = folder.newFolder("storage")
        root = JvmTestFileSystem(base).path("/")
        store = TrashStore(root) { now }
    }

    @After
    fun tearDown() {
        real(root).setWritable(true)
    }

    private fun file(relative: String, content: String = "content"): Path {
        val path = root.resolve(relative)
        path.parent.createDirectoriesIfMissing()
        path.newOutputStream().use { it.write(content.toByteArray()) }
        return path
    }

    private fun read(path: Path) = String(path.readAllBytes())

    private fun real(path: Path) = File(folder.root, "storage" + path.toString())

    private fun moved(path: Path): TrashEntry {
        val result = store.moveToTrash(path)
        assertTrue("moved to trash: $result", result is TrashStore.MoveResult.Moved)
        return (result as TrashStore.MoveResult.Moved).entry
    }

    private fun trashChildren(): List<String> =
        store.trashDirectory.newDirectoryStream().use { it.toList() }.map { it.fileName.toString() }

    @Test
    fun moveToTrashRenamesIntoTheTrashAndStoresOriginalPathAndTime() {
        val path = file("photos/2026/a.jpg", "image")

        val entry = moved(path)

        assertFalse(path.exists())
        assertTrue(entry.item.exists())
        assertTrue(entry.item.startsWith(root.resolve(".mfexplorer-trash")))
        assertEquals("image", read(entry.item))
        assertEquals("a.jpg", entry.name)
        assertEquals("photos/2026/a.jpg", entry.originalRelativePath)
        assertEquals(now, entry.deletedAtMillis)
        val listed = store.list().single()
        assertEquals("photos/2026/a.jpg", listed.originalRelativePath)
    }

    @Test
    fun aFolderIsMovedWithItsContents() {
        file("docs/sub/b.txt", "b")
        val docs = root.resolve("docs")

        val entry = moved(docs)

        assertFalse(docs.exists())
        assertEquals("b", read(entry.item.resolve("sub/b.txt")))
    }

    @Test
    fun itemsWithTheSameNameFromDifferentFoldersStaySeparate() {
        val first = moved(file("one/a.txt", "1"))
        val second = moved(file("two/a.txt", "2"))

        assertEquals(2, store.list().size)
        assertEquals("1", read(first.item))
        assertEquals("2", read(second.item))
    }

    @Test
    fun originalPathIsRelativeToTheStorageRootSoItSurvivesANewStoreInstance() {
        moved(file("photos/a.jpg"))

        // A new instance stands for a restarted app or a reconnected share.
        val reopened = TrashStore(root)
        val entry = reopened.list().single()
        val target = reopened.prepareRestore(entry) as TrashStore.RestoreTarget.Ready

        assertEquals(root.resolve("photos/a.jpg"), target.target)
    }

    @Test
    fun restoreRecreatesTheOriginalParentFolderWhenItIsGone() {
        val path = file("photos/2026/a.jpg", "image")
        val entry = moved(path)
        deleteTree(real(root.resolve("photos")))

        val target = (store.prepareRestore(entry) as TrashStore.RestoreTarget.Ready).target
        assertTrue(real(entry.item).renameTo(real(target)))

        assertEquals(root.resolve("photos/2026/a.jpg"), target)
        assertEquals("image", read(path))
    }

    @Test
    fun restoreReportsANameConflictWhenTheOriginalPathIsTakenAgain() {
        val path = file("a.txt", "old")
        val entry = moved(path)
        file("a.txt", "new")

        val target = (store.prepareRestore(entry) as TrashStore.RestoreTarget.Ready).target

        assertEquals(path, target)
        assertTrue("the conflict is left to the caller", target.exists())
        assertEquals("old", read(entry.item))
    }

    @Test
    fun aMissingMetadataFileKeepsTheItemListedButWithoutItsOriginalLocation() {
        val entry = moved(file("photos/a.jpg"))
        assertTrue(real(entry.container.resolve(TrashStore.METADATA_FILE_NAME)).delete())

        val listed = store.list().single()

        assertEquals("a.jpg", listed.name)
        assertNull(listed.originalRelativePath)
        assertEquals(TrashStore.RestoreTarget.Unknown, store.prepareRestore(listed))
        store.deletePermanently(listed)
        assertTrue(store.list().isEmpty())
    }

    @Test
    fun aCorruptMetadataFileKeepsTheItemListedAndOtherItemsIntact() {
        val broken = moved(file("photos/a.jpg"))
        moved(file("photos/b.jpg"))
        real(broken.container.resolve(TrashStore.METADATA_FILE_NAME)).writeText("{not json")

        val listed = store.list()

        assertEquals(2, listed.size)
        assertNull(listed.single { it.name == "a.jpg" }.originalRelativePath)
        assertEquals("photos/b.jpg", listed.single { it.name == "b.jpg" }.originalRelativePath)
    }

    @Test
    fun metadataPointingOutsideTheStorageIsTreatedAsCorrupt() {
        val entry = moved(file("a.txt"))
        real(entry.container.resolve(TrashStore.METADATA_FILE_NAME))
            .writeText("""{"name":"a.txt","originalPath":"../../etc/passwd","deletedAt":1}""")

        assertNull(store.list().single().originalRelativePath)
    }

    @Test
    fun aReadOnlyStorageRootMeansTheItemIsNotMovedAndNotDeleted() {
        val path = file("a.txt", "keep")
        assumeTrue(real(root).setWritable(false, false))
        assumeTrue("running as a user that ignores permissions", !real(root).canWrite())
        try {
            val result = store.moveToTrash(path)

            assertTrue(result is TrashStore.MoveResult.NotMoved)
            assertTrue(path.exists())
            assertEquals("keep", read(path))
        } finally {
            real(root).setWritable(true, false)
        }
    }

    @Test
    fun anUnsupportedRenameMeansTheItemIsNotMovedAndNotDeleted() {
        val path = file("a.txt", "keep")
        // Creating the trash folder works, but the rename into it is refused.
        val failing = object {
            fun run(): TrashStore.MoveResult = store.moveToTrash(path)
        }
        val trash = store.trashDirectory
        trash.createDirectoriesIfMissing()
        // Make the trash folder read-only so the rename into it fails.
        assumeTrue(real(trash).setWritable(false, false))
        assumeTrue(!real(trash).canWrite())
        try {
            val result = failing.run()

            assertTrue(result is TrashStore.MoveResult.NotMoved)
            assertTrue(path.exists())
            assertEquals("keep", read(path))
            assertTrue("no empty container is left behind", trashChildren().isEmpty())
        } finally {
            real(trash).setWritable(true, false)
        }
    }

    @Test
    fun autoEmptyDeletesItemsOlderThanTheConfiguredDaysByStoredTime() {
        val day = 24L * 60 * 60 * 1000
        now -= 31 * day
        val old = moved(file("old.txt"))
        now += 20 * day
        val recent = moved(file("recent.txt"))
        now += 11 * day

        assertEquals(0, store.autoEmpty(0))
        assertEquals(2, store.list().size)
        assertEquals(1, store.autoEmpty(30))

        val remaining = store.list().single()
        assertEquals("recent.txt", remaining.name)
        assertFalse(old.container.exists())
        assertTrue(recent.container.exists())
    }

    // Review #217, B-4 (a): the wall clock alone cannot tell a wrong time stamp from a right one,
    // but an entry deleted "in the future" is never old enough to be removed.
    @Test
    fun autoEmptyKeepsAnEntryDeletedInTheFuture() {
        val day = 24L * 60 * 60 * 1000
        val start = now
        now = start + 10 * day
        val future = moved(file("future.txt"))
        now = start

        assertEquals(0, store.autoEmpty(1, now))

        assertEquals(1, store.list().size)
        assertTrue(future.container.exists())
    }

    @Test
    fun autoEmptyWorksWhenTheAppHasNotRunForALongTime() {
        val day = 24L * 60 * 60 * 1000
        moved(file("a.txt"))

        // Nothing runs in between; the next check is 400 days later.
        val later = TrashStore(root)

        assertEquals(1, later.autoEmpty(30, now + 400 * day))
        assertTrue(later.list().isEmpty())
    }

    @Test
    fun itemsInsideTheTrashHaveNoTrashOfTheirOwn() {
        val entry = moved(file("a.txt"))

        assertNull(TrashLocations.storageRootOf(entry.item, listOf(root)))
        assertTrue(TrashLocations.isInTrash(entry.item))
    }

    private fun deleteTree(file: File) {
        file.listFiles()?.forEach { deleteTree(it) }
        file.delete()
    }
}
