/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/**
 * The [MediaItem]s of the audio player.
 *
 * The media id and the URI of an item are the same URI: one of this app's file provider for a file
 * of a storage of the app, which the service reads straight from its path, or one of another app
 * for a file that was opened from outside. The id lets the service find the file again after the
 * activity was restarted.
 *
 * What the tags of a file say comes first: its title and its cover. The metadata of an item
 * therefore carries neither a title nor a cover URI, because ExoPlayer puts the metadata of the
 * item over what it reads from the tags, and a cover URI would even wipe the cover in the tags.
 * The name of the file without its extension and the cover of the folder only wait in the extras
 * of the item, as the fallback; [AudioMetadataMerge] puts them in where the tags have nothing.
 */
object AudioMediaItems {
    private const val EXTRA_NETWORK = "me.zhanghai.android.files.viewer.audio.extra.NETWORK"
    private const val EXTRA_FILE_TITLE = "me.zhanghai.android.files.viewer.audio.extra.FILE_TITLE"
    private const val EXTRA_FOLDER_COVER =
        "me.zhanghai.android.files.viewer.audio.extra.FOLDER_COVER"

    fun create(uri: Uri, fileName: String?, coverUri: Uri?, isNetwork: Boolean): MediaItem =
        MediaItem.Builder()
            .setMediaId(uri.toString())
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setExtras(
                        Bundle().apply {
                            putBoolean(EXTRA_NETWORK, isNetwork)
                            fileName?.let { putString(EXTRA_FILE_TITLE, titleOf(it)) }
                            coverUri?.let { putString(EXTRA_FOLDER_COVER, it.toString()) }
                        }
                    )
                    .build()
            )
            .build()

    /** The name of the file without its extension, which is the title where the tags have none. */
    fun fileTitleOf(metadata: MediaMetadata): String? =
        metadata.extras?.getString(EXTRA_FILE_TITLE)

    /** The cover of the folder, which is the cover where the tags have none. */
    fun folderCoverOf(metadata: MediaMetadata): Uri? =
        metadata.extras?.getString(EXTRA_FOLDER_COVER)?.let(Uri::parse)

    /** Whether the file of [item] is read over a network, which needs the Wi-Fi to stay awake. */
    fun isNetwork(item: MediaItem?): Boolean =
        item?.mediaMetadata?.extras?.getBoolean(EXTRA_NETWORK, false) == true

    /**
     * The wake mode of the player for [item]. A file on the device needs the CPU to stay awake with
     * the screen off, a file on a network also the Wi-Fi: without it the connection to a NAS may
     * break once the screen has been off for a while.
     */
    fun wakeModeFor(item: MediaItem?): Int =
        if (isNetwork(item)) C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL

    /** The name of a file without its last extension. */
    fun titleOf(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }
}
