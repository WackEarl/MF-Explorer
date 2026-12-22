/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.lifecycle.Observer
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import kotlin.random.Random

/**
 * Plays the audio of the audio player, so that it goes on when the activity is closed and the
 * screen is off, and can be steered from the notification, the lock screen and a headset.
 *
 * There is one player and one session. The activity connects to it with a `MediaController`; a
 * controller of another app is only let in if the system trusts it, and none but this app may put
 * files into the queue. See [AudioMediaItems] for what the items are and [AudioDataSourceFactory]
 * for how they are read.
 *
 * What the service does about a file that cannot be played is decided by [AudioErrorPolicy]: it
 * retries a broken connection from the last position, skips a broken file, and pauses with a
 * message after a few failures in a row. Positions of long files are remembered by
 * [AudioPositionKeeper]. A queue that has ended, or a pause that lasts, stops the service after
 * [IDLE_STOP_MILLIS], which also removes the notification.
 */
@OptIn(UnstableApi::class)
class AudioPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var player: ExoPlayer? = null
    private var debugLog: AudioPlayerDebugLog? = null
    private val handler = Handler(Looper.getMainLooper())

    private val keeper = AudioPositionKeeper {
        if (Settings.PLAYBACK_REMEMBER_POSITION.valueCompat) {
            PlaybackPositionStore.getInstance(this)
        } else {
            null
        }
    }
    private var errorHandler: AudioErrorHandler? = null
    private var skippingAfterError = false
    private var applyingShuffleOrder = false

    private val headphonesObserver = Observer<Boolean> {
        player?.setHandleAudioBecomingNoisy(it)
    }
    private val idleStop = Runnable { stopForIdle() }

    override fun onCreate() {
        super.onCreate()

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(
                    AudioDataSourceFactory(this),
                    // A constant bitrate lets the player seek in an MP3 without an index, which a
                    // file over the network could not do any other way.
                    DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true)
                )
            )
            .setLoadControl(createLoadControl())
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            .setHandleAudioBecomingNoisy(Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.valueCompat)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        this.player = player
        errorHandler = AudioErrorHandler(ErrorHost(player), onAction = { debugLog?.onErrorAction(it) })
        debugLog = AudioPlayerDebugLog().also { player.addAnalyticsListener(it) }
        player.addListener(PlayerListener())
        Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.observeForever(headphonesObserver)

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider.Builder(this)
                .setChannelName(R.string.audio_player_notification_channel)
                .build()
        )
        session = MediaSession.Builder(this, AudioMetadataPlayer(player))
            .setCallback(SessionCallback())
            .setSessionActivity(createSessionActivity())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** The session, for the tests: it joins [getSessions] only when a controller connects. */
    internal val currentSession: MediaSession? get() = session

    /** The player behind the session, for the tests: the session shows its wrapper. */
    internal val currentPlayer: ExoPlayer? get() = player

    // The default of onTaskRemoved keeps the service while something plays, and stops it if not.

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.removeObserver(headphonesObserver)
        AudioSessionState.setActive(false)
        player?.let { savePosition(it) }
        debugLog?.onReleased()
        session?.run {
            release()
        }
        session = null
        player?.release()
        player = null
        super.onDestroy()
    }

    private fun createSessionActivity(): PendingIntent =
        PendingIntent.getActivity(
            this,
            0,
            Intent(this, AudioPlayerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun savePosition(player: ExoPlayer, ended: Boolean = false) {
        keeper.save(player.currentPosition, player.duration, ended)
    }

    private fun tell(message: AudioMessage) {
        Toast.makeText(this, message.textRes(), Toast.LENGTH_LONG).show()
    }

    /** Stops the service after a queue that ended or a long pause, and takes the queue away. */
    private fun stopForIdle() {
        val player = player ?: return
        if (player.isPlaying || player.playWhenReady && player.playbackState == Player.STATE_BUFFERING) {
            return
        }
        AudioSessionState.setActive(false)
        player.stop()
        player.clearMediaItems()
        pauseAllPlayersAndStopSelf()
    }

    private fun scheduleIdleStop() {
        handler.removeCallbacks(idleStop)
        handler.postDelayed(idleStop, IDLE_STOP_MILLIS)
    }

    /**
     * Shuffled playback starts with the file that plays now and goes on in random order, which is
     * not what the player's own shuffle does: that one may put any file next to the first.
     */
    private fun applyShuffleOrder(player: ExoPlayer) {
        if (!player.shuffleModeEnabled || player.mediaItemCount == 0) {
            return
        }
        applyingShuffleOrder = true
        try {
            val order = AudioShuffle.order(
                player.mediaItemCount, player.currentMediaItemIndex, Random.Default
            )
            player.setShuffleOrder(DefaultShuffleOrder(order, Random.Default.nextLong()))
        } finally {
            applyingShuffleOrder = false
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if (events.containsAny(
                    Player.EVENT_TIMELINE_CHANGED, Player.EVENT_PLAYBACK_STATE_CHANGED
                )
            ) {
                AudioSessionState.setActive(player.mediaItemCount > 0)
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val player = player ?: return
            if (isPlaying) {
                errorHandler?.onPlaying()
                keeper.onPlaying()
                handler.removeCallbacks(idleStop)
            } else {
                savePosition(player)
                if (player.playbackState != Player.STATE_BUFFERING || !player.playWhenReady) {
                    scheduleIdleStop()
                }
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            // A pause that never began to play (the first file failed and the player paused) is
            // as idle as one after playing: the service must not wait for ever for the user.
            if (playWhenReady) {
                handler.removeCallbacks(idleStop)
            } else {
                scheduleIdleStop()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            val player = player ?: return
            if (playbackState == Player.STATE_ENDED) {
                keeper.onFinished()
                scheduleIdleStop()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val player = player ?: return
            player.setWakeMode(AudioMediaItems.wakeModeFor(mediaItem))
            keeper.onItemStarted(mediaItem?.localConfiguration?.uri)
            if (skippingAfterError) {
                skippingAfterError = false
            } else if (reason != Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                // The user chose another file, or a new queue came: what failed before is
                // not what the player has to count any more.
                errorHandler?.reset()
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                applyShuffleOrder(player)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            val player = player ?: return
            when (reason) {
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION -> keeper.onFinished()
                Player.DISCONTINUITY_REASON_SEEK -> {
                    if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                        // A seek by the user decides the position, a saved one no longer applies.
                        keeper.onUserSeek()
                    } else {
                        // The file that was left keeps where it was left.
                        keeper.save(oldPosition.positionMs, lastDurationMs)
                    }
                }
            }
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            val player = player ?: return
            if (player.duration != C.TIME_UNSET) {
                lastDurationMs = player.duration
            }
            keeper.positionToApply(player.duration)?.let { player.seekTo(it) }
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            val player = player ?: return
            if (!applyingShuffleOrder) {
                applyShuffleOrder(player)
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            error.logFailure(FAILURE_LOG_TAG, "Failure in playing audio")
            errorHandler?.onPlayerError(error)
        }
    }

    private var lastDurationMs = C.TIME_UNSET

    private inner class ErrorHost(private val player: ExoPlayer) : AudioErrorHost {
        override val currentPositionMs: Long get() = player.currentPosition
        override val hasNext: Boolean get() = player.hasNextMediaItem()

        override fun retryCurrent(positionMs: Long) {
            player.seekTo(player.currentMediaItemIndex, positionMs)
            player.prepare()
        }

        override fun skipToNext() {
            skippingAfterError = true
            player.seekToNextMediaItem()
            player.prepare()
            player.play()
        }

        override fun pause() {
            player.pause()
        }

        override fun tell(message: AudioMessage) = this@AudioPlaybackService.tell(message)

        override fun postDelayed(delayMs: Long, action: Runnable) {
            handler.postAtTime(action, RETRY_TOKEN, SystemClock.uptimeMillis() + delayMs)
        }

        override fun cancelPosted() {
            handler.removeCallbacksAndMessages(RETRY_TOKEN)
        }
    }

    private inner class SessionCallback : MediaSession.Callback {
        override fun onConnect(
            session: MediaSession,
            controller: MediaSession.ControllerInfo
        ): MediaSession.ConnectionResult =
            if (controller.isTrusted) {
                MediaSession.ConnectionResult.accept(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS,
                    MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS
                )
            } else {
                MediaSession.ConnectionResult.reject()
            }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>
        ): ListenableFuture<MutableList<MediaItem>> {
            // Only the activity of this app puts files into the queue: it has decided whether the
            // file may be played. Any other trusted controller may only steer.
            if (controller.packageName != packageName) {
                return Futures.immediateFailedFuture(
                    SecurityException("Only this app adds files to the queue")
                )
            }
            return Futures.immediateFuture(
                mediaItems.map { item ->
                    item.buildUpon().setUri(Uri.parse(item.mediaId)).build()
                }.toMutableList()
            )
        }

        // Another start of the service after the app was killed, for example by a button of a
        // headset, is not served: the queue lives in the player and is gone with the process.
        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            isForPlayback: Boolean
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> =
            Futures.immediateFailedFuture(UnsupportedOperationException("Nothing to resume"))
    }

    companion object {
        private const val FAILURE_LOG_TAG = "AudioPlaybackService"
        private val RETRY_TOKEN = Any()

        /** How long a pause or a finished queue keeps the service and its notification. */
        const val IDLE_STOP_MILLIS = 15 * 60 * 1000L

        // 30 to 60 seconds ahead, but never more than 16 MB: a minute of a hi-res WAV is 70 MB.
        const val MIN_BUFFER_MS = 30_000
        const val MAX_BUFFER_MS = 60_000
        const val BUFFER_FOR_PLAYBACK_MS = 2_500
        const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 5_000
        const val TARGET_BUFFER_BYTES = 16 * 1024 * 1024

        internal fun createLoadControl(): DefaultLoadControl =
            DefaultLoadControl.Builder()
                .setBufferDurationsMs(
                    MIN_BUFFER_MS,
                    MAX_BUFFER_MS,
                    BUFFER_FOR_PLAYBACK_MS,
                    BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS
                )
                .setTargetBufferBytes(TARGET_BUFFER_BYTES)
                .setPrioritizeTimeOverSizeThresholds(false)
                .build()
    }
}
