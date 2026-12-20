/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.file.fileProviderPath
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.filelist.isRemotePath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.viewer.media.isMediaUriAllowedFromOtherApp

/** What the intent that started the audio player asks for. */
sealed interface AudioPlayRequest {
    /** Nothing new: show the player, which has a queue already (notification, "Now playing"). */
    data object ShowOnly : AudioPlayRequest

    /** The intent asks for something the player must not do. */
    data object Rejected : AudioPlayRequest

    /** Play [items], starting at [startIndex]. */
    class Play(val items: List<MediaItem>, val startIndex: Int) : AudioPlayRequest

    companion object {
        private const val EXTRA_START_INDEX =
            "me.zhanghai.android.files.viewer.audio.extra.START_INDEX"
        private const val EXTRA_COVER_URI = "me.zhanghai.android.files.viewer.audio.extra.COVER_URI"

        /**
         * Adds the queue to the intent that opens the player: the files, which one to start with,
         * and the cover of the folder if there is one. Everything put here is a framework class,
         * or the chooser would crash.
         */
        fun putExtras(intent: Intent, paths: List<Path>, startIndex: Int, cover: Path?) {
            intent.extraPathList = paths
            intent.putExtra(EXTRA_START_INDEX, startIndex)
            cover?.let { intent.putExtra(EXTRA_COVER_URI, it.fileProviderUri.toString()) }
        }

        /**
         * Reads [intent]. A start through the player's own component, which only this app can
         * start, plays a queue of this app's files. A start through the exported alias comes from
         * another app and plays only the one file it names, and only if [isMediaUriAllowedFromOtherApp]
         * says so.
         */
        fun fromIntent(intent: Intent, startedInternally: Boolean): AudioPlayRequest {
            val data = intent.data
            return when {
                !startedInternally -> fromOtherApp(data)
                data == null -> ShowOnly
                data.scheme != ContentResolver.SCHEME_CONTENT &&
                    data.scheme != ContentResolver.SCHEME_FILE -> Rejected
                else -> fromThisApp(intent, data)
            }
        }

        private fun fromOtherApp(data: Uri?): AudioPlayRequest =
            if (data != null && isMediaUriAllowedFromOtherApp(data)) {
                Play(listOf(AudioMediaItems.create(data, null, null, isNetwork = false)), 0)
            } else {
                Rejected
            }

        private fun fromThisApp(intent: Intent, data: Uri): AudioPlayRequest {
            val cover = intent.getStringExtra(EXTRA_COVER_URI)?.let { Uri.parse(it) }
                ?.takeIf { it.isFileProviderUri }
            val paths = try {
                intent.extraPathList
            } catch (expected: ClassCastException) {
                // A queue that does not read as one is no queue: the file is played alone.
                emptyList()
            }
            val items = paths.map { path ->
                AudioMediaItems.create(
                    path.fileProviderUri, path.fileName?.toString(), cover, path.isRemotePath
                )
            }
            val tapped = items.indexOfFirst { it.mediaId == data.toString() }
            if (tapped == -1) {
                // No queue, or one that does not have the file: play just this file.
                val name = if (data.isFileProviderUri) {
                    data.fileProviderPath.fileName?.toString()
                } else {
                    null
                }
                return Play(
                    listOf(AudioMediaItems.create(data, name, cover, isNetwork = false)), 0
                )
            }
            val start = intent.getIntExtra(EXTRA_START_INDEX, tapped)
            val startsAtTapped = items.getOrNull(start)?.mediaId == data.toString()
            return Play(items, if (startsAtTapped) start else tapped)
        }
    }
}

/** The words the user is told for [this] error of the player. */
@StringRes
fun AudioMessage.textRes(): Int =
    when (this) {
        AudioMessage.CONNECTION_LOST -> R.string.audio_player_error_connection_lost
        AudioMessage.TOO_MANY_FAILURES -> R.string.audio_player_error_too_many_failures
        AudioMessage.NOT_FOUND -> R.string.audio_player_error_not_found
        AudioMessage.NO_PERMISSION -> R.string.audio_player_error_no_permission
        AudioMessage.READ_FAILED -> R.string.audio_player_error_read_failed
        AudioMessage.DAMAGED -> R.string.audio_player_error_damaged
        AudioMessage.UNSUPPORTED -> R.string.audio_player_error_unsupported
        AudioMessage.DECODER -> R.string.audio_player_error_decoder
        AudioMessage.OTHER -> R.string.audio_player_error_other
    }
