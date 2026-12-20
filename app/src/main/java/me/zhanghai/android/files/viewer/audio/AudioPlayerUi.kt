/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.SeekBar
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.AudioPlayerActivityBinding
import me.zhanghai.android.files.viewer.video.PlaybackSpeeds
import me.zhanghai.android.files.viewer.video.VideoErrorKind
import me.zhanghai.android.files.viewer.video.VideoTime

/**
 * What the screen of the audio player shows of the controller, in three parts so that each one
 * stays small: the title and cover, the position, and the buttons. [AudioPlayerUi] puts them
 * together.
 */
internal class AudioPlayerUi(
    private val context: Context,
    private val binding: AudioPlayerActivityBinding,
    private val controller: () -> MediaController?
) {
    private val handler = Handler(Looper.getMainLooper())
    private val info = AudioPlayerInfo(context, binding)
    private val seekBar = AudioPlayerSeekBar(context, binding, controller)
    private val controls = AudioPlayerControls(context, binding, controller)
    private val ticker = object : Runnable {
        override fun run() {
            seekBar.update()
            if (controller()?.isPlaying == true) {
                handler.postDelayed(this, TICK_MILLIS)
            }
        }
    }

    fun setUp() {
        controls.setUp()
        seekBar.setUp()
    }

    /** Shows the state of the controller, which may be null while it connects. */
    fun update() {
        info.update(controller())
        controls.update()
        seekBar.update()
        handler.removeCallbacks(ticker)
        if (controller()?.isPlaying == true) {
            handler.post(ticker)
        }
    }

    fun stopTicking() {
        handler.removeCallbacks(ticker)
    }

    fun release() {
        stopTicking()
        info.release()
    }

    private companion object {
        const val TICK_MILLIS = 500L
    }
}

/** The title, the cover and the message of an error. */
internal class AudioPlayerInfo(
    private val context: Context,
    private val binding: AudioPlayerActivityBinding
) {
    private val cover = AudioCoverLoader(binding.coverImage)

    fun update(controller: MediaController?) {
        val metadata = controller?.mediaMetadata
        binding.titleText.text = metadata?.title?.toString() ?: context.getString(R.string.audio_player_title)
        val subtitle = listOfNotNull(
            metadata?.artist?.toString()?.takeIf { it.isNotEmpty() },
            metadata?.albumTitle?.toString()?.takeIf { it.isNotEmpty() }
        ).joinToString(SUBTITLE_SEPARATOR)
        binding.subtitleText.text = subtitle
        binding.subtitleText.visibility = if (subtitle.isEmpty()) View.GONE else View.VISIBLE
        cover.show(controller?.currentMediaItem, metadata?.artworkData, metadata?.artworkUri)
        showError(controller?.playerError)
    }

    fun release() {
        cover.release()
    }

    private fun showError(error: PlaybackException?) {
        if (error == null) {
            binding.statusText.visibility = View.GONE
        } else {
            val message = AudioMessage.of(VideoErrorKind.fromErrorCode(error.errorCode))
            binding.statusText.setText(message.textRes())
            binding.statusText.visibility = View.VISIBLE
        }
    }

    private companion object {
        const val SUBTITLE_SEPARATOR = " – "
    }
}

/** The seek bar with the two times, which also lets TalkBack jump by ten seconds. */
internal class AudioPlayerSeekBar(
    private val context: Context,
    private val binding: AudioPlayerActivityBinding,
    private val controller: () -> MediaController?
) {
    private var isDragging = false

    fun setUp() {
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.positionText.text = VideoTime.format(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isDragging = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isDragging = false
                controller()?.seekTo(seekBar.progress.toLong())
                update()
            }
        })
        ViewCompat.addAccessibilityAction(
            binding.seekBar, context.getString(R.string.audio_player_seek_backward_action)
        ) { _, _ -> seekBy(-SEEK_STEP_MILLIS) }
        ViewCompat.addAccessibilityAction(
            binding.seekBar, context.getString(R.string.audio_player_seek_forward_action)
        ) { _, _ -> seekBy(SEEK_STEP_MILLIS) }
        ViewCompat.setAccessibilityDelegate(
            binding.seekBar,
            object : AccessibilityDelegateCompat() {
                override fun onInitializeAccessibilityNodeInfo(
                    host: View,
                    info: AccessibilityNodeInfoCompat
                ) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.contentDescription = context.getString(R.string.audio_player_seek)
                }
            }
        )
    }

    fun update() {
        val controller = controller()
        val duration = controller?.duration?.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val position = (controller?.currentPosition ?: 0L).coerceIn(0L, duration)
        binding.seekBar.max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        binding.seekBar.isEnabled = duration > 0
        if (!isDragging) {
            binding.seekBar.progress = position.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            binding.positionText.text = VideoTime.format(position)
        }
        binding.durationText.text = if (duration > 0) VideoTime.format(duration) else ""
        ViewCompat.setStateDescription(
            binding.seekBar,
            context.getString(
                R.string.audio_player_position_format, VideoTime.format(position),
                VideoTime.format(duration)
            )
        )
    }

    private fun seekBy(deltaMs: Long): Boolean {
        val controller = controller() ?: return false
        val duration = controller.duration
        val target = (controller.currentPosition + deltaMs).coerceAtLeast(0)
        controller.seekTo(if (duration != C.TIME_UNSET) target.coerceAtMost(duration) else target)
        update()
        return true
    }

    private companion object {
        const val SEEK_STEP_MILLIS = 10_000L
    }
}

/** The buttons: play and pause, previous and next, shuffle, repeat and speed. */
internal class AudioPlayerControls(
    private val context: Context,
    private val binding: AudioPlayerActivityBinding,
    private val controller: () -> MediaController?
) {
    fun setUp() {
        binding.playPauseButton.setOnClickListener { togglePlayback() }
        binding.previousButton.setOnClickListener { controller()?.seekToPrevious() }
        binding.nextButton.setOnClickListener { controller()?.seekToNext() }
        binding.shuffleButton.setOnClickListener {
            controller()?.let { it.shuffleModeEnabled = !it.shuffleModeEnabled }
        }
        binding.repeatButton.setOnClickListener {
            controller()?.let { it.repeatMode = nextRepeatMode(it.repeatMode) }
        }
        binding.speedButton.setOnClickListener { showSpeedMenu() }
    }

    fun update() {
        val controller = controller()
        val playing = controller != null && controller.playWhenReady &&
            controller.playbackState != Player.STATE_IDLE &&
            controller.playbackState != Player.STATE_ENDED
        binding.playPauseButton.setImageResource(
            if (playing) R.drawable.pause_icon_control_normal_24dp
            else R.drawable.play_icon_control_normal_24dp
        )
        binding.playPauseButton.contentDescription = context.getString(
            if (playing) R.string.audio_player_pause else R.string.audio_player_play
        )
        updateModes(controller)
        binding.speedButton.text = PlaybackSpeeds.label(
            PlaybackSpeeds.nearest(controller?.playbackParameters?.speed ?: PlaybackSpeeds.NORMAL)
        )
        binding.previousButton.isEnabled = controller != null
        val hasNext = controller?.hasNextMediaItem() == true ||
            (controller != null && controller.repeatMode != Player.REPEAT_MODE_OFF)
        binding.nextButton.isEnabled = hasNext
        binding.nextButton.alpha = if (hasNext) 1f else DIMMED_ALPHA
    }

    private fun updateModes(controller: MediaController?) {
        val shuffle = controller?.shuffleModeEnabled == true
        binding.shuffleButton.alpha = if (shuffle) 1f else DIMMED_ALPHA
        ViewCompat.setStateDescription(
            binding.shuffleButton,
            context.getString(
                if (shuffle) R.string.audio_player_state_on else R.string.audio_player_state_off
            )
        )
        val repeatMode = controller?.repeatMode ?: Player.REPEAT_MODE_OFF
        binding.repeatButton.setImageResource(
            if (repeatMode == Player.REPEAT_MODE_ONE) R.drawable.repeat_one_icon_control_normal_24dp
            else R.drawable.repeat_icon_control_normal_24dp
        )
        binding.repeatButton.alpha = if (repeatMode == Player.REPEAT_MODE_OFF) DIMMED_ALPHA else 1f
        ViewCompat.setStateDescription(
            binding.repeatButton,
            context.getString(
                when (repeatMode) {
                    Player.REPEAT_MODE_ALL -> R.string.audio_player_repeat_all
                    Player.REPEAT_MODE_ONE -> R.string.audio_player_repeat_one
                    else -> R.string.audio_player_repeat_off
                }
            )
        )
    }

    private fun togglePlayback() {
        val controller = controller() ?: return
        if (controller.playbackState == Player.STATE_IDLE) {
            controller.prepare()
        }
        val playing = controller.isPlaying ||
            controller.playWhenReady && controller.playbackState != Player.STATE_IDLE
        if (playing) controller.pause() else controller.play()
    }

    private fun nextRepeatMode(mode: Int): Int =
        when (mode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }

    private fun showSpeedMenu() {
        val controller = controller() ?: return
        val current = PlaybackSpeeds.nearest(controller.playbackParameters.speed)
        val menu = PopupMenu(context, binding.speedButton)
        PlaybackSpeeds.ALL.forEachIndexed { index, value ->
            menu.menu.add(0, index, index, PlaybackSpeeds.label(value)).apply {
                isCheckable = true
                isChecked = value == current
            }
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener {
            controller.setPlaybackSpeed(PlaybackSpeeds.ALL[it.itemId])
            true
        }
        menu.show()
    }

    private companion object {
        const val DIMMED_ALPHA = 0.5f
    }
}
