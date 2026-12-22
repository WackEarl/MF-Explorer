/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the audio player shows of a file: its tags first, what the app knows only as fallback. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioMetadataMergeTest {
    private val coverBytes = byteArrayOf(1, 2, 3, 4)

    private fun tags(): MediaMetadata.Builder =
        MediaMetadata.Builder()
            .setTitle("Tag Title")
            .setArtworkData(coverBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)

    /**
     * What the player reports for [item] whose file has the [tags]: ExoPlayer builds its metadata
     * from the tags and puts the metadata of the item over them (media3-exoplayer 1.11.1,
     * `ExoPlayerImpl.buildUpdatedMediaMetadata`: `staticAndDynamicMediaMetadata.buildUpon()
     * .populate(mediaItem.mediaMetadata)`, "MediaItem metadata is prioritized over metadata
     * within the media").
     */
    private fun playerMetadata(item: MediaItem, tags: MediaMetadata): MediaMetadata =
        tags.buildUpon().populate(item.mediaMetadata).build()

    private fun item(): MediaItem =
        AudioMediaItems.create(
            Uri.parse("content://x/tagged-red.mp3"),
            "tagged-red.mp3",
            Uri.parse("content://x/cover.png"),
            false
        )

    @Test
    fun theTagTitleBeatsTheFileNameInWhatThePlayerReports() {
        val reported = playerMetadata(item(), tags().build())

        assertEquals("Tag Title", reported.title.toString())
    }

    @Test
    fun theTagCoverIsNotWipedByTheFolderCover() {
        val reported = playerMetadata(item(), tags().build())

        assertArrayEquals(coverBytes, reported.artworkData)
    }
}
