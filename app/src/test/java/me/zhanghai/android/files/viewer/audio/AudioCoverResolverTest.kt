/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import me.zhanghai.android.files.filelist.FolderPreviewCandidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioCoverResolverTest {
    private fun file(name: String, directory: Boolean = false) =
        FolderPreviewCandidate(name, directory, payload = name)

    private fun pick(folder: String, vararg names: String): String? =
        AudioCoverResolver.pick(names.map { file(it) }, folder)

    @Test
    fun namedArtworkBeatsOtherNames() {
        assertEquals("cover.jpg", pick("Album", "back.jpg", "cover.jpg", "folder.png"))
    }

    @Test
    fun namesAndExtensionsAreCaseInsensitive() {
        assertEquals("COVER.JPG", pick("Album", "COVER.JPG"))
        assertEquals("Folder.PNG", pick("Album", "Folder.PNG"))
    }

    @Test
    fun folderNameCountsAsACoverName() {
        assertEquals("Dark Side.jpg", pick("Dark Side", "holiday.jpg", "Dark Side.jpg"))
    }

    @Test
    fun thereIsNoFallbackToTheFirstImage() {
        // A photo next to the music is not a cover.
        assertNull(pick("Album", "IMG_0001.jpg", "IMG_0002.jpg"))
    }

    @Test
    fun nonImagesDirectoriesAndHiddenFilesAreNoCover() {
        assertNull(pick("Album", "cover.txt", "cover"))
        assertNull(AudioCoverResolver.pick(listOf(file("cover.jpg", directory = true)), "Album"))
        assertNull(pick("Album", ".cover.jpg"))
    }

    @Test
    fun sameRankIsDecidedInNaturalOrder() {
        assertEquals("cover.jpg", pick("Album", "cover.png", "cover.jpg"))
    }

    @Test
    fun emptyFolderHasNoCover() {
        assertNull(AudioCoverResolver.pick(emptyList<FolderPreviewCandidate<String>>(), ""))
    }
}
