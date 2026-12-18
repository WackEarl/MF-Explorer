/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import androidx.media3.common.PlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speeds, swipes, time texts and error kinds of the video player. */
class VideoPlayerLogicTest {
    @Test
    fun speedsRangeFromSlowMotionToDoubleAndIncludeNormal() {
        assertEquals(0.25f, PlaybackSpeeds.ALL.first(), 0f)
        assertEquals(2f, PlaybackSpeeds.ALL.last(), 0f)
        assertTrue(PlaybackSpeeds.NORMAL in PlaybackSpeeds.ALL)
        assertEquals(PlaybackSpeeds.ALL.sorted(), PlaybackSpeeds.ALL)
        assertEquals(PlaybackSpeeds.ALL.distinct(), PlaybackSpeeds.ALL)
    }

    @Test
    fun speedLabels() {
        assertEquals("0.25×", PlaybackSpeeds.label(0.25f))
        assertEquals("0.5×", PlaybackSpeeds.label(0.5f))
        assertEquals("0.75×", PlaybackSpeeds.label(0.75f))
        assertEquals("1×", PlaybackSpeeds.label(1f))
        assertEquals("1.25×", PlaybackSpeeds.label(1.25f))
        assertEquals("2×", PlaybackSpeeds.label(2f))
    }

    @Test
    fun nearestSpeedAlwaysIsAnOfferedOne() {
        assertEquals(1f, PlaybackSpeeds.nearest(1.02f), 0f)
        assertEquals(0.25f, PlaybackSpeeds.nearest(0.1f), 0f)
        assertEquals(2f, PlaybackSpeeds.nearest(5f), 0f)
        assertEquals(1.5f, PlaybackSpeeds.nearest(1.45f), 0f)
        for (speed in listOf(-3f, 0f, 0.3f, 1.1f, 9f)) {
            assertTrue(PlaybackSpeeds.nearest(speed) in PlaybackSpeeds.ALL)
        }
    }

    @Test
    fun timeTexts() {
        assertEquals("0:00", VideoTime.format(0))
        assertEquals("0:00", VideoTime.format(-5))
        assertEquals("0:59", VideoTime.format(59_999))
        assertEquals("1:05", VideoTime.format(65_000))
        assertEquals("59:59", VideoTime.format(3_599_000))
        assertEquals("1:00:00", VideoTime.format(3_600_000))
        assertEquals("2:03:04", VideoTime.format(7_384_000))
    }

    @Test
    fun swipeStaysUndecidedInsideTheSlop() {
        assertEquals(SwipeAction.NONE, SwipeGesture.decide(100f, 1000f, 5f, -7f, 20f))
    }

    @Test
    fun horizontalSwipeSeeksWhereverItStarts() {
        assertEquals(SwipeAction.SEEK, SwipeGesture.decide(100f, 1000f, 60f, 10f, 20f))
        assertEquals(SwipeAction.SEEK, SwipeGesture.decide(900f, 1000f, -60f, 10f, 20f))
    }

    @Test
    fun verticalSwipeOnTheLeftIsBrightnessAndOnTheRightVolume() {
        assertEquals(SwipeAction.BRIGHTNESS, SwipeGesture.decide(100f, 1000f, 5f, -60f, 20f))
        assertEquals(SwipeAction.VOLUME, SwipeGesture.decide(900f, 1000f, 5f, 60f, 20f))
        // The middle belongs to the right half.
        assertEquals(SwipeAction.VOLUME, SwipeGesture.decide(500f, 1000f, 0f, 60f, 20f))
    }

    @Test
    fun seekSwipeOverTheFullWidthSeeksNinetySeconds() {
        assertEquals(
            100_000L + 90_000L,
            SwipeGesture.seekTarget(100_000, 1000f, 1000f, 600_000)
        )
        assertEquals(
            100_000L - 45_000L,
            SwipeGesture.seekTarget(100_000, -500f, 1000f, 600_000)
        )
    }

    @Test
    fun seekSwipeStaysInsideTheMedia() {
        assertEquals(0L, SwipeGesture.seekTarget(10_000, -1000f, 1000f, 600_000))
        assertEquals(600_000L, SwipeGesture.seekTarget(590_000, 1000f, 1000f, 600_000))
    }

    @Test
    fun seekSwipeOfAShortClipSpansTheClip() {
        // A 30 second clip is crossed by one swipe over the width.
        assertEquals(30_000L, SwipeGesture.seekTarget(0, 1000f, 1000f, 30_000))
    }

    @Test
    fun seekSwipeOfUnknownDurationDoesNothing() {
        assertEquals(7_000L, SwipeGesture.seekTarget(7_000, 300f, 1000f, 0))
        assertEquals(7_000L, SwipeGesture.seekTarget(7_000, 300f, 0f, 60_000))
    }

    @Test
    fun levelFollowsTheSwipeUpAndStaysInRange() {
        assertEquals(0.5f, SwipeGesture.level(0.5f, 0f, 1000f), 0.0001f)
        assertEquals(0.7f, SwipeGesture.level(0.5f, -200f, 1000f), 0.0001f)
        assertEquals(0.3f, SwipeGesture.level(0.5f, 200f, 1000f), 0.0001f)
        assertEquals(1f, SwipeGesture.level(0.9f, -900f, 1000f), 0f)
        assertEquals(0f, SwipeGesture.level(0.1f, 900f, 1000f), 0f)
        assertEquals(0.4f, SwipeGesture.level(0.4f, 50f, 0f), 0f)
    }

    @Test
    fun errorCodesMapToWhatTheUserCanDo() {
        assertEquals(
            VideoErrorKind.NOT_FOUND,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND)
        )
        assertEquals(
            VideoErrorKind.NO_PERMISSION,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_IO_NO_PERMISSION)
        )
        for (code in listOf(
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE
        )) {
            assertEquals(VideoErrorKind.READ_FAILED, VideoErrorKind.fromErrorCode(code))
        }
        assertEquals(
            VideoErrorKind.DAMAGED,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        )
        assertEquals(
            VideoErrorKind.UNSUPPORTED,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED)
        )
        assertEquals(
            VideoErrorKind.UNSUPPORTED,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED)
        )
        assertEquals(
            VideoErrorKind.DECODER,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED)
        )
        assertEquals(
            VideoErrorKind.OTHER,
            VideoErrorKind.fromErrorCode(PlaybackException.ERROR_CODE_UNSPECIFIED)
        )
        assertEquals(VideoErrorKind.OTHER, VideoErrorKind.fromErrorCode(123456))
    }
}
