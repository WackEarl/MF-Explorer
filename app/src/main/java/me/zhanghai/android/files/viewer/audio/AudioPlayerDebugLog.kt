/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.viewer.media.safeCodecs
import me.zhanghai.android.files.viewer.media.safeErrorName
import me.zhanghai.android.files.viewer.media.safeMimeType
import me.zhanghai.android.files.viewer.video.VideoErrorKind
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes what the audio player does to the debug log, while the debug log is on: the media type
 * and codec of a track, buffering stalls with their duration, the error codes of the player and
 * what the player did about them (try again, skip, pause).
 *
 * Like all lines of the debug log these never contain a path, file name, host or share name. They
 * contain no title, artist or album either: the tags of a file tell as much about a person as the
 * name of the file. Values that come from the file are written only if they look like a media
 * type, a codec string or an error name, see the helpers in `MediaDebugLog`.
 */
@OptIn(UnstableApi::class)
internal class AudioPlayerDebugLog(
    private val enabled: () -> Boolean = { DebugLog.isEnabled },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val sink: (String) -> Unit = DebugLog::write
) : AnalyticsListener {
    private var state = Player.STATE_IDLE
    private var wasReady = false
    private var stallStartedAt = -1L

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: DecoderReuseEvaluation?
    ) {
        write(
            "audio format mime=${safeMimeType(format.sampleMimeType)}" +
                " codecs=${safeCodecs(format.codecs)}" +
                " container=${safeMimeType(format.containerMimeType)}"
        )
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        val previous = this.state
        this.state = state
        if (state == previous) {
            return
        }
        if (state == Player.STATE_BUFFERING) {
            // The buffering before the first ready is the start, not a stall.
            if (wasReady && stallStartedAt < 0) {
                stallStartedAt = clock()
            }
            return
        }
        if (state == Player.STATE_READY) {
            wasReady = true
        }
        endStall(if (state == Player.STATE_READY) "ready" else "other")
    }

    override fun onPlayerError(
        eventTime: AnalyticsListener.EventTime,
        error: PlaybackException
    ) {
        endStall("error")
        write(
            "audio error code=${error.errorCode} name=${safeErrorName(error.errorCodeName)}" +
                " kind=${VideoErrorKind.fromErrorCode(error.errorCode).name.lowercase(Locale.US)}"
        )
    }

    /** What the player did about an error: `retry`, `skip` or `pause`. */
    fun onErrorAction(action: AudioErrorAction) {
        write(
            "audio action=" + when (action) {
                is AudioErrorAction.Retry -> "retry delayMs=${action.delayMs}"
                AudioErrorAction.SkipToNext -> "skip"
                is AudioErrorAction.Pause -> "pause reason=${action.reason.name.lowercase(Locale.US)}"
            }
        )
    }

    /** The player is released. Ends a stall that is still going. */
    fun onReleased() {
        endStall("released")
    }

    private fun endStall(end: String) {
        if (stallStartedAt >= 0) {
            write("audio buffering ms=${clock() - stallStartedAt} end=$end")
            stallStartedAt = -1L
        }
    }

    private fun write(line: String) {
        if (!enabled()) {
            return
        }
        val timestamp =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(wallClock()))
        sink("$timestamp $line")
    }
}
