/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import androidx.media3.common.PlaybackException

/**
 * What went wrong when the video player could not play a file, in terms the user can act on. The
 * player shows a text for it and the "Open with" action, and never the raw exception, whose
 * message usually carries a path or a host.
 */
enum class VideoErrorKind {
    /** The file does not exist any more. */
    NOT_FOUND,

    /** The app may not read the file. */
    NO_PERMISSION,

    /** The file could not be read, for instance because the connection to the server broke. */
    READ_FAILED,

    /** The file is damaged or ends too early. */
    DAMAGED,

    /** The container or the codec of the file is not supported on this device. */
    UNSUPPORTED,

    /** The decoder failed or ran out of resources. */
    DECODER,

    OTHER;

    companion object {
        fun fromErrorCode(errorCode: Int): VideoErrorKind =
            when (errorCode) {
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> NOT_FOUND
                PlaybackException.ERROR_CODE_IO_NO_PERMISSION -> NO_PERMISSION
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
                PlaybackException.ERROR_CODE_TIMEOUT -> READ_FAILED
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED -> DAMAGED
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES -> UNSUPPORTED
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
                PlaybackException.ERROR_CODE_DECODING_FAILED,
                PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED -> DECODER
                else -> OTHER
            }
    }
}
