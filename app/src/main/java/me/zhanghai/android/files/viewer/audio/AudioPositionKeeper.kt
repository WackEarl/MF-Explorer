/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.net.Uri
import androidx.media3.common.C
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore

/**
 * Where the audio player continues a file that was left half way, for a long recording such as an
 * audio book. The store is shared with the video player, its keys are hashes of the file's path,
 * and it keeps a position only for a file of at least five minutes ([PlaybackPositionStore]).
 *
 * A saved position is not applied before the duration of the file is known, because the file at
 * this path may have been replaced by a shorter one. It is dropped as soon as the file plays or
 * the user seeks, because a jump after that would interrupt the sound.
 *
 * [store] is read on every use, so a switch of the setting "Remember position" applies at once. A
 * null store remembers nothing.
 */
class AudioPositionKeeper(private val store: () -> PlaybackPositionStore?) {
    private var key: String? = null
    private var pendingMs = 0L

    /** A file begins to play, from the start or from a jump to it. */
    fun onItemStarted(uri: Uri?) {
        key = uri?.let { PlaybackPositionStore.keyFor(it) }
        pendingMs = key?.let { store()?.get(it) } ?: 0L
    }

    /**
     * The timeline changed. Returns the position to jump to, once, as soon as the duration is
     * known and the saved position is still before its end, or null if there is none.
     */
    fun positionToApply(durationMs: Long): Long? {
        val key = key
        val store = store()
        if (key == null || store == null || durationMs == C.TIME_UNSET) {
            return null
        }
        val position = pendingMs
        pendingMs = 0L
        return position.takeIf { it > 0L && store.validate(key, it, durationMs) }
    }

    /** The file plays, so a jump to a saved position would interrupt it. */
    fun onPlaying() {
        pendingMs = 0L
    }

    /** The user seeks, which beats the saved position. */
    fun onUserSeek() {
        pendingMs = 0L
    }

    /** Saves where the file is, or forgets the position if the file is at its end. */
    fun save(positionMs: Long, durationMs: Long, ended: Boolean = false) {
        val key = key
        val store = store()
        // An unknown duration is negative, so it is left out here too.
        if (key != null && store != null && durationMs > 0L) {
            store.save(key, if (ended) durationMs else positionMs, durationMs)
        }
    }

    /** The file has been played to its end. */
    fun onFinished() {
        key?.let { store()?.remove(it) }
        pendingMs = 0L
    }
}
