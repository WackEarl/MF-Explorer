/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import androidx.media3.common.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The text under the title in the notification and the media card: never empty, never "null". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioNotificationProviderTest {
    private val provider = AudioNotificationProvider(RuntimeEnvironment.getApplication())

    private fun text(metadata: MediaMetadata) = provider.contentTextOf(metadata).toString()

    @Test
    fun theArtistIsTheText() {
        val metadata = MediaMetadata.Builder().setArtist("Tag Artist").setAlbumArtist("Album Artist")

        assertEquals("Tag Artist", text(metadata.build()))
    }

    @Test
    fun withoutAnArtistTheAlbumArtistIsTheText() {
        val metadata = MediaMetadata.Builder().setAlbumArtist("Album Artist").build()

        assertEquals("Album Artist", text(metadata))
    }

    @Test
    fun withNeitherTheTextSaysTheArtistIsUnknown() {
        assertEquals("Unknown artist", text(MediaMetadata.EMPTY))
    }

    @Test
    fun anEmptyOrBlankArtistCountsAsMissing() {
        val metadata = MediaMetadata.Builder().setArtist("").setAlbumArtist("  ").build()

        assertEquals("Unknown artist", text(metadata))
    }

    @Test
    @Config(sdk = [35], application = Application::class, qualifiers = "de")
    fun theTextOfAnUnknownArtistIsGerman() {
        assertEquals("Unbekannter Interpret", text(MediaMetadata.EMPTY))
    }
}
