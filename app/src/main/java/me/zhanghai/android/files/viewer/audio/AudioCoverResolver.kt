/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import me.zhanghai.android.files.filelist.FOLDER_PREVIEW_IMAGE_EXTENSIONS
import me.zhanghai.android.files.filelist.FolderPreviewCandidate
import me.zhanghai.android.files.filelist.NAMED_ARTWORK_BASES
import me.zhanghai.android.files.filelist.NaturalOrderComparator
import java.util.Locale

/**
 * Picks the cover of an album from the files that sit next to its tracks.
 *
 * The names are those of the folder preview ([NAMED_ARTWORK_BASES], and the name of the folder
 * itself), in the same order, so a folder shows the same picture in the list and in the player.
 * Unlike the folder preview there is no fallback to the first image of the folder: a photo that
 * happens to lie next to the music is not a cover. A `.nomedia` file does not turn the cover
 * off: it is how a music folder keeps its pictures out of the gallery, and the file is not even
 * in the listing while hidden files are not shown.
 *
 * The cover of the file itself, which the player reads from its tags, comes first. This is only
 * the fallback for a file without one.
 */
object AudioCoverResolver {
    /** The best cover among [entries], or null if there is none. */
    fun <T> pick(entries: Iterable<FolderPreviewCandidate<T>>, folderName: String): T? {
        val folder = folderName.trim().lowercase(Locale.ROOT)
        val bases = if (folder.isNotEmpty() && folder !in NAMED_ARTWORK_BASES) {
            NAMED_ARTWORK_BASES + folder
        } else {
            NAMED_ARTWORK_BASES
        }
        return entries.asSequence()
            .filter { !it.isDirectory && !it.isHidden && !it.name.startsWith(".") }
            .mapNotNull { entry ->
                val dot = entry.name.lastIndexOf('.')
                if (dot <= 0 || dot == entry.name.lastIndex) {
                    return@mapNotNull null
                }
                val extension = entry.name.substring(dot + 1).lowercase(Locale.ROOT)
                val rank = bases.indexOf(entry.name.substring(0, dot).lowercase(Locale.ROOT))
                if (extension in FOLDER_PREVIEW_IMAGE_EXTENSIONS && rank != -1) {
                    Triple(rank, entry.name, entry.payload)
                } else {
                    null
                }
            }
            .sortedWith(
                compareBy<Triple<Int, String, T>> { it.first }
                    .thenBy(NaturalOrderComparator) { it.second }
            )
            .firstOrNull()
            ?.third
    }
}
