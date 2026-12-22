/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.MediaMetadata

/**
 * What the audio player shows of a file: what the tags say first, then what the app knows of it.
 * See [AudioMediaItems] for where the fallback comes from.
 */
object AudioMetadataMerge {
    /**
     * [metadata] as the player reports it (the tags and the extras of the item) with the fallback
     * put in: the title is the one in the tags, else the name of the file; the cover is the one in
     * the tags, else the one of the folder. Everything else stays as it is.
     */
    fun forDisplay(metadata: MediaMetadata): MediaMetadata {
        val builder = metadata.buildUpon()
        if (metadata.title.isNullOrBlank()) {
            builder.setTitle(AudioMediaItems.fileTitleOf(metadata))
        }
        if (metadata.artworkData != null) {
            builder.setArtworkUri(null)
        } else {
            builder.setArtworkUri(AudioMediaItems.folderCoverOf(metadata))
        }
        return builder.build()
    }
}
