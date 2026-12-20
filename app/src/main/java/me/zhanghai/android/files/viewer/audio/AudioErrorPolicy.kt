/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.PlaybackException
import me.zhanghai.android.files.viewer.video.VideoErrorKind

/** What the player does after a file failed. */
sealed interface AudioErrorAction {
    /** Try the same file again, from the position where it broke off, after [delayMs]. */
    data class Retry(val delayMs: Long) : AudioErrorAction

    /** Give up on this file and go on with the next one. */
    data object SkipToNext : AudioErrorAction

    /** Stop for now and tell the user why. */
    data class Pause(val reason: AudioPauseReason) : AudioErrorAction
}

enum class AudioPauseReason {
    /** The connection did not come back after the retries. */
    CONNECTION_LOST,

    /** Several files in a row failed, so the next ones will probably fail too. */
    TOO_MANY_FAILURES,

    /** The file that failed was the last one. */
    END_OF_QUEUE
}

/**
 * Decides what happens when a file cannot be played. Knows nothing of the player, so that it can
 * be tested on its own.
 *
 * - A broken connection (the network, a server that stops answering) is tried again from the last
 *   position, up to [maxRetries] times, [retryDelayMs] apart. If it does not come back, the player
 *   pauses with a message: it does not skip silently to a file that will fail the same way.
 * - Any other failure (the file is gone, damaged or not supported, no permission) skips to the
 *   next file. After [maxFailuresInRow] files in a row the player pauses instead, whatever the
 *   repeat mode is. Without that, a folder of files that cannot be played would be tried over and
 *   over for ever with "repeat all", and so would one broken file with "repeat one".
 * - A file that plays again starts the counting anew.
 */
class AudioErrorPolicy(
    private val maxRetries: Int = MAX_RETRIES,
    private val retryDelayMs: Long = RETRY_DELAY_MS,
    private val maxFailuresInRow: Int = MAX_FAILURES_IN_ROW
) {
    private var retries = 0
    private var failuresInRow = 0

    fun onError(kind: VideoErrorKind, hasNext: Boolean): AudioErrorAction =
        if (kind == VideoErrorKind.READ_FAILED) onConnectionError() else onFileError(hasNext)

    private fun onConnectionError(): AudioErrorAction =
        if (retries < maxRetries) {
            retries++
            AudioErrorAction.Retry(retryDelayMs)
        } else {
            retries = 0
            AudioErrorAction.Pause(AudioPauseReason.CONNECTION_LOST)
        }

    private fun onFileError(hasNext: Boolean): AudioErrorAction {
        retries = 0
        failuresInRow++
        return when {
            failuresInRow >= maxFailuresInRow -> {
                failuresInRow = 0
                AudioErrorAction.Pause(AudioPauseReason.TOO_MANY_FAILURES)
            }
            hasNext -> AudioErrorAction.SkipToNext
            else -> AudioErrorAction.Pause(AudioPauseReason.END_OF_QUEUE)
        }
    }

    /** A file plays: the retries and the failures in a row start from zero. */
    fun onPlaying() {
        retries = 0
        failuresInRow = 0
    }

    /** A new queue starts. */
    fun reset() = onPlaying()

    companion object {
        const val MAX_RETRIES = 3
        const val RETRY_DELAY_MS = 2_000L
        const val MAX_FAILURES_IN_ROW = 3
    }
}

/** What the user is told, in words of the player, never the raw message of an exception. */
enum class AudioMessage {
    CONNECTION_LOST,
    TOO_MANY_FAILURES,
    NOT_FOUND,
    NO_PERMISSION,
    READ_FAILED,
    DAMAGED,
    UNSUPPORTED,
    DECODER,
    OTHER;

    companion object {
        fun of(kind: VideoErrorKind): AudioMessage =
            when (kind) {
                VideoErrorKind.NOT_FOUND -> NOT_FOUND
                VideoErrorKind.NO_PERMISSION -> NO_PERMISSION
                VideoErrorKind.READ_FAILED -> READ_FAILED
                VideoErrorKind.DAMAGED -> DAMAGED
                VideoErrorKind.UNSUPPORTED -> UNSUPPORTED
                VideoErrorKind.DECODER -> DECODER
                VideoErrorKind.OTHER -> OTHER
            }

        fun of(reason: AudioPauseReason, kind: VideoErrorKind): AudioMessage =
            when (reason) {
                AudioPauseReason.CONNECTION_LOST -> CONNECTION_LOST
                AudioPauseReason.TOO_MANY_FAILURES -> TOO_MANY_FAILURES
                AudioPauseReason.END_OF_QUEUE -> of(kind)
            }
    }
}

/** What [AudioErrorHandler] needs from the player and the service around it. */
interface AudioErrorHost {
    val currentPositionMs: Long
    val hasNext: Boolean

    /** Prepares the current file again at [positionMs]. */
    fun retryCurrent(positionMs: Long)

    fun skipToNext()
    fun pause()
    fun tell(message: AudioMessage)
    fun postDelayed(delayMs: Long, action: Runnable)
    fun cancelPosted()
}

/** Carries out what [AudioErrorPolicy] decides. */
class AudioErrorHandler(
    private val host: AudioErrorHost,
    private val policy: AudioErrorPolicy = AudioErrorPolicy(),
    private val onAction: (AudioErrorAction) -> Unit = {}
) {
    fun onPlayerError(error: PlaybackException) {
        val kind = VideoErrorKind.fromErrorCode(error.errorCode)
        val action = policy.onError(kind, host.hasNext)
        onAction(action)
        when (action) {
            is AudioErrorAction.Retry -> {
                val position = host.currentPositionMs
                host.cancelPosted()
                host.postDelayed(action.delayMs) { host.retryCurrent(position) }
            }
            AudioErrorAction.SkipToNext -> {
                host.tell(AudioMessage.of(kind))
                host.skipToNext()
            }
            is AudioErrorAction.Pause -> {
                host.tell(AudioMessage.of(action.reason, kind))
                host.pause()
            }
        }
    }

    fun onPlaying() = policy.onPlaying()

    /** A new queue, or the user chose another file: nothing of the old failures counts. */
    fun reset() {
        host.cancelPosted()
        policy.reset()
    }
}
