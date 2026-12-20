/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.PlaybackException
import me.zhanghai.android.files.viewer.video.VideoErrorKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioErrorPolicyTest {
    private val policy = AudioErrorPolicy()

    @Test
    fun lostConnectionIsRetriedThreeTimesThenPaused() {
        repeat(3) {
            assertEquals(
                AudioErrorAction.Retry(2_000L), policy.onError(VideoErrorKind.READ_FAILED, true)
            )
        }
        assertEquals(
            AudioErrorAction.Pause(AudioPauseReason.CONNECTION_LOST),
            policy.onError(VideoErrorKind.READ_FAILED, true)
        )
    }

    @Test
    fun retriesStartAnewAfterTheFileHasPlayed() {
        repeat(3) { policy.onError(VideoErrorKind.READ_FAILED, true) }
        policy.onPlaying()
        assertEquals(
            AudioErrorAction.Retry(2_000L), policy.onError(VideoErrorKind.READ_FAILED, true)
        )
    }

    @Test
    fun brokenFilesAreSkippedAndTheThirdInARowPauses() {
        assertEquals(AudioErrorAction.SkipToNext, policy.onError(VideoErrorKind.DAMAGED, true))
        assertEquals(AudioErrorAction.SkipToNext, policy.onError(VideoErrorKind.NOT_FOUND, true))
        assertEquals(
            AudioErrorAction.Pause(AudioPauseReason.TOO_MANY_FAILURES),
            policy.onError(VideoErrorKind.UNSUPPORTED, true)
        )
    }

    @Test
    fun aFileThatPlaysEndsTheStreakOfFailures() {
        policy.onError(VideoErrorKind.DAMAGED, true)
        policy.onError(VideoErrorKind.DAMAGED, true)
        policy.onPlaying()
        assertEquals(AudioErrorAction.SkipToNext, policy.onError(VideoErrorKind.DAMAGED, true))
    }

    @Test
    fun lastFileFailingPausesInsteadOfSkipping() {
        assertEquals(
            AudioErrorAction.Pause(AudioPauseReason.END_OF_QUEUE),
            policy.onError(VideoErrorKind.DAMAGED, hasNext = false)
        )
    }

    @Test
    fun fileThatFailsWithRepeatOneStopsAfterThreeFailures() {
        // With repeat one "has next" is true for ever; the streak is what ends it.
        var pauses = 0
        repeat(3) {
            if (policy.onError(VideoErrorKind.DAMAGED, true) is AudioErrorAction.Pause) pauses++
        }
        assertEquals(1, pauses)
    }

    private class FakeHost : AudioErrorHost {
        override var currentPositionMs = 0L
        override var hasNext = true
        val calls = mutableListOf<String>()
        val messages = mutableListOf<AudioMessage>()
        val posted = mutableListOf<Pair<Long, Runnable>>()

        override fun retryCurrent(positionMs: Long) {
            calls += "retry@$positionMs"
        }

        override fun skipToNext() {
            calls += "skip"
        }

        override fun pause() {
            calls += "pause"
        }

        override fun tell(message: AudioMessage) {
            messages += message
        }

        override fun postDelayed(delayMs: Long, action: Runnable) {
            posted += delayMs to action
        }

        override fun cancelPosted() {
            posted.clear()
            calls += "cancel"
        }
    }

    private fun error(code: Int) = PlaybackException("x", null, code)

    @Test
    fun handlerRetriesFromTheLastPositionAfterTheDelay() {
        val host = FakeHost().apply { currentPositionMs = 123_000L }
        val actions = mutableListOf<AudioErrorAction>()
        val handler = AudioErrorHandler(host, AudioErrorPolicy(), actions::add)

        handler.onPlayerError(error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))

        assertEquals(listOf<AudioErrorAction>(AudioErrorAction.Retry(2_000L)), actions)
        assertEquals(1, host.posted.size)
        assertEquals(2_000L, host.posted[0].first)
        // Nothing happens before the delay is over, and then the file is prepared again.
        assertTrue(host.calls.none { it.startsWith("retry") })
        host.posted[0].second.run()
        assertTrue(host.calls.contains("retry@123000"))
    }

    @Test
    fun handlerSkipsABrokenFileAndTellsTheUser() {
        val host = FakeHost()
        val handler = AudioErrorHandler(host)

        handler.onPlayerError(error(PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED))

        assertEquals(listOf(AudioMessage.DAMAGED), host.messages)
        assertEquals(listOf("skip"), host.calls)
    }

    @Test
    fun handlerPausesWhenTheConnectionDoesNotComeBack() {
        val host = FakeHost()
        val handler = AudioErrorHandler(host)

        repeat(4) { handler.onPlayerError(error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED)) }

        assertEquals(listOf(AudioMessage.CONNECTION_LOST), host.messages)
        assertEquals("pause", host.calls.last())
    }

    @Test
    fun handlerPausesAfterThreeBrokenFilesAndOnTheLastFile() {
        val host = FakeHost()
        val handler = AudioErrorHandler(host)
        val broken = error(PlaybackException.ERROR_CODE_DECODING_FAILED)

        handler.onPlayerError(broken)
        handler.onPlayerError(broken)
        handler.onPlayerError(broken)
        assertEquals(listOf("skip", "skip", "pause"), host.calls)
        assertEquals(AudioMessage.TOO_MANY_FAILURES, host.messages.last())

        val last = FakeHost().apply { hasNext = false }
        AudioErrorHandler(last).onPlayerError(broken)
        assertEquals(listOf("pause"), last.calls)
        assertEquals(listOf(AudioMessage.DECODER), last.messages)
    }

    @Test
    fun resetForgetsPostedRetriesAndFailures() {
        val host = FakeHost()
        val handler = AudioErrorHandler(host)
        handler.onPlayerError(error(PlaybackException.ERROR_CODE_IO_UNSPECIFIED))
        handler.reset()
        assertTrue(host.posted.isEmpty())
    }

    @Test
    fun everyMessageHasAText() {
        for (message in AudioMessage.entries) {
            assertTrue(message.name, message.textRes() != 0)
        }
    }
}
