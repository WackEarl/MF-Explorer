/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import me.zhanghai.android.files.R

/**
 * The notification of the audio player, which is also what the media card of the system shows.
 *
 * The card says "title by artist is playing from app" and takes the artist from the notification
 * when the session has none: a file without an artist would be "by null". So the text of the
 * notification is never empty: the artist, else the album artist, else a text for an unknown
 * artist. The metadata of the session stays as it is; the player screen leaves a missing artist
 * out.
 */
@OptIn(UnstableApi::class)
class AudioNotificationProvider(private val appContext: Context) :
    DefaultMediaNotificationProvider(
        appContext,
        NotificationIdProvider { DEFAULT_NOTIFICATION_ID },
        DEFAULT_CHANNEL_ID,
        R.string.audio_player_notification_channel
    ) {
    override fun getNotificationContentText(metadata: MediaMetadata): CharSequence =
        contentTextOf(metadata)

    internal fun contentTextOf(metadata: MediaMetadata): CharSequence =
        listOf(metadata.artist, metadata.albumArtist)
            .firstOrNull { !it.isNullOrBlank() }
            ?: appContext.getString(R.string.audio_player_unknown_artist)
}
