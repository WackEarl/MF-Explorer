/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Files
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.runBlocking
import me.zhanghai.android.files.trash.JvmTestFileSystem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException

/** Folders and files are counted separately, each up to "99+", within one bounded scan. */
@RunWith(RobolectricTestRunner::class)
class FolderPreviewPerTypeCountTest {
    private fun shown(summary: FolderPreviewSummary): Pair<String, String> =
        formatFolderCount(summary.subfolderCount, summary.subfolderCountComplete) to
            formatFolderCount(summary.fileCount, summary.fileCountComplete)

    private fun mixedFolder(folders: Int, files: Int): File {
        val root = File.createTempFile("mf-folder-mixed", "").apply {
            delete()
            mkdirs()
        }
        repeat(folders) { File(root, "d%03d".format(it)).mkdirs() }
        repeat(files) { File(root, "f%03d.txt".format(it)).writeBytes(byteArrayOf(1)) }
        return root
    }

    private fun scanMixed(folders: Int, files: Int, foldersFirst: Boolean?): Pair<String, String> {
        val root = mixedFolder(folders, files)
        try {
            // null interleaves folders and files, as a file system listing usually does.
            val order = if (foldersFirst == null) {
                compareBy<File> { it.name.drop(1) }.thenBy { it.name }
            } else {
                compareBy<File> { it.isDirectory != foldersFirst }.thenBy { it.name }
            }
            val fs = JvmTestFileSystem(root, listingOrder = order)
            return shown(runBlocking { DefaultFolderPreviewScanner(showHiddenFiles = { false }).scan(fs.path("/"))!! })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun smallMixedFolderShowsExactCounts() {
        assertEquals("39" to "61", scanMixed(39, 61, foldersFirst = true))
        assertEquals("39" to "61", scanMixed(39, 61, foldersFirst = false))
    }

    @Test
    fun moreThan100EntriesInTotalStillCountExactly() {
        // The former limit of 100 entries in total showed such a folder as "39+" and "61+".
        assertEquals("39" to "70", scanMixed(39, 70, foldersFirst = true))
        assertEquals("39" to "70", scanMixed(39, 70, foldersFirst = false))
    }

    @Test
    fun manyFilesDoNotMakeTheFolderCountIncomplete() {
        assertEquals("3" to "99+", scanMixed(3, 150, foldersFirst = false))
        assertEquals("3" to "99+", scanMixed(3, 150, foldersFirst = true))
    }

    @Test
    fun hardLimitKeepsFoldersSeenWithinIt() {
        // The scan stops at 200 entries; with folders listed first all 3 were counted, but the
        // scan cannot know that no folder follows, so the count stays marked incomplete.
        assertEquals("3+" to "99+", scanMixed(3, 300, foldersFirst = true))
        assertEquals("0+" to "99+", scanMixed(3, 300, foldersFirst = false))
    }

    @Test
    fun bothTypesAboveTheCapShow99Plus() {
        assertEquals("99+" to "99+", scanMixed(250, 250, foldersFirst = null))
    }

    @Test
    fun hardLimitWithOneTypeListedFirstLeavesTheOtherIncomplete() {
        assertEquals("99+" to "0+", scanMixed(250, 250, foldersFirst = true))
        assertEquals("0+" to "99+", scanMixed(250, 250, foldersFirst = false))
    }

    @Test
    fun coverLookupHasItsOwnBudgetAfterASlowListing() = runBlocking {
        val root = mixedFolder(0, 200)
        File(root, "folder.jpg").writeBytes(byteArrayOf(1))
        try {
            var now = 0L
            var clockCalls = 0
            val scanner = DefaultFolderPreviewScanner(
                showHiddenFiles = { false },
                scanTimeoutMillis = 8_000L,
                // A slow listing, like one large NFS READDIRPLUS: it used 7.8 of the 8 s.
                clockMillis = {
                    if (++clockCalls == 2) {
                        now = 7_800L
                    }
                    now
                },
                lookUpAttributes = { path: Path ->
                    // Every direct lookup is a round trip of 150 ms.
                    now += 150L
                    try {
                        Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                    } catch (_: IOException) {
                        null
                    }
                }
            )
            val fs = JvmTestFileSystem(
                root, listingOrder = compareBy<File> { it.name == "folder.jpg" }.thenBy { it.name }
            )
            val summary = scanner.scan(fs.path("/"))
            assertNotNull(summary)
            assertEquals("folder.jpg", summary!!.previewCandidates.firstOrNull()?.first?.name)
        } finally {
            root.deleteRecursively()
        }
    }
}
