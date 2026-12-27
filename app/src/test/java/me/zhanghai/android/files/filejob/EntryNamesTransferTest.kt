/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java8.nio.file.Path
import me.zhanghai.android.files.provider.archive.archiveFile
import me.zhanghai.android.files.provider.archive.archiver.ReadArchive
import me.zhanghai.android.files.provider.archive.createArchiveRootPath
import me.zhanghai.android.files.provider.common.InvalidFileNameException
import me.zhanghai.android.files.provider.common.PosixFileType
import me.zhanghai.android.files.testing.TestFileSystem
import me.zhanghai.android.files.trash.RestoreFromTrashJob
import me.zhanghai.android.files.trash.TrashStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Copying and moving a folder whose listing has an entry with an invalid name: the entry is
 * skipped or left out, the rest is transferred, and the source keeps what was not moved.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class EntryNamesTransferTest(private val deletesRecursively: Boolean) {
    private val harness by lazy { FileJobTestHarness() }
    private val sourceFs by lazy {
        harness.newFileSystem("src").also { it.deletesRecursively = deletesRecursively }
    }
    private val targetFs by lazy { harness.newFileSystem("dst") }

    private var dialogRequests = 0

    @Before
    fun setUp() {
        ShadowBackgroundActivityStarter.reset()
        ShadowBackgroundActivityStarter.beforeFailure = { dialogRequests++ }
        sourceFs.directory("/a")
        targetFs.directory("/b")
    }

    @After
    fun tearDown() {
        ShadowBackgroundActivityStarter.reset()
    }

    private fun TestFileSystem.tree(vararg entries: String) {
        for (entry in entries) {
            if (entry.endsWith("/")) directory(entry.removeSuffix("/")) else file(entry, entry)
        }
    }

    /** A folder with two files, whose listing has [names] between them. */
    private fun folderListing(vararg names: String) {
        sourceFs.tree("/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/two.txt")
        sourceFs.listedNames["/a/folder"] = names.toList()
        for (name in names) {
            sourceFs.tree("/a/folder/$name")
        }
    }

    private fun copyFolder() {
        harness.run(CopyFileJob(listOf(sourceFs.path("/a/folder")), targetFs.path("/b")))
    }

    private fun moveFolder() {
        harness.run(MoveFileJob(listOf(sourceFs.path("/a/folder")), targetFs.path("/b")))
    }

    private fun assertTargetIsTheFolderWithoutTheEntry() {
        assertEquals(
            setOf("/", "/b", "/b/folder", "/b/folder/one.txt", "/b/folder/sub",
                "/b/folder/sub/two.txt"),
            targetFs.files().toSet()
        )
    }

    @Test
    fun aSkippedNameIsNotCopied() {
        folderListing(ENTRY)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        copyFolder()

        assertTargetIsTheFolderWithoutTheEntry()
        assertEquals("dialogs asked for", 1, dialogRequests)
    }

    @Test
    fun aSkippedNameStaysInTheSourceOfAMove() {
        folderListing(ENTRY)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        moveFolder()

        assertTargetIsTheFolderWithoutTheEntry()
        assertEquals("dialogs asked for", 1, dialogRequests)
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertExists(sourceFs, "/a/folder/$ENTRY")
        harness.assertMissing(sourceFs, "/a/folder/one.txt")
        harness.assertMissing(sourceFs, "/a/folder/sub")
    }

    @Test
    fun closingTheDialogCountsAsSkipping() {
        folderListing(ENTRY)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.CANCELED

        moveFolder()

        assertTargetIsTheFolderWithoutTheEntry()
        harness.assertExists(sourceFs, "/a/folder/$ENTRY")
    }

    @Test
    fun skippingAllAsksOnce() {
        folderListing(ENTRY, "./more.txt")
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE
        ShadowBackgroundActivityStarter.errorAnswerIsAll = true

        copyFolder()

        assertTargetIsTheFolderWithoutTheEntry()
        assertEquals("dialogs asked for", 1, dialogRequests)
    }

    @Test
    fun aSkippedDirectoryIsSkippedWithItsContent() {
        for (transfer in listOf(::copyFolder, ::moveFolder)) {
            folderListing("./other/")
            sourceFs.listedNames["/a/folder"] = listOf("./other")
            sourceFs.tree("/a/folder/./other/three.txt")
            ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE
            // The move finds the folders of the copy.
            ShadowBackgroundActivityStarter.conflictAnswer = {
                FileJobConflictAction.MERGE_OR_REPLACE
            }

            transfer()

            assertTargetIsTheFolderWithoutTheEntry()
            harness.assertExists(sourceFs, "/a/folder/./other/three.txt")
        }
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertMissing(sourceFs, "/a/folder/one.txt")
    }

    @Test
    fun cancellingEndsTheJob() {
        folderListing(ENTRY)
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEUTRAL

        moveFolder()

        assertEquals("dialogs asked for", 1, dialogRequests)
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertExists(sourceFs, "/a/folder/$ENTRY")
    }

    @Test
    fun aSourceThatIsSkippedDoesNotStopTheOthers() {
        for (job in listOf(::CopyFileJob, ::MoveFileJob)) {
            sourceFs.tree("/a/x/", "/a/x/.", "/a/last.txt")
            ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE
            ShadowBackgroundActivityStarter.conflictAnswer = {
                FileJobConflictAction.MERGE_OR_REPLACE
            }

            harness.run(
                job(listOf(sourceFs.path("/a/x/."), sourceFs.path("/a/last.txt")), targetFs.path("/b"))
            )

            assertEquals(setOf("/", "/b", "/b/last.txt"), targetFs.files().toSet())
            harness.assertExists(sourceFs, "/a/x/.")
        }
        harness.assertMissing(sourceFs, "/a/last.txt")
    }

    @Test
    fun aNameTheProviderRejectsCanBeSkipped() {
        folderListing()
        sourceFs.onRead = { path, _ ->
            if (path == "/a/folder/one.txt") throw InvalidFileNameException(path)
        }
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        moveFolder()

        assertEquals("dialogs asked for", 1, dialogRequests)
        harness.assertExists(sourceFs, "/a/folder/one.txt")
        harness.assertExists(targetFs, "/b/folder/sub/two.txt")
    }

    @Test
    fun aDirectoryWithAnOmittedEntryStaysUntilAListingIsComplete() {
        sourceFs.checksEntryNames = true
        sourceFs.tree(
            "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/", "/a/folder/sub/two.txt",
            "/a/folder/sub/x/left.txt", "/a/folder/gone/", "/a/folder/gone/three.txt"
        )
        sourceFs.listedNames["/a/folder/sub"] = listOf("x/left.txt")

        moveFolder()

        assertEquals("dialogs asked for", 0, dialogRequests)
        assertEquals(
            listOf("/", "/a", "/a/folder", "/a/folder/sub", "/a/folder/sub/x/left.txt"),
            sourceFs.files()
        )
        for (name in listOf("one.txt", "sub/two.txt", "gone/three.txt")) {
            harness.assertExists(targetFs, "/b/folder/$name")
        }

        sourceFs.listedNames.clear()
        ShadowBackgroundActivityStarter.conflictAnswer = { FileJobConflictAction.MERGE_OR_REPLACE }
        moveFolder()

        harness.assertMissing(sourceFs, "/a/folder")
        harness.assertMissing(sourceFs, "/a/folder/sub")
    }

    @Test
    fun restoringKeepsAFolderWithAnOmittedEntry() {
        val item = "/.mfexplorer-trash/1/item/folder"
        sourceFs.checksEntryNames = true
        sourceFs.tree(
            "/.mfexplorer-trash/", "/.mfexplorer-trash/1/", "/.mfexplorer-trash/1/item/", "$item/",
            "$item/one.txt", "$item/x/left.txt", "/a/folder/"
        )
        sourceFs.file(
            "/.mfexplorer-trash/1/.trashinfo.json",
            """{"layout":2,"name":"folder","originalPath":"a/folder","deletedAt":1}"""
        )
        sourceFs.listedNames[item] = listOf("x/left.txt")
        ShadowBackgroundActivityStarter.conflictAnswer = { FileJobConflictAction.MERGE_OR_REPLACE }

        harness.run(
            RestoreFromTrashJob(
                sourceFs.path("/"), listOf(sourceFs.path("/.mfexplorer-trash/1"))
            )
        )

        harness.assertExists(sourceFs, "/a/folder/one.txt")
        harness.assertExists(sourceFs, item)
        harness.assertExists(sourceFs, "$item/x/left.txt")
    }

    @Test
    fun theTrashKeepsAContainerWithAnOmittedEntry() {
        val item = "/.mfexplorer-trash/1/item"
        sourceFs.checksEntryNames = true
        sourceFs.tree(
            "/.mfexplorer-trash/", "/.mfexplorer-trash/1/", "$item/", "$item/x/left.txt"
        )
        sourceFs.listedNames[item] = listOf("x/left.txt")

        assertTrue(TrashStore(sourceFs.path("/")).list().isEmpty())

        harness.assertExists(sourceFs, item)
        harness.assertExists(sourceFs, "$item/x/left.txt")
    }

    /** Fills the archive with one folder, since reading one needs the native library. */
    private fun archiveRoot(name: String): Path {
        val root = sourceFs.file("/a/$name", "").createArchiveRootPath()
        check(root.archiveFile == sourceFs.path("/a/$name"))
        val folder = root.resolve("inner")
        val entries = listOf(root, folder).associateWith {
            ReadArchive.Entry(
                it.toString(), false, null, null, null, PosixFileType.DIRECTORY, 0, null, null,
                emptySet(), null
            )
        }
        val fileSystem = root.fileSystem
        fun set(field: String, value: Any) {
            fileSystem.javaClass.getDeclaredField(field).apply { isAccessible = true }
                .set(fileSystem, value)
        }
        set("entries", entries)
        set("tree", mapOf(root to listOf(folder), folder to emptyList()))
        set("isRefreshNeeded", false)
        return root
    }

    @Test
    fun anArchiveWithoutAUsableBaseNameIsExtractedToItsFullName() {
        for ((name, folder) in listOf(
            "...zip" to "...zip", "..zip" to "..zip", ".zip" to ".zip", "c.zip" to "c"
        )) {
            harness.run(CopyFileJob(listOf(archiveRoot(name)), targetFs.path("/b")))

            assertEquals(
                setOf("/", "/b", "/b/$folder", "/b/$folder/inner"), targetFs.files().toSet()
            )
            targetFs.deletesRecursively = true
            targetFs.path("/b/$folder").let { it.getFileSystem().provider().delete(it) }
        }
    }

    companion object {
        private const val ENTRY = "./other.txt"

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "deletesRecursively={0}")
        fun parameters(): List<Array<Any>> = listOf(arrayOf(true), arrayOf(false))
    }
}
