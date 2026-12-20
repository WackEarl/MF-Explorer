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
 * Until the player has read the tags of a file, the title is its name without the extension. The
 * cover of the folder is only the fallback: the cover in the tags of the file, which the player
 * reads, replaces it.
 */
object AudioMediaItems {
    private const val EXTRA_NETWORK = "me.zhanghai.android.files.viewer.audio.extra.NETWORK"

    fun create(uri: Uri, fileName: String?, coverUri: Uri?, isNetwork: Boolean): MediaItem =
        MediaItem.Builder()
            .setMediaId(uri.toString())
            .setUri(uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(fileName?.let(::titleOf))
                    .setArtworkUri(coverUri)
                    .setExtras(Bundle().apply { putBoolean(EXTRA_NETWORK, isNetwork) })
                    .build()
            )
            .build()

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
