/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import android.content.Intent
import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.isAudio
import me.zhanghai.android.files.filelist.FolderPreviewCandidate
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * The queue of the audio player as the file list makes it: from the files in the order the user
 * sees them. This is the part of the player that knows the file list, so that the list fragment
 * only has to call it.
 */
class AudioFileListQueue(val paths: List<Path>, val startIndex: Int, val cover: Path?) {
    /** The intent that opens the player with this queue. Only this app can start it. */
    fun createIntent(context: Context): Intent =
        Intent(context, AudioPlayerActivity::class.java)
            .setData(paths[startIndex].fileProviderUri)
            .also { AudioPlayRequest.putExtras(it, paths, startIndex, cover) }

    companion object {
        /** The queue of a tap on [tapped] in the listing [files], or null if it is not in it. */
        fun forTap(files: List<FileItem>, tapped: FileItem): AudioFileListQueue? {
            if (files.none { it.path == tapped.path }) {
                return null
            }
            val queue = AudioQueueBuilder.forTap(
                files.map { it.toCandidate() }, tapped.path,
                includeHidden = Settings.FILE_LIST_SHOW_HIDDEN_FILES.valueCompat
            )
            return AudioFileListQueue(queue.items, queue.startIndex, coverOf(files, tapped))
        }

        /** The queue of the audio files among [selected], in the order of the listing [files]. */
        fun forSelection(files: List<FileItem>, selected: Collection<FileItem>): AudioFileListQueue? {
            val queue = AudioQueueBuilder.forSelection(
                files.map { it.toCandidate() }, selected.map { it.path }.toSet()
            )
            val first = queue?.let { q -> files.firstOrNull { it.path == q.items.first() } }
            return if (queue == null || first == null) {
                null
            } else {
                AudioFileListQueue(queue.items, queue.startIndex, coverOf(files, first))
            }
        }

        /** Whether [files] has an audio file, which is what shows "Play" for a selection. */
        fun hasAudio(files: Collection<FileItem>): Boolean =
            files.any { !it.attributes.isDirectory && it.mimeType.isAudio }

        private fun FileItem.toCandidate(): AudioQueueCandidate<Path> =
            AudioQueueCandidate(name, attributes.isDirectory, mimeType.isAudio, path)

        /**
         * The cover next to the files of the listing, for a file that has no cover of its own.
         * With a network folder the picture is only read if the user allows reading network files
         * for thumbnails, like the list does.
         */
        private fun coverOf(files: List<FileItem>, anyFile: FileItem): Path? {
            val path = anyFile.path
            val mayRead = !path.isRemotePath ||
                (!path.isFtpPath && Settings.READ_REMOTE_FILES_FOR_THUMBNAIL.valueCompat)
            if (!Settings.AUDIO_FOLDER_COVER.valueCompat || !mayRead) {
                return null
            }
            val folderName = path.parent?.fileName?.toString().orEmpty()
            return AudioCoverResolver.pick(
                files.map {
                    FolderPreviewCandidate(it.name, it.attributes.isDirectory, it.isHidden, it.path)
                },
                folderName
            )
        }
    }
}
