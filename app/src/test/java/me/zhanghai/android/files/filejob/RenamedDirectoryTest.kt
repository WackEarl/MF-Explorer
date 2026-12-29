/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import java.io.IOException
import me.zhanghai.android.files.testing.TestFileSystem
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config

/** A folder renamed in the conflict dialog receives its content under the new name. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [35], shadows = [ShadowBackgroundActivityStarter::class])
class RenamedDirectoryTest(private val isMove: Boolean) {
    private val harness by lazy { FileJobTestHarness() }
    private val sourceFs by lazy { harness.newFileSystem("src") }
    private val targetFs by lazy { harness.newFileSystem("dst") }

    @Before
    fun setUp() {
        ShadowBackgroundActivityStarter.reset()
        sourceFs.tree("/a/", "/a/folder/", "/a/folder/one.txt", "/a/folder/sub/",
            "/a/folder/sub/two.txt")
        targetFs.tree("/b/", "/b/folder/")
    }

    @After
    fun tearDown() {
        ShadowBackgroundActivityStarter.reset()
    }

    /** Each file holds its own path, so that the target shows where a file came from. */
    private fun TestFileSystem.tree(vararg entries: String) {
        for (entry in entries) {
            if (entry.endsWith("/")) {
                directory(entry.removeSuffix("/"))
            } else {
                file(entry, "${provider().scheme}:$entry")
            }
        }
    }

    /** Renames what conflicts at a path in [newNames] and merges everything else. */
    private fun rename(vararg newNames: Pair<String, String>) {
        val names = newNames.toMap()
        ShadowBackgroundActivityStarter.conflictAnswer = { args ->
            val newName = names[args.targetFile.path.toString()]
            ShadowBackgroundActivityStarter.conflictName = newName
            if (newName != null) {
                FileJobConflictAction.RENAME
            } else {
                FileJobConflictAction.MERGE_OR_REPLACE
            }
        }
    }

    private fun transfer(vararg sources: String) {
        val paths = sources.map { sourceFs.path(it) }
        val target = targetFs.path("/b")
        harness.run(if (isMove) MoveFileJob(paths, target) else CopyFileJob(paths, target))
    }

    private fun snapshot(fs: TestFileSystem): Map<String, String?> =
        fs.files().associateWith { fs.content(it) }

    /**
     * The target holds what it held before, plus [added], each a directory ending in "/" or a file
     * with the source path it came from.
     */
    private fun assertTarget(before: Map<String, String?>, vararg added: Pair<String, String?>) {
        val expected = before + added.associate { (path, from) ->
            path.removeSuffix("/") to (from?.let { "src:$it" } ?: "")
        }
        assertEquals(expected, snapshot(targetFs))
    }

    private fun assertSourceGoneAfterMove(vararg paths: String) {
        for (path in paths) {
            if (isMove) {
                harness.assertMissing(sourceFs, path)
            } else {
                harness.assertExists(sourceFs, path)
            }
        }
    }

    @Test
    fun aRenamedFolderReceivesItsContent() {
        targetFs.tree("/b/folder/one.txt", "/b/folder/sub/", "/b/folder/sub/own.txt")
        val before = snapshot(targetFs)
        rename("/b/folder" to "folder2")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder2/" to null,
            "/b/folder2/one.txt" to "/a/folder/one.txt",
            "/b/folder2/sub/" to null,
            "/b/folder2/sub/two.txt" to "/a/folder/sub/two.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun aFolderRenamedInsideAMergeReceivesItsContent() {
        targetFs.tree("/b/folder/sub/", "/b/folder/sub/own.txt")
        val before = snapshot(targetFs)
        rename("/b/folder/sub" to "sub2")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder/one.txt" to "/a/folder/one.txt",
            "/b/folder/sub2/" to null,
            "/b/folder/sub2/two.txt" to "/a/folder/sub/two.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun anEntryVisitedAfterARenamedFolderStaysOutsideOfIt() {
        // Listed after "sub", as entries are listed in the order they were added.
        sourceFs.tree("/a/folder/last.txt")
        targetFs.tree("/b/folder/sub/", "/b/folder/sub/own.txt")
        val before = snapshot(targetFs)
        rename("/b/folder/sub" to "sub2")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder/one.txt" to "/a/folder/one.txt",
            "/b/folder/sub2/" to null,
            "/b/folder/sub2/two.txt" to "/a/folder/sub/two.txt",
            "/b/folder/last.txt" to "/a/folder/last.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun deeperFoldersFollowARenamedFolder() {
        sourceFs.tree("/a/folder/sub/deep/", "/a/folder/sub/deep/three.txt")
        val before = snapshot(targetFs)
        rename("/b/folder" to "folder2")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder2/" to null,
            "/b/folder2/one.txt" to "/a/folder/one.txt",
            "/b/folder2/sub/" to null,
            "/b/folder2/sub/two.txt" to "/a/folder/sub/two.txt",
            "/b/folder2/sub/deep/" to null,
            "/b/folder2/sub/deep/three.txt" to "/a/folder/sub/deep/three.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun aNewNameThatIsAFolderCanBeMergedInto() {
        targetFs.tree("/b/folder/own.txt", "/b/folder2/", "/b/folder2/own.txt")
        val before = snapshot(targetFs)
        rename("/b/folder" to "folder2")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder2/one.txt" to "/a/folder/one.txt",
            "/b/folder2/sub/" to null,
            "/b/folder2/sub/two.txt" to "/a/folder/sub/two.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun theNextSourceKeepsItsOwnName() {
        sourceFs.tree("/a/other/", "/a/other/three.txt")
        val before = snapshot(targetFs)
        rename("/b/folder" to "folder2")

        transfer("/a/folder", "/a/other")

        assertTarget(
            before,
            "/b/folder2/" to null,
            "/b/folder2/one.txt" to "/a/folder/one.txt",
            "/b/folder2/sub/" to null,
            "/b/folder2/sub/two.txt" to "/a/folder/sub/two.txt",
            "/b/other/" to null,
            "/b/other/three.txt" to "/a/other/three.txt"
        )
        assertSourceGoneAfterMove("/a/folder", "/a/other")
    }

    @Test
    fun aRenamedFileDoesNotAffectItsNeighbours() {
        targetFs.tree("/b/folder/one.txt")
        val before = snapshot(targetFs)
        rename("/b/folder/one.txt" to "one2.txt")

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder/one2.txt" to "/a/folder/one.txt",
            "/b/folder/sub/" to null,
            "/b/folder/sub/two.txt" to "/a/folder/sub/two.txt"
        )
        assertSourceGoneAfterMove("/a/folder")
    }

    @Test
    fun aSkippedFileKeepsTheSourceOfARenamedFolder() {
        assumeTrue(isMove)
        val before = snapshot(targetFs)
        rename("/b/folder" to "folder2")
        sourceFs.onRead = { path, _ ->
            if (path == "/a/folder/one.txt") throw IOException(path)
        }
        ShadowBackgroundActivityStarter.answer = FileJobErrorAction.NEGATIVE

        transfer("/a/folder")

        assertTarget(
            before,
            "/b/folder2/" to null,
            "/b/folder2/sub/" to null,
            "/b/folder2/sub/two.txt" to "/a/folder/sub/two.txt"
        )
        harness.assertText(sourceFs, "/a/folder/one.txt", "src:/a/folder/one.txt")
        harness.assertExists(sourceFs, "/a/folder")
        harness.assertMissing(sourceFs, "/a/folder/sub")
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "isMove = {0}")
        fun parameters(): List<Array<Any>> = listOf(arrayOf(false), arrayOf(true))
    }
}
