/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import java.io.File
import me.zhanghai.android.files.viewer.image.shouldForgetTrashMovesOnDestroy
import java.io.IOException
import java.nio.file.Files as NioFiles
import java8.nio.file.Path
import me.zhanghai.android.files.ftpserver.ProviderFtpFile
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.common.readSymbolicLink
import org.apache.ftpserver.ftplet.User
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.lang.reflect.Proxy

/** Regression tests for the cosmetic findings N-1 to N-4 of the re-review of PR #164. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TrashCosmeticFindingsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var base: File
    private lateinit var root: Path
    private var now = 100L * DAY
    private lateinit var store: TrashStore

    private val user = Proxy.newProxyInstance(
        User::class.java.classLoader, arrayOf(User::class.java)
    ) { proxy, method, args ->
        when (method.name) {
            "getHomeDirectory" -> "file:///"
            "authorize" -> args!![0]
            "getName" -> "user"
            "toString" -> "user"
            "hashCode" -> 1
            "equals" -> proxy === args!![0]
            else -> null
        }
    } as User

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
        base = folder.newFolder("storage")
        root = JvmTestFileSystem(base).path("/")
        store = TrashStore(root) { now }
    }

    private fun oldContainer(id: String, name: String, directory: Boolean = false): File {
        val container = File(base, ".mfexplorer-trash/$id")
        val item = File(container, name)
        if (directory) {
            File(item, "inside.txt").apply { parentFile!!.mkdirs(); writeText("inside") }
        } else {
            item.parentFile!!.mkdirs()
            item.writeText("old data")
        }
        File(container, ".trashinfo.json")
            .writeText("""{"name":"$name","originalPath":"docs/$name","deletedAt":5}""")
        return container
    }

    /** Creates a relative symbolic link, as it is usually stored on a device. */
    private fun link(from: String, to: String): Boolean =
        try {
            NioFiles.createSymbolicLink(File(base, from).toPath(), java.nio.file.Paths.get(to))
            true
        } catch (e: Exception) {
            false
        }

    /** The file on disk of a path of the test file system. */
    private fun real(path: Path) = File(base, path.toString().trimStart('/'))

    private fun ftp(relative: String): ProviderFtpFile {
        val fs = JvmTestFileSystem(base, "jvmftp")
        return ProviderFtpFile(fs.path(relative), fs.path(relative), user)
    }

    // N-1

    @Test
    fun anEntryOfAnOlderBuildIsListedAndKeepsItsMetadata() {
        oldContainer("old1", "a.txt")

        val listed = store.list().single()

        assertEquals("a.txt", listed.name)
        assertEquals("docs/a.txt", listed.originalRelativePath)
        assertEquals(5L, listed.deletedAtMillis)
        assertEquals("old data", File(base, ".mfexplorer-trash/old1/a.txt").readText())
        assertTrue(listed.item.toString().endsWith("/old1/a.txt"))
    }

    @Test
    fun anOldFolderEntryAndAnOldItemNamedItemAreListed() {
        oldContainer("old2", "photos", directory = true)
        oldContainer("old3", "item")

        val listed = store.list().associateBy { it.container.fileName.toString() }

        assertEquals(setOf("old2", "old3"), listed.keys)
        assertTrue(File(base, ".mfexplorer-trash/old2/photos/inside.txt").isFile)
        assertTrue(listed.getValue("old2").item.toString().endsWith("/old2/photos"))
        assertTrue(listed.getValue("old3").item.toString().endsWith("/old3/item"))
    }

    @Test
    fun anOldFolderNamedLikeTheItemSubfolderIsTheItemItself() {
        oldContainer("old4", "item", directory = true)

        val listed = store.list().single()

        assertTrue(listed.item.toString().endsWith("/old4/item"))
        assertTrue(File(base, ".mfexplorer-trash/old4/item/inside.txt").isFile)
    }

    // N2-1

    /** An old folder named item that holds a child named item and another file. */
    private fun oldFolderNamedItemWithChildNamedItem(id: String, metadata: Boolean) {
        val item = File(base, ".mfexplorer-trash/$id/item")
        File(item, "item").mkdirs()
        File(item, "item/deep.txt").writeText("deep")
        File(item, "other.txt").writeText("other")
        if (metadata) {
            File(base, ".mfexplorer-trash/$id/.trashinfo.json")
                .writeText("""{"name":"item","originalPath":"docs/item","deletedAt":5}""")
        }
    }

    @Test
    fun anOldFolderNamedItemThatHoldsAChildNamedItemIsTheItemItself() {
        oldFolderNamedItemWithChildNamedItem("old5", metadata = true)
        oldFolderNamedItemWithChildNamedItem("old6", metadata = false)

        val listed = store.list().associateBy { it.container.fileName.toString() }

        assertEquals(setOf("old5", "old6"), listed.keys)
        for (id in listOf("old5", "old6")) {
            assertTrue(id, listed.getValue(id).item.toString().endsWith("/$id/item"))
        }
        assertEquals("docs/item", listed.getValue("old5").originalRelativePath)
    }

    @Test
    fun restoringAnOldFolderNamedItemThatHoldsAChildNamedItemBringsBackTheWholeFolder() {
        oldFolderNamedItemWithChildNamedItem("old5", metadata = true)
        val entry = store.list().single()

        val target = (store.prepareRestore(entry) as TrashStore.RestoreTarget.Ready).target
        assertTrue(target.toString().endsWith("/docs/item"))
        NioFiles.move(real(entry.item).toPath(), real(target).toPath())
        store.removeRestoredContainer(entry)

        assertTrue(File(base, "docs/item/item/deep.txt").isFile)
        assertTrue(File(base, "docs/item/other.txt").isFile)
        assertFalse(File(base, ".mfexplorer-trash/old5").exists())
    }

    @Test
    fun aNewEntryWhoseFolderIsNamedItemAndHoldsAChildNamedItemIsReadFromItsSubfolder() {
        File(base, "item/item").mkdirs()
        File(base, "item/item/deep.txt").writeText("deep")
        File(base, "item/other.txt").writeText("other")
        val result = store.moveToTrash(root.resolve("item"))
        assertTrue(result is TrashStore.MoveResult.Moved)
        val container = (result as TrashStore.MoveResult.Moved).entry.container
        val metadata = File(base, ".mfexplorer-trash/" + container.fileName + "/.trashinfo.json")
        assertTrue(metadata.readText(), metadata.readText().contains("\"layout\":2"))

        val listed = store.list().single()

        assertEquals("item", listed.name)
        assertTrue(listed.item.toString(), listed.item.toString().endsWith("/item/item"))
        assertTrue(File(real(listed.item), "other.txt").isFile)
    }

    @Test
    fun anUnmarkedEntryOfTheBuildWithTheItemSubfolderIsStillReadFromItsSubfolder() {
        // Builds that introduced the item subfolder wrote version 1 without a layout marker.
        val container = File(base, ".mfexplorer-trash/mid1")
        File(container, "item/item").mkdirs()
        File(container, "item/item/deep.txt").writeText("deep")
        File(container, ".trashinfo.json")
            .writeText("""{"version":1,"name":"item","originalPath":"item","deletedAt":5}""")
        val file = File(base, ".mfexplorer-trash/mid2/item/a.txt")
        file.parentFile!!.mkdirs()
        file.writeText("a")
        File(base, ".mfexplorer-trash/mid2/.trashinfo.json")
            .writeText("""{"version":1,"name":"a.txt","originalPath":"a.txt","deletedAt":5}""")

        val listed = store.list().associateBy { it.container.fileName.toString() }

        // Such a container looks exactly like an old folder named "item" whose only child is
        // named "item". With metadata that names "item" it is read as that old folder (N3-1).
        assertTrue(listed.getValue("mid1").item.toString().endsWith("/mid1/item"))
        assertTrue(listed.getValue("mid2").item.toString().endsWith("/mid2/item/a.txt"))
    }

    @Test
    fun emptyingTheTrashAlsoDeletesEntriesOfOlderBuilds() {
        oldContainer("old1", "a.txt")

        store.empty()

        assertFalse(File(base, ".mfexplorer-trash/old1").exists())
    }

    // N-2

    private fun leftover(id: String, ageMillis: Long): File {
        val container = File(base, ".mfexplorer-trash/$id")
        File(container, "item").mkdirs()
        File(container, ".trashinfo.json")
            .writeText("""{"name":"a.txt","originalPath":"a.txt","deletedAt":1}""")
        container.setLastModified(now - ageMillis)
        return container
    }

    @Test
    fun aStaleContainerWithoutAnItemIsRemovedWhenListing() {
        val stale = leftover("stale", 2 * DAY)

        assertTrue(store.list().isEmpty())

        assertFalse(stale.exists())
    }

    @Test
    fun aRecentContainerWithoutAnItemIsKeptBecauseItsMoveMayStillRun() {
        val recent = leftover("recent", 60_000)

        assertTrue(store.list().isEmpty())

        assertTrue(recent.isDirectory)
    }

    @Test
    fun aStaleContainerThatStillHoldsSomethingIsKept() {
        val container = leftover("kept", 2 * DAY)
        File(container, "other.txt").writeText("x")

        store.list()

        assertTrue(File(container, "other.txt").isFile)
    }

    // N3-1

    @Test
    fun anOldFolderNamedItemWhoseOnlyChildIsNamedItemIsTheItemItself() {
        for ((id, metadata) in listOf("old7" to true, "old8" to false)) {
            val item = File(base, ".mfexplorer-trash/$id/item")
            File(item, "item").mkdirs()
            File(item, "item/deep.txt").writeText("deep")
            if (metadata) {
                File(base, ".mfexplorer-trash/$id/.trashinfo.json")
                    .writeText("""{"name":"item","originalPath":"docs/item","deletedAt":5}""")
            }
        }

        val listed = store.list().associateBy { it.container.fileName.toString() }

        // Without metadata the folder cannot be told apart from the subfolder of an unmarked
        // entry of the build with the item subfolder, which keeps its reading.
        assertTrue(listed.getValue("old7").item.toString(), listed.getValue("old7").item.toString().endsWith("/old7/item"))
        assertTrue(listed.getValue("old8").item.toString().endsWith("/old8/item/item"))
    }

    @Test
    fun restoringAnOldFolderNamedItemWhoseOnlyChildIsNamedItemBringsBackTheWholeFolder() {
        val item = File(base, ".mfexplorer-trash/old7/item")
        File(item, "item").mkdirs()
        File(item, "item/deep.txt").writeText("deep")
        File(base, ".mfexplorer-trash/old7/.trashinfo.json")
            .writeText("""{"name":"item","originalPath":"docs/item","deletedAt":5}""")
        val entry = store.list().single()

        val target = (store.prepareRestore(entry) as TrashStore.RestoreTarget.Ready).target
        NioFiles.move(real(entry.item).toPath(), real(target).toPath())
        store.removeRestoredContainer(entry)

        assertTrue(File(base, "docs/item/item/deep.txt").isFile)
        assertFalse(File(base, ".mfexplorer-trash/old7").exists())
    }

    // N3-2

    private fun emptyOldFolderNamedItem(id: String, metadata: String?, ageMillis: Long): File {
        val container = File(base, ".mfexplorer-trash/$id")
        File(container, "item").mkdirs()
        if (metadata != null) {
            File(container, ".trashinfo.json").writeText(metadata)
        }
        container.setLastModified(now - ageMillis)
        return container
    }

    @Test
    fun anOldEmptyFolderNamedItemIsListedAndNotRemovedAsALeftover() {
        val old = emptyOldFolderNamedItem(
            "empty1", """{"name":"item","originalPath":"docs/item","deletedAt":5}""", 2 * DAY
        )

        val listed = store.list().single()

        assertEquals("item", listed.name)
        assertEquals("docs/item", listed.originalRelativePath)
        assertTrue(listed.item.toString(), listed.item.toString().endsWith("/empty1/item"))
        assertTrue(old.isDirectory)
        assertTrue(File(old, "item").isDirectory)
    }

    @Test
    fun aStaleEmptyItemSubfolderIsStillRemovedWhenTheMetadataNamesAnotherItem() {
        val stale = emptyOldFolderNamedItem(
            "empty2", """{"name":"a.txt","originalPath":"a.txt","deletedAt":1}""", 2 * DAY
        )
        val lost = emptyOldFolderNamedItem("empty3", null, 2 * DAY)

        assertTrue(store.list().isEmpty())

        assertFalse(stale.exists())
        assertFalse(lost.exists())
    }

    // N-3

    private fun createTrashFixture() {
        File(base, ".mfexplorer-trash/id1/item").mkdirs()
        File(base, ".mfexplorer-trash/id1/item/trashed.jpg").writeText("x")
    }

    @Test
    fun ftpClientsCannotReachTheTrashThroughASymbolicLink() {
        createTrashFixture()
        assumeTrue(link("link", ".mfexplorer-trash"))
        assumeTrue(link("docs-link", ".mfexplorer-trash/id1"))

        val linkFile = ftp("/link")
        val inside = ftp("/link/id1/item/trashed.jpg")
        val container = ftp("/docs-link")

        assertFalse(linkFile.isDirectory)
        assertFalse(linkFile.doesExist())
        assertFalse(inside.isReadable)
        assertFalse(inside.isRemovable)
        assertFalse(inside.isWritable)
        assertFalse(container.isWritable)
        var refused = false
        try {
            inside.createInputStream(0).close()
        } catch (e: IOException) {
            refused = true
        }
        assertTrue("RETR through a link", refused)
        assertFalse(inside.delete())
        assertTrue(File(base, ".mfexplorer-trash/id1/item/trashed.jpg").isFile)
    }

    @Test
    fun ftpClientsCanStillUseASymbolicLinkToANormalFolder() {
        File(base, "docs").mkdirs()
        File(base, "docs/a.txt").writeText("a")
        assumeTrue(link("docs-link", "docs"))

        assertTrue(ftp("/docs-link").isDirectory)
        assertTrue(ftp("/docs-link/a.txt").isReadable)
    }

    // N2-2

    @Test
    fun ftpClientsCannotUseASymbolicLinkLoop() {
        createTrashFixture()
        assumeTrue(link("loop-a", "loop-b"))
        assumeTrue(link("loop-b", "loop-a"))

        val loop = ftp("/loop-a")

        assertFalse(loop.isReadable)
        assertFalse(loop.isRemovable)
        assertFalse(loop.isWritable)
        assertFalse(loop.delete())
    }

    @Test
    fun ftpClientsCannotUseAPathWhoseSymbolicLinkCannotBeChecked() {
        createTrashFixture()
        File(base, "locked").mkdirs()
        assumeTrue(link("locked/to-trash", "../.mfexplorer-trash/id1"))
        val locked = File(base, "locked")
        assumeTrue(locked.setExecutable(false, false) && locked.setReadable(false, false))
        try {
            assumeTrue("permissions are enforced", !locked.canExecute())

            val hidden = ftp("/locked/to-trash/item/trashed.jpg")

            assertFalse(hidden.isReadable)
            assertFalse(hidden.isRemovable)
            assertFalse(hidden.isWritable)
        } finally {
            locked.setReadable(true, false)
            locked.setExecutable(true, false)
        }
    }

    @Test
    fun ftpClientsCanStillCreateFilesThatDoNotExistYet() {
        // Guard: a path that does not exist yet is not refused by the check.
        val newFile = ftp("/new.txt")

        assertTrue(newFile.isWritable)
        newFile.createOutputStream(0).use { it.write("n".toByteArray()) }
        assertEquals("n", File(base, "new.txt").readText())
    }

    @Test
    fun theTrashNameIsRecognizedInAnyCase() {
        createTrashFixture()
        assertTrue(TrashLocations.isTrashDirectoryName(".MFExplorer-Trash"))
        assertTrue(TrashLocations.isInTrash(root.resolve(".MFEXPLORER-TRASH/id1")))
        assertFalse(TrashLocations.isTrashDirectoryName(".mfexplorer-trash-other"))

        val upper = ftp("/.MFEXPLORER-TRASH/id1/trashed.jpg")
        assertFalse(upper.isReadable)
        assertFalse(upper.isRemovable)
    }

    // N-4

    @Test
    fun aRecreatedViewerStillWaitsForAMoveAndKeepsAnArrivedResult() {
        val viewed = root.resolve("/photo.jpg")

        TrashMoveResults.expectAgain(viewed)
        TrashMoveResults.onFinished(listOf(viewed))
        shadowOf(Looper.getMainLooper()).idle()
        TrashMoveResults.expectAgain(viewed)

        assertTrue(TrashMoveResults.takeFinished(viewed))
        TrashMoveResults.forget(listOf(viewed))
    }

    @Test
    fun aViewerThatTheSystemDestroysInTheBackgroundKeepsWaitingForItsTrashMoves() {
        val forget = ::shouldForgetTrashMovesOnDestroy

        assertFalse("system ends the activity in the background", forget(false, false))
        assertFalse("configuration change", forget(false, true))
        assertFalse("configuration change while finishing", forget(true, true))
        assertTrue("viewer closed", forget(true, false))
    }

    @Test
    fun aResultIsKeptHoweverLongTheViewerWaitsForIt() {
        val viewed = root.resolve("/photo.jpg")

        TrashMoveResults.expect(viewed)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(30))
        TrashMoveResults.onFinished(listOf(viewed))
        shadowOf(Looper.getMainLooper()).idle()
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMinutes(30))

        assertTrue(TrashMoveResults.takeFinished(viewed))
    }

    private companion object {
        const val DAY = 24L * 60 * 60 * 1000
    }
}
