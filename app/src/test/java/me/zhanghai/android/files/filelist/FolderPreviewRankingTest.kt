/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderPreviewRankingTest {
    private data class RankingCase(
        val label: String,
        val folderName: String,
        val entries: List<FolderPreviewCandidate<String>>,
        val expected: String?
    )

    private fun file(name: String, isHidden: Boolean = name.startsWith(".")) =
        FolderPreviewCandidate(name = name, isDirectory = false, isHidden = isHidden, payload = name)

    private fun dir(name: String) =
        FolderPreviewCandidate(name = name, isDirectory = true, isHidden = false, payload = name)

    private fun assertCases(cases: List<RankingCase>) {
        for (case in cases) {
            assertEquals(
                "Case failed: ${case.label}",
                case.expected,
                selectFolderPreview(case.entries, case.folderName)
            )
        }
    }

    @Test
    fun selectFolderPreview_namedArtworkPriority() {
        assertCases(
            listOf(
                RankingCase(
                    "cover beats folder, poster, 1 and regular images",
                    "Vacation",
                    listOf(file("a.jpg"), file("1.jpg"), file("folder.png"), file("COVER.JPG")),
                    "COVER.JPG"
                ),
                RankingCase(
                    "folder beats poster",
                    "Movies",
                    listOf(file("poster.jpg"), file("Folder.webp"), file("01.jpg")),
                    "Folder.webp"
                ),
                RankingCase(
                    "poster beats front, album, albumart, thumb and folderName",
                    "Inception",
                    listOf(
                        file("inception.jpg"), file("thumb.png"), file("albumart.jpg"),
                        file("album.jpg"), file("front.jpg"), file("Poster.avif")
                    ),
                    "Poster.avif"
                ),
                RankingCase(
                    "front beats album",
                    "Album",
                    listOf(file("album.png"), file("front.heic")),
                    "front.heic"
                ),
                RankingCase(
                    "album beats albumart and thumb",
                    "Music",
                    listOf(file("thumb.jpg"), file("albumart.jpg"), file("album.bmp")),
                    "album.bmp"
                ),
                RankingCase(
                    "albumart beats thumb",
                    "Music",
                    listOf(file("thumb.gif"), file("AlbumArt.jpeg")),
                    "AlbumArt.jpeg"
                ),
                RankingCase(
                    "thumb beats folderName",
                    "Holiday",
                    listOf(file("Holiday.jpg"), file("thumb.png")),
                    "thumb.png"
                ),
                RankingCase(
                    "folderName beats numbered and regular images",
                    "Summer 2026",
                    listOf(file("1.jpg"), file("aaa.jpg"), file("summer 2026.webp")),
                    "summer 2026.webp"
                )
            )
        )
    }

    @Test
    fun selectFolderPreview_numberedPriority() {
        assertCases(
            listOf(
                RankingCase(
                    "named artwork must be image, not video",
                    "Clips",
                    listOf(file("cover.mp4"), file("01.mkv")),
                    "01.mkv"
                ),
                RankingCase(
                    "numbered 1 beats 01 and 001",
                    "Gallery",
                    listOf(file("001.jpg"), file("01.jpg"), file("1.png"), file("aaa.jpg")),
                    "1.png"
                ),
                RankingCase(
                    "numbered 01 beats 001",
                    "Gallery",
                    listOf(file("001.jpg"), file("01.mp4"), file("aaa.jpg")),
                    "01.mp4"
                ),
                RankingCase(
                    "numbered 001 beats regular images",
                    "Gallery",
                    listOf(file("001.webm"), file("aaa.jpg")),
                    "001.webm"
                ),
                RankingCase(
                    "image beats video on same numbered base",
                    "Mixed",
                    listOf(file("1.mp4"), file("1.jpg")),
                    "1.jpg"
                )
            )
        )
    }

    @Test
    fun selectFolderPreview_naturalOrderAndExclusions() {
        assertCases(
            listOf(
                RankingCase(
                    "first image in natural sort order beats later images and videos",
                    "Photos",
                    listOf(file("img10.jpg"), file("img2.jpg"), file("a_video.mp4")),
                    "img2.jpg"
                ),
                RankingCase(
                    "first video in natural sort order when no images exist",
                    "Videos",
                    listOf(file("ep10.mkv"), file("ep2.mp4"), file("readme.txt")),
                    "ep2.mp4"
                ),
                RankingCase(
                    "hidden dotfiles and hidden-flagged files are ignored",
                    "Hidden",
                    listOf(
                        file(".cover.jpg"), file("cover.png", isHidden = true),
                        file(".1.mp4"), file("visible.jpg")
                    ),
                    "visible.jpg"
                ),
                RankingCase(
                    "directories with media-like names are ignored",
                    "Dirs",
                    listOf(dir("cover.jpg"), dir("1.png"), file("notes.txt")),
                    null
                ),
                RankingCase(
                    "empty or non-media folder returns null",
                    "Docs",
                    listOf(file("readme.md"), file("archive.zip"), file("noext")),
                    null
                )
            )
        )
    }

    @Test
    fun rankFolderPreviews_returnsUpToThreeCandidatesInPriorityOrder() {
        val entries = listOf(
            file("z_video.mp4"),
            file("img2.jpg"),
            file("1.mp4"),
            file("folder.png"),
            file("cover.jpg")
        )
        assertEquals(
            listOf("cover.jpg", "folder.png", "1.mp4"),
            rankFolderPreviews(entries, "Photos")
        )
    }

    private fun rankWithAudio(vararg names: String, maxCandidates: Int = 3): List<String> =
        rankFolderPreviews(
            names.map { file(it) }, "Album", maxCandidates = maxCandidates, includeAudio = true
        )

    @Test
    fun audioIsChosenOnlyWithoutImageOrVideo() {
        assertEquals(listOf("a.jpg", "01.flac"), rankWithAudio("01.flac", "a.jpg"))
        assertEquals(listOf("clip.mp4", "01.flac"), rankWithAudio("01.flac", "clip.mp4"))
        assertEquals(listOf("cover.jpg", "01.flac"), rankWithAudio("01.flac", "cover.jpg"))
        assertEquals(listOf("01.flac"), rankWithAudio("01.flac"))
    }

    @Test
    fun aNumberedAudioFileDoesNotBeatAPlainImage() {
        assertEquals(listOf("a.jpg", "01.mp3"), rankWithAudio("01.mp3", "a.jpg"))
        assertEquals(listOf("a.jpg", "1.mp3"), rankWithAudio("1.mp3", "a.jpg"))
        // A numbered image and video keep their tier.
        assertEquals(
            listOf("01.jpg", "01.mp4", "a.jpg"),
            rankWithAudio("a.jpg", "01.mp4", "01.jpg", "01.mp3")
        )
    }

    @Test
    fun audioIsInNaturalOrderAndLimited() {
        assertEquals(
            listOf("01.mp3", "2.mp3", "10.mp3"),
            rankWithAudio("10.mp3", "2.mp3", "01.mp3", "11.mp3", "12.mp3")
        )
        assertEquals(listOf("01.mp3"), rankWithAudio("10.mp3", "01.mp3", maxCandidates = 1))
    }

    @Test
    fun onlyAudioFormatsWithPicturesAreCandidates() {
        assertEquals(
            listOf("a.mp3", "b.m4a", "c.m4b"),
            rankWithAudio("c.m4b", "b.m4a", "a.mp3", "d.wav", "e.aac", "f.wma")
        )
        assertEquals(
            listOf("a.flac", "b.ogg", "c.oga"),
            rankWithAudio("c.oga", "b.ogg", "a.flac")
        )
        assertEquals(listOf("a.opus", "b.mka"), rankWithAudio("b.mka", "a.opus", "c.wav"))
        assertEquals(emptyList<String>(), rankWithAudio("a.wav", "b.aac"))
    }

    @Test
    fun audioIsNoCandidateWithoutIncludeAudio() {
        val entries = listOf(file("01.mp3"), file("02.flac"))
        assertEquals(emptyList<String>(), rankFolderPreviews(entries, "Album"))
        assertEquals(
            listOf("a.jpg"),
            rankFolderPreviews(entries + file("a.jpg"), "Album", includeAudio = false)
        )
        assertEquals(null, selectFolderPreview(entries, "Album"))
    }

    @Test
    fun hiddenAudioAndAudioFoldersAreSkipped() {
        assertEquals(
            listOf("02.mp3"),
            rankFolderPreviews(
                listOf(file(".01.mp3"), dir("00.mp3"), file("02.mp3")), "Album",
                includeAudio = true
            )
        )
    }

    @Test
    fun formatFolderCount_tableDriven() {
        data class Case(val count: Int, val truncated: Boolean, val expected: String)

        val cases = listOf(
            Case(0, false, "0"),
            Case(1, false, "1"),
            Case(42, false, "42"),
            Case(99, false, "99"),
            Case(100, false, "99+"),
            Case(100, true, "99+"),
            Case(1500, true, "99+"),
            Case(60, true, "60+"),
            Case(0, true, "0+"),
            Case(-5, false, "0")
        )

        for (case in cases) {
            assertEquals(
                "count=${case.count}, truncated=${case.truncated}",
                case.expected,
                formatFolderCount(case.count, !case.truncated)
            )
        }
    }

    @Test
    fun naturalOrderComparator_ordersNumericallyAndCaseInsensitively() {
        val sorted = listOf("IMG10.jpg", "img2.jpg", "img1.jpg", "img20.jpg", "img3.jpg")
            .sortedWith(NaturalOrderComparator)
        assertEquals(
            listOf("img1.jpg", "img2.jpg", "img3.jpg", "IMG10.jpg", "img20.jpg"),
            sorted
        )
        assertTrue(NaturalOrderComparator.compare("01.jpg", "1.jpg") < 0)
    }
}
