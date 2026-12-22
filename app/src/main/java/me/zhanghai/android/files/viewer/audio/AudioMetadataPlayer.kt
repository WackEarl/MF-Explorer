/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer

/**
 * The player that the session shows to its controllers: [player] with the metadata that
 * [AudioMetadataMerge] makes of what it reports.
 *
 * The getter alone is not enough: the session does not ask for the metadata again when it hears
 * that it changed, it takes the one that the event carries, and a [ForwardingPlayer] passes that
 * on as it is. So the listeners that the session adds are wrapped, and the wrapper merges the
 * metadata of the event. Other events, and the player of `onEvents`, which is this player, go
 * through as they are.
 */
class AudioMetadataPlayer(player: ExoPlayer) : ForwardingPlayer(player) {
    private val listeners = mutableMapOf<Player.Listener, Player.Listener>()

    override fun getMediaMetadata(): MediaMetadata =
        AudioMetadataMerge.forDisplay(super.getMediaMetadata())

    override fun addListener(listener: Player.Listener) {
        if (listeners.containsKey(listener)) {
            return
        }
        val wrapper = MergingListener(listener)
        listeners[listener] = wrapper
        super.addListener(wrapper)
    }

    override fun removeListener(listener: Player.Listener) {
        listeners.remove(listener)?.let { super.removeListener(it) }
    }

    private class MergingListener(private val delegate: Player.Listener) :
        Player.Listener by delegate {
        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            delegate.onMediaMetadataChanged(AudioMetadataMerge.forDisplay(mediaMetadata))
        }
    }
}
