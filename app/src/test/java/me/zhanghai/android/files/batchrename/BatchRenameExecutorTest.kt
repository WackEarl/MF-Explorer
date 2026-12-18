/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.io.IOException
import java8.nio.file.FileAlreadyExistsException
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.moveTo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BatchRenameExecutorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private lateinit var fs: JvmTestFileSystem
    private lateinit var root: Path

    private fun setUp(vararg files: String) {
        fs = JvmTestFileSystem(temporaryFolder.newFolder())
        root = fs.path("/dir")
        java8.nio.file.Files.createDirectory(root)
        for (file in files) {
            val path = root.resolve(file)
            if (file.endsWith("/")) {
                java8.nio.file.Files.createDirectory(root.resolve(file.trimEnd('/')))
            } else {
                java8.nio.file.Files.write(path, "content of $file".toByteArray())
            }
        }
    }

    private inner class Fs : BatchRenameFileSystem {
        override fun exists(parent: String, name: String): Boolean =
            java8.nio.file.Files.exists(fs.path(parent).resolve(name),
                java8.nio.file.LinkOption.NOFOLLOW_LINKS)

        override fun move(parent: String, from: String, to: String) {
            val p = fs.path(parent)
            p.resolve(from).moveTo(p.resolve(to))
        }

        override fun isDirectory(parent: String, name: String): Boolean =
            java8.nio.file.Files.isDirectory(fs.path(parent).resolve(name))

        override fun delete(parent: String, name: String) {
            val target = java.io.File(dir(), name)
            if (!target.deleteRecursively()) throw IOException("Cannot delete $name")
        }
    }

    private class Conflicts(
        vararg decisions: BatchRenameConflictDecision,
        val retryErrors: Boolean = false
    ) : BatchRenameConflictHandler {
        private val queue = ArrayDeque(decisions.toList())
        val asked = mutableListOf<String>()

        val replaceOffered = mutableListOf<Boolean>()
        val suggested = mutableListOf<String>()

        override fun onConflict(
            parent: String, source: String, current: String, target: String,
            allowReplace: Boolean, suggestedName: String
        ): BatchRenameConflictDecision {
            asked += "$source->$target"
            replaceOffered += allowReplace
            suggested += suggestedName
            return queue.removeFirstOrNull() ?: BatchRenameConflictDecision.Skip()
        }

        override fun onError(
            parent: String, source: String, target: String, exception: IOException
        ): Boolean = retryErrors
    }

    private fun dir() = java.io.File(temporaryFolder.root.listFiles()!!.first(), "dir")

    private fun listing(): Map<String, String> {
        val dir = dir()
        return dir.listFiles()!!.associate { it.name to if (it.isDirectory) "<dir>" else it.readText() }
    }

    private fun entry(from: String, to: String, parent: String = "/dir") =
        BatchRenameEntry(parent, from, to)

    private fun run(
        entries: List<BatchRenameEntry>,
        conflicts: Conflicts = Conflicts()
    ): BatchRenameResult = BatchRenameExecutor(Fs(), conflicts, { "tmp-$it" }).execute(entries)

    @Test
    fun simpleRenames() {
        setUp("a.txt", "b.txt")
        val result = run(listOf(entry("a.txt", "x.txt"), entry("b.txt", "y.txt")))
        assertEquals(mapOf("x.txt" to "content of a.txt", "y.txt" to "content of b.txt"), listing())
        assertEquals(2, result.renamedCount)
    }

    @Test
    fun swapKeepsBothFiles() {
        setUp("a.txt", "b.txt")
        run(listOf(entry("a.txt", "b.txt"), entry("b.txt", "a.txt")))
        assertEquals(mapOf("b.txt" to "content of a.txt", "a.txt" to "content of b.txt"), listing())
    }

    @Test
    fun chainKeepsAllFiles() {
        setUp("1.txt", "2.txt", "3.txt")
        run(listOf(entry("1.txt", "2.txt"), entry("2.txt", "3.txt"), entry("3.txt", "4.txt")))
        assertEquals(
            mapOf("2.txt" to "content of 1.txt", "3.txt" to "content of 2.txt",
                "4.txt" to "content of 3.txt"),
            listing()
        )
    }

    @Test
    fun threeCycleAndFolders() {
        setUp("a/", "b/", "c/")
        run(listOf(entry("a", "b"), entry("b", "c"), entry("c", "a")))
        assertEquals(mapOf("a" to "<dir>", "b" to "<dir>", "c" to "<dir>"), listing())
    }

    @Test
    fun conflictWithExistingFileCanBeReplaced() {
        setUp("a.txt", "taken.txt")
        val conflicts = Conflicts(BatchRenameConflictDecision.Replace())
        val result = run(listOf(entry("a.txt", "taken.txt")), conflicts)
        assertEquals(listOf("a.txt->taken.txt"), conflicts.asked)
        assertEquals(mapOf("taken.txt" to "content of a.txt"), listing())
        assertEquals(BatchRenameOutcome.RENAMED, result.outcomes[0])
    }

    @Test
    fun conflictWithExistingFolderDoesNotOfferReplace() {
        setUp("a.txt", "taken/")
        java.io.File(dir(), "taken/inside.txt").writeText("inside")
        val conflicts = Conflicts(BatchRenameConflictDecision.Skip())
        run(listOf(entry("a.txt", "taken")), conflicts)
        assertEquals(listOf(false), conflicts.replaceOffered)
        assertEquals("inside", java.io.File(dir(), "taken/inside.txt").readText())
    }

    @Test
    fun replaceAnswerForFolderIsIgnoredAndFolderIsKept() {
        setUp("folder/", "taken/")
        java.io.File(dir(), "taken/inside.txt").writeText("inside")
        val conflicts = Conflicts(
            BatchRenameConflictDecision.Replace(), BatchRenameConflictDecision.Skip()
        )
        val result = run(listOf(entry("folder", "taken")), conflicts)
        assertEquals(listOf(false, false), conflicts.replaceOffered)
        assertEquals(BatchRenameOutcome.SKIPPED, result.outcomes[0])
        assertEquals("inside", java.io.File(dir(), "taken/inside.txt").readText())
        assertTrue(java.io.File(dir(), "folder").isDirectory)
    }

    @Test
    fun folderCannotReplaceExistingFile() {
        setUp("folder/", "taken")
        val conflicts = Conflicts(
            BatchRenameConflictDecision.Replace(), BatchRenameConflictDecision.Rename("folder2")
        )
        run(listOf(entry("folder", "taken")), conflicts)
        assertEquals(listOf(false, false), conflicts.replaceOffered)
        assertEquals("content of taken", java.io.File(dir(), "taken").readText())
        assertTrue(java.io.File(dir(), "folder2").isDirectory)
    }

    @Test
    fun replaceAllFromFilesDoesNotReplaceFoldersLater() {
        setUp("a.txt", "b.txt", "x.txt", "folder/")
        val conflicts = Conflicts(
            BatchRenameConflictDecision.Replace(all = true), BatchRenameConflictDecision.Skip()
        )
        run(listOf(entry("a.txt", "x.txt"), entry("b.txt", "folder")), conflicts)
        assertEquals(listOf("a.txt->x.txt", "b.txt->folder"), conflicts.asked)
        assertEquals(listOf(true, false), conflicts.replaceOffered)
        assertTrue(java.io.File(dir(), "folder").isDirectory)
        assertEquals("content of b.txt", java.io.File(dir(), "b.txt").readText())
    }

    @Test
    fun conflictSuggestsAFreeNumberedName() {
        setUp("a.txt", "taken.txt", "taken (1).txt")
        val conflicts = Conflicts(BatchRenameConflictDecision.Skip())
        run(listOf(entry("a.txt", "taken.txt")), conflicts)
        assertEquals(listOf("taken (2).txt"), conflicts.suggested)
    }

    @Test
    fun conflictCanBeRenamedToAnotherName() {
        setUp("a.txt", "taken.txt")
        val conflicts = Conflicts(
            BatchRenameConflictDecision.Rename("taken.txt"), BatchRenameConflictDecision.Rename("free.txt")
        )
        run(listOf(entry("a.txt", "taken.txt")), conflicts)
        assertEquals(2, conflicts.asked.size)
        assertEquals(
            mapOf("taken.txt" to "content of taken.txt", "free.txt" to "content of a.txt"), listing()
        )
    }

    @Test
    fun conflictCanBeSkipped() {
        setUp("a.txt", "b.txt", "taken.txt")
        val result = run(
            listOf(entry("a.txt", "taken.txt"), entry("b.txt", "c.txt")),
            Conflicts(BatchRenameConflictDecision.Skip())
        )
        assertEquals(
            mapOf("a.txt" to "content of a.txt", "taken.txt" to "content of taken.txt",
                "c.txt" to "content of b.txt"),
            listing()
        )
        assertEquals(listOf(BatchRenameOutcome.SKIPPED, BatchRenameOutcome.RENAMED), result.outcomes)
    }

    @Test
    fun skipAllAsksOnlyOnce() {
        setUp("a.txt", "b.txt", "x.txt", "y.txt")
        val conflicts = Conflicts(BatchRenameConflictDecision.Skip(all = true))
        run(listOf(entry("a.txt", "x.txt"), entry("b.txt", "y.txt")), conflicts)
        assertEquals(1, conflicts.asked.size)
        assertEquals(
            mapOf("a.txt" to "content of a.txt", "b.txt" to "content of b.txt",
                "x.txt" to "content of x.txt", "y.txt" to "content of y.txt"),
            listing()
        )
    }

    @Test
    fun cancelKeepsFinishedRenamesAndRestoresParkedItems() {
        setUp("a.txt", "b.txt", "taken.txt")
        val result = run(
            listOf(entry("a.txt", "b2.txt"), entry("b.txt", "taken.txt")),
            Conflicts(BatchRenameConflictDecision.Cancel)
        )
        assertTrue(result.canceled)
        // a.txt was already renamed before the conflict; b.txt is put back.
        assertEquals(
            mapOf("b2.txt" to "content of a.txt", "b.txt" to "content of b.txt",
                "taken.txt" to "content of taken.txt"),
            listing()
        )
        assertEquals(listOf(BatchRenameOutcome.RENAMED, BatchRenameOutcome.NOT_RUN), result.outcomes)
    }

    @Test
    fun skippedItemWhoseOriginalNameWasTakenGetsANumberedName() {
        setUp("a.txt", "b.txt", "taken.txt")
        // a takes b's name; b cannot take "taken.txt" and is skipped, so it cannot go back to b.
        val result = run(
            listOf(entry("a.txt", "b.txt"), entry("b.txt", "taken.txt")),
            Conflicts(BatchRenameConflictDecision.Skip())
        )
        assertEquals(
            mapOf("b.txt" to "content of a.txt", "b (1).txt" to "content of b.txt",
                "taken.txt" to "content of taken.txt"),
            listing()
        )
        assertEquals("b (1).txt", result.finalNames[1])
    }

    @Test
    fun itemsInDifferentFoldersAreIndependent() {
        setUp("a.txt")
        java8.nio.file.Files.createDirectory(fs.path("/other"))
        java8.nio.file.Files.write(fs.path("/other/a.txt"), "other".toByteArray())
        run(listOf(entry("a.txt", "z.txt"), entry("a.txt", "z.txt", "/other")))
        assertEquals(mapOf("z.txt" to "content of a.txt"), listing())
        assertEquals("other", java.io.File(dir().parentFile, "other/z.txt").readText())
    }
}
