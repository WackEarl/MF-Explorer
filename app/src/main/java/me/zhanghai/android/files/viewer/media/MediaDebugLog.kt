/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

/*
 * What the debug log of the video player and of the audio player have in common: values that come
 * from a file or from the device are written only if they look like a media type, a codec string,
 * a decoder name or an error name, so that no path, file name, title, artist or album can get
 * into the log through them.
 */

private val MIME_TYPE = Regex("(?:video|audio|application|image|text)/[A-Za-z0-9][A-Za-z0-9.+-]{0,60}")
private val CODECS = Regex("[A-Za-z0-9][A-Za-z0-9._,-]{0,80}")
private val DECODER_NAME = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,80}")
// A "codec" that ends in a file extension is more likely a file name.
private val FILE_EXTENSION = Regex(
    "(?i)mp4|m4v|mkv|webm|avi|mov|wmv|flv|3gp|3g2|ts|m2ts|mts|mpg|mpeg|vob|ogv|rmvb|" +
        "mp3|m4a|aac|flac|ogg|opus|wav|wma|srt|jpg|png"
)
// MediaCodec names start with OMX. or c2.; anything else is not written.
private val DECODER_PREFIX = Regex("(?i)^(omx|c2)\\.")
private val ERROR_NAME = Regex("[A-Z0-9_]{1,80}")

/** A MIME type such as `video/avc`, or `-` for anything else, e.g. a path. */
internal fun safeMimeType(value: String?): String =
    if (value != null && MIME_TYPE.matches(value)) value else "-"

/** A codec string such as `avc1.640028`, or `-` for anything else. */
internal fun safeCodecs(value: String?): String {
    if (value == null || !CODECS.matches(value) || ".." in value) {
        return "-"
    }
    val looksLikeFileName =
        value.split(',').any { FILE_EXTENSION.matches(it.substringAfterLast('.')) }
    return if (looksLikeFileName) "-" else value
}

/** A decoder name such as `c2.android.avc.decoder`, or `-` for anything else. */
internal fun safeDecoderName(value: String?): String {
    if (value == null || !DECODER_NAME.matches(value) || ".." in value) {
        return "-"
    }
    return if (DECODER_PREFIX.containsMatchIn(value)) value else "-"
}

internal fun safeErrorName(value: String?): String =
    if (value != null && ERROR_NAME.matches(value)) value else "-"
