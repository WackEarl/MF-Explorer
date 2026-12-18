/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.content.Context
import android.media.MediaMetadataRetriever
import coil.request.ImageRequest
import coil.request.Parameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The video frame parameters that VideoFrameFetcher reads used to come from coil-video. They are
 * defined locally now, under the same keys coil-video used.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoFrameParametersTest {
    private val context: Context
        get() = RuntimeEnvironment.getApplication()

    private fun parameters(block: ImageRequest.Builder.() -> Unit): Parameters =
        ImageRequest.Builder(context).apply(block).build().parameters

    @Test
    fun withoutParametersTheFrameIsAtOneThirdWithTheClosestSyncFrame() {
        val parameters = Parameters.EMPTY
        assertEquals(1.0 / 3.0, videoFramePercent(parameters), 0.0)
        assertEquals(
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, videoFrameOption(parameters)
        )
    }

    @Test
    fun theFramePercentAndOptionComeFromTheRequest() {
        val parameters = parameters {
            videoFramePercent(0.75)
            videoFrameOption(MediaMetadataRetriever.OPTION_CLOSEST)
        }
        assertEquals(0.75, parameters.videoFramePercent()!!, 0.0)
        assertEquals(0.75, videoFramePercent(parameters), 0.0)
        assertEquals(MediaMetadataRetriever.OPTION_CLOSEST, videoFrameOption(parameters))
    }

    @Test
    fun theKeysAreThoseOfCoilVideo() {
        val parameters = parameters {
            videoFramePercent(0.5)
            videoFrameOption(MediaMetadataRetriever.OPTION_NEXT_SYNC)
        }
        assertEquals(0.5, parameters.value<Double>("coil#video_frame_percent")!!, 0.0)
        assertEquals(
            MediaMetadataRetriever.OPTION_NEXT_SYNC, parameters.value<Int>("coil#video_frame_option")
        )
        val fromCoilVideo = Parameters.Builder()
            .set("coil#video_frame_percent", 0.25)
            .set("coil#video_frame_option", MediaMetadataRetriever.OPTION_PREVIOUS_SYNC)
            .build()
        assertEquals(0.25, videoFramePercent(fromCoilVideo), 0.0)
        assertEquals(
            MediaMetadataRetriever.OPTION_PREVIOUS_SYNC, videoFrameOption(fromCoilVideo)
        )
    }

    @Test
    fun invalidValuesAreRejectedLikeInCoilVideo() {
        assertThrows(IllegalArgumentException::class.java) {
            ImageRequest.Builder(context).videoFramePercent(1.5)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageRequest.Builder(context).videoFramePercent(-0.1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ImageRequest.Builder(context).videoFrameOption(42)
        }
        assertNull(Parameters.EMPTY.videoFramePercent())
    }
}
