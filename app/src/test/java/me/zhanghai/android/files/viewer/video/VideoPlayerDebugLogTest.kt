/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.AnalyticsListener
import me.zhanghai.android.files.viewer.media.safeCodecs
import me.zhanghai.android.files.viewer.media.safeDecoderName
import me.zhanghai.android.files.viewer.media.safeErrorName
import me.zhanghai.android.files.viewer.media.safeMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The debug log lines of the video player, driven through the analytics callbacks. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerDebugLogTest {
    private val lines = mutableListOf<String>()
    private var now = 1_000L
    private var enabled = true
    private val hardware = setOf("c2.qti.avc.decoder", "OMX.qcom.video.decoder.avc")

    private val log = VideoPlayerDebugLog(
        enabled = { enabled },
        clock = { now },
        wallClock = { 0L },
        sink = { lines += it },
        isHardwareDecoder = { name ->
            when {
                name in hardware -> true
                name.startsWith("c2.android.") || name.startsWith("OMX.google.") -> false
                else -> null
            }
        }
    )

    private val eventTime = AnalyticsListener.EventTime(
        0L, Timeline.EMPTY, 0, null, 0L, Timeline.EMPTY, 0, null, 0L, 0L
    )

    /** The lines without their timestamp. */
    private val events: List<String>
        get() = lines.map { it.substringAfter(' ') }

    private fun state(state: Int) = log.onPlaybackStateChanged(eventTime, state)

    private fun seek() {
        val position = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, 0, 0)
        log.onPositionDiscontinuity(
            eventTime, position, position, Player.DISCONTINUITY_REASON_SEEK
        )
    }

    private fun firstFrame() = log.onRenderedFirstFrame(eventTime, Any(), 0L)

    private fun videoFormat(mime: String?, codecs: String?, container: String?) =
        log.onVideoInputFormatChanged(
            eventTime,
            Format.Builder()
                .setSampleMimeType(mime)
                .setCodecs(codecs)
                .setContainerMimeType(container)
                .build(),
            null
        )

    private fun decoder(name: String, initMs: Long = 12L) =
        log.onVideoDecoderInitialized(eventTime, name, 0L, initMs)

    private fun playUntilFirstFrame() {
        state(Player.STATE_BUFFERING)
        state(Player.STATE_READY)
        firstFrame()
    }

    @Test
    fun firstFrameIsTimedFromTheStartOfThePlayer() {
        now = 1_450L
        playUntilFirstFrame()
        assertEquals(listOf("video first-frame ms=450"), events)
    }

    @Test
    fun firstFrameIsLoggedOnlyOnce() {
        playUntilFirstFrame()
        now = 5_000L
        firstFrame()
        assertEquals(1, events.size)
    }

    @Test
    fun videoAndAudioFormatAreLoggedWithMimeTypeCodecsAndContainer() {
        videoFormat("video/avc", "avc1.640028", "video/mp4")
        log.onAudioInputFormatChanged(
            eventTime,
            Format.Builder().setSampleMimeType("audio/mp4a-latm").setCodecs("mp4a.40.2").build(),
            null
        )
        assertEquals(
            listOf(
                "video format track=video mime=video/avc codecs=avc1.640028 container=video/mp4",
                "video format track=audio mime=audio/mp4a-latm codecs=mp4a.40.2 container=-"
            ),
            events
        )
    }

    @Test
    fun firstDecoderIsLoggedWithItsKind() {
        decoder("c2.qti.avc.decoder", initMs = 30L)
        decoder("c2.android.avc.decoder", initMs = 8L)
        assertEquals(
            listOf(
                "video decoder name=c2.qti.avc.decoder kind=hardware initMs=30",
                "video decoder-change from=c2.qti.avc.decoder fromKind=hardware" +
                    " to=c2.android.avc.decoder toKind=software switched=true initMs=8"
            ),
            events
        )
    }

    @Test
    fun changeToADecoderOfTheSameKindIsNoSwitch() {
        decoder("c2.qti.avc.decoder")
        decoder("OMX.qcom.video.decoder.avc")
        decoder("OMX.qcom.video.decoder.avc")
        assertEquals(2, events.size)
        assertTrue(events[1], events[1].contains("switched=false"))
    }

    @Test
    fun unknownDecoderKindIsNoSwitch() {
        decoder("c2.qti.avc.decoder")
        decoder("some.other.decoder")
        assertTrue(events[1], events[1].endsWith("toKind=unknown switched=false initMs=12"))
    }

    @Test
    fun bufferingAfterReadyIsAStallWithItsDuration() {
        playUntilFirstFrame()
        lines.clear()
        now = 2_000L
        state(Player.STATE_BUFFERING)
        now = 2_750L
        state(Player.STATE_READY)
        assertEquals(listOf("video buffering ms=750 end=ready"), events)
    }

    @Test
    fun initialBufferingIsNoStall() {
        playUntilFirstFrame()
        assertFalse(events.any { "buffering" in it })
    }

    @Test
    fun stallThatEndsWithTheReleaseIsLogged() {
        playUntilFirstFrame()
        lines.clear()
        state(Player.STATE_BUFFERING)
        now = 1_300L
        log.onReleased()
        assertEquals(listOf("video buffering ms=300 end=released"), events)
    }

    @Test
    fun seekIsTimedUntilReadyAgain() {
        playUntilFirstFrame()
        lines.clear()
        now = 3_000L
        seek()
        state(Player.STATE_BUFFERING)
        now = 3_400L
        state(Player.STATE_READY)
        assertEquals(listOf("video seek ms=400 end=ready"), events)
    }

    @Test
    fun seekThatStaysReadyIsTimedUntilItsFirstFrame() {
        playUntilFirstFrame()
        lines.clear()
        now = 3_000L
        seek()
        now = 3_050L
        firstFrame()
        assertEquals(listOf("video seek ms=50 end=ready"), events)
    }

    @Test
    fun bufferingOfASeekIsNoStall() {
        playUntilFirstFrame()
        lines.clear()
        seek()
        state(Player.STATE_BUFFERING)
        state(Player.STATE_READY)
        assertEquals(1, events.size)
        assertTrue(events[0], events[0].startsWith("video seek "))
    }

    @Test
    fun seekDuringAStallEndsTheStall() {
        playUntilFirstFrame()
        lines.clear()
        state(Player.STATE_BUFFERING)
        now = 1_200L
        seek()
        now = 1_500L
        state(Player.STATE_READY)
        assertEquals(
            listOf("video buffering ms=200 end=seek", "video seek ms=300 end=ready"),
            events
        )
    }

    @Test
    fun seekReplacedByAnotherSeekIsLoggedAsSuperseded() {
        playUntilFirstFrame()
        lines.clear()
        seek()
        now = 1_100L
        seek()
        now = 1_600L
        firstFrame()
        assertEquals(
            listOf("video seek ms=100 end=superseded", "video seek ms=500 end=ready"),
            events
        )
    }

    @Test
    fun discontinuitiesOtherThanSeeksAreIgnored() {
        playUntilFirstFrame()
        lines.clear()
        val position = Player.PositionInfo(null, 0, null, null, 0, 0L, 0L, 0, 0)
        log.onPositionDiscontinuity(
            eventTime, position, position, Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        )
        log.onReleased()
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun errorIsLoggedWithItsCodeAndName() {
        playUntilFirstFrame()
        lines.clear()
        log.onPlayerError(
            eventTime,
            PlaybackException(
                "Source error smb://nas.local/share/movie.mkv",
                null,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
            )
        )
        assertEquals(
            listOf("video error code=2005 name=ERROR_CODE_IO_FILE_NOT_FOUND kind=not_found"),
            events
        )
    }

    @Test
    fun errorEndsAnOpenStallOrSeek() {
        playUntilFirstFrame()
        lines.clear()
        seek()
        now = 1_090L
        log.onPlayerError(
            eventTime, PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        )
        assertEquals(
            listOf(
                "video seek ms=90 end=error",
                "video error code=4003 name=ERROR_CODE_DECODING_FAILED kind=decoder"
            ),
            events
        )
    }

    @Test
    fun nothingIsLoggedWhileTheDebugLogIsOff() {
        enabled = false
        playUntilFirstFrame()
        videoFormat("video/avc", "avc1.640028", "video/mp4")
        decoder("c2.qti.avc.decoder")
        decoder("c2.android.avc.decoder")
        state(Player.STATE_BUFFERING)
        state(Player.STATE_READY)
        seek()
        state(Player.STATE_READY)
        log.onPlayerError(
            eventTime, PlaybackException(null, null, PlaybackException.ERROR_CODE_DECODING_FAILED)
        )
        log.onReleased()
        assertEquals(emptyList<String>(), lines)
    }

    @Test
    fun linesThatComeFromTheFileOrTheDeviceNeverCarryAPathHostOrShareName() {
        val privateValues = listOf(
            "smb://nas.local/Movies/holiday.mp4",
            "/storage/emulated/0/DCIM/holiday.mp4",
            """\\nas\Movies\holiday.mp4""",
            "content://me.zhanghai.android.files.fileprovider/nfs/nas.local/export/a.mkv",
            "nas.local/Movies",
            "video/../../etc",
            "holiday.mp4"
        )
        for (value in privateValues) {
            videoFormat(value, value, value)
            log.onAudioInputFormatChanged(
                eventTime, Format.Builder().setSampleMimeType(value).setCodecs(value).build(), null
            )
            decoder(value)
            decoder("$value/x")
        }
        log.onPlayerError(eventTime, PlaybackException(privateValues[0], null, 123_456))
        assertTrue(lines.toString(), lines.isNotEmpty())
        for (line in lines) {
            for (secret in listOf("nas", "Movies", "holiday", "storage", "export", "etc", "://")) {
                assertFalse("$line contains $secret", line.contains(secret))
            }
        }
        assertTrue(events[0], events[0].contains("mime=- codecs=- container=-"))
    }

    @Test
    fun safeValuesPassAndOthersAreReplaced() {
        assertEquals("video/avc", safeMimeType("video/avc"))
        assertEquals(
            "application/vnd.apple.mpegurl",
            safeMimeType("application/vnd.apple.mpegurl")
        )
        assertEquals("-", safeMimeType(null))
        assertEquals("-", safeMimeType("video/mp4/x"))
        assertEquals("avc1.640028,mp4a.40.2", safeCodecs("avc1.640028,mp4a.40.2"))
        assertEquals("-", safeCodecs("a/b"))
        assertEquals("OMX.google.h264.decoder", safeDecoderName("OMX.google.h264.decoder"))
        assertEquals("-", safeDecoderName("""\host\share"""))
        assertEquals("ERROR_CODE_TIMEOUT", safeErrorName("ERROR_CODE_TIMEOUT"))
    }
}
