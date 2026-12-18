/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.file

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** .lz4, .lzh and .lha files are recognised as archives and opened as such. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ArchiveLz4LzhRecognitionTest {
    private fun assertArchive(fileName: String, mimeType: String) {
        val guessed = MimeType.guessFromPath("/storage/Download/$fileName")
        assertEquals(fileName, mimeType, guessed.value)
        assertTrue("$fileName is opened as an archive", guessed.isSupportedArchive)
        assertEquals(fileName, MimeTypeIcon.ARCHIVE, guessed.icon)
    }

    @Test
    fun lz4FilesAreArchives() {
        assertArchive("notes.txt.lz4", "application/x-lz4")
        assertArchive("backup.tar.lz4", "application/x-lz4")
        assertArchive("BACKUP.TAR.LZ4", "application/x-lz4")
    }

    @Test
    fun lzhAndLhaFilesAreArchives() {
        assertArchive("archive.lzh", "application/x-lzh")
        assertArchive("archive.lha", "application/x-lha")
        assertArchive("ARCHIVE.LZH", "application/x-lzh")
    }
}
