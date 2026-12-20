/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.media.MediaCodecList
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.viewer.media.safeCodecs
import me.zhanghai.android.files.viewer.media.safeDecoderName
import me.zhanghai.android.files.viewer.media.safeErrorName
import me.zhanghai.android.files.viewer.media.safeMimeType
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes what the video player does to the debug log, while the debug log is on: the media type
 * and codec of the video and audio tracks, the time from preparing the player to its first
 * rendered frame, buffering stalls with their duration, the video decoder and switches between a
 * hardware and a software decoder, the player's error codes, and how long each seek takes.
 *
 * Like the other lines of the debug log, these never contain a path, file name, host or share
 * name. Nothing of the source is written, and the values that come from the file (MIME types and
 * codec strings) or from the device (decoder names) are written only if they look like such a
 * value, see [safeMimeType], [safeCodecs] and [safeDecoderName].
 */
@OptIn(UnstableApi::class)
internal class VideoPlayerDebugLog(
    private val enabled: () -> Boolean = { DebugLog.isEnabled },
    private val clock: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val sink: (String) -> Unit = DebugLog::write,
    private val isHardwareDecoder: (String) -> Boolean? = ::platformIsHardwareDecoder
) : AnalyticsListener {
    private val startedAt = clock()
    private var firstFrameLogged = false

    private var state = Player.STATE_IDLE
    private var wasReady = false
    private var stallStartedAt = -1L
    private var seekStartedAt = -1L

    private var videoDecoder: String? = null

    override fun onRenderedFirstFrame(
        eventTime: AnalyticsListener.EventTime,
        output: Any,
        renderTimeMs: Long
    ) {
        if (firstFrameLogged) {
            // A seek that stays ready, e.g. within the buffer, is done when its first frame shows.
            if (seekStartedAt >= 0 && state == Player.STATE_READY) {
                endOpenIntervals(clock(), stallEnd = "ready")
            }
            return
        }
        firstFrameLogged = true
        write("video first-frame ms=${clock() - startedAt}")
    }

    override fun onVideoInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
    ) {
        write(formatLine("video", format))
    }

    override fun onAudioInputFormatChanged(
        eventTime: AnalyticsListener.EventTime,
        format: Format,
        decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?
    ) {
        write(formatLine("audio", format))
    }

    // Media3 calls both overloads for one decoder, so only this one is overridden.
    override fun onVideoDecoderInitialized(
        eventTime: AnalyticsListener.EventTime,
        decoderName: String,
        initializedTimestampMs: Long,
        initializationDurationMs: Long
    ) {
        val previous = videoDecoder
        videoDecoder = decoderName
        val kind = decoderKind(decoderName, isHardwareDecoder)
        if (previous == null) {
            write(
                "video decoder name=${safeDecoderName(decoderName)} kind=$kind" +
                    " initMs=$initializationDurationMs"
            )
            return
        }
        if (previous != decoderName) {
            val previousKind = decoderKind(previous, isHardwareDecoder)
            write(
                "video decoder-change from=${safeDecoderName(previous)}" +
                    " fromKind=$previousKind to=${safeDecoderName(decoderName)} toKind=$kind" +
                    " switched=${previousKind != kind && previousKind != "unknown" && kind != "unknown"}" +
                    " initMs=$initializationDurationMs"
            )
        }
    }

    override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
        val now = clock()
        val previousState = this.state
        this.state = state
        if (state == previousState) {
            return
        }
        if (state == Player.STATE_BUFFERING) {
            // The buffering before the first ready is the start, not a stall. Buffering of a
            // seek is part of the seek.
            if (wasReady && seekStartedAt < 0 && stallStartedAt < 0) {
                stallStartedAt = now
            }
            return
        }
        if (previousState == Player.STATE_BUFFERING) {
            endOpenIntervals(
                now, stallEnd = if (state == Player.STATE_READY) "ready" else playbackStateName(state)
            )
        }
        if (state == Player.STATE_READY) {
            wasReady = true
            endOpenIntervals(now, stallEnd = "ready")
        } else if (state == Player.STATE_ENDED) {
            endOpenIntervals(now, stallEnd = "ended")
        }
    }

    override fun onPositionDiscontinuity(
        eventTime: AnalyticsListener.EventTime,
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int
    ) {
        if (reason != Player.DISCONTINUITY_REASON_SEEK) {
            return
        }
        val now = clock()
        // Buffering that a seek interrupts ends here.
        endOpenIntervals(now, stallEnd = "seek", seekEnd = "superseded")
        seekStartedAt = now
    }

    override fun onPlayerError(
        eventTime: AnalyticsListener.EventTime,
        error: PlaybackException
    ) {
        val now = clock()
        endOpenIntervals(now, stallEnd = "error")
        write(
            "video error code=${error.errorCode}" +
                " name=${safeErrorName(error.errorCodeName)}" +
                " kind=${VideoErrorKind.fromErrorCode(error.errorCode).name.lowercase(Locale.US)}"
        )
    }

    /** The player is released. Ends a stall or a seek that is still going. */
    fun onReleased() {
        val now = clock()
        endOpenIntervals(now, stallEnd = "released")
    }

    private fun endOpenIntervals(now: Long, stallEnd: String, seekEnd: String = stallEnd) {
        if (stallStartedAt >= 0) {
            write("video buffering ms=${now - stallStartedAt} end=$stallEnd")
            stallStartedAt = -1L
        }
        if (seekStartedAt >= 0) {
            write("video seek ms=${now - seekStartedAt} end=$seekEnd")
            seekStartedAt = -1L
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

private fun decoderKind(decoderName: String, isHardwareDecoder: (String) -> Boolean?): String =
    when (runCatching { isHardwareDecoder(decoderName) }.getOrNull()) {
        true -> "hardware"
        false -> "software"
        null -> "unknown"
    }

private fun playbackStateName(state: Int): String = when (state) {
    Player.STATE_IDLE -> "idle"
    Player.STATE_ENDED -> "ended"
    else -> "other"
}

/** Whether the decoder of [name] is hardware accelerated, or null if it is not known. */
private fun platformIsHardwareDecoder(name: String): Boolean? =
    MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
        .firstOrNull { it.name.equals(name, ignoreCase = true) }
        ?.isHardwareAccelerated

private fun formatLine(track: String, format: Format): String =
    "video format track=$track" +
        " mime=${safeMimeType(format.sampleMimeType)}" +
        " codecs=${safeCodecs(format.codecs)}" +
        " container=${safeMimeType(format.containerMimeType)}"
