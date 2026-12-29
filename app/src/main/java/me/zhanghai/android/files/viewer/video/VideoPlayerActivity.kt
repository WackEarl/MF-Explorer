/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Color
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.widget.SeekBar
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.VideoPlayerActivityBinding
import me.zhanghai.android.files.file.fileProviderPath
import me.zhanghai.android.files.provider.nfs.newViewerByteChannel
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.settings.Settings as AppSettings
import me.zhanghai.android.files.ui.ImmersiveSystemUi
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.provider.nfs.client.ClientException
import me.zhanghai.android.files.util.findCauseByClass
import me.zhanghai.android.files.util.getColorByAttr
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.mediumAnimTime
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.toUserMessage
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import me.zhanghai.android.files.viewer.media.PathDataSource
import me.zhanghai.android.files.viewer.media.isMediaUriAllowedFromOtherApp
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Plays a video with AndroidX Media3 (ExoPlayer) and its own controls.
 *
 * The video comes in as the data of an `ACTION_VIEW` intent. A URI of this app's own file provider
 * is read straight from the path it stands for, which works for every storage of the app without
 * the proxy file descriptor that the provider hands to other apps. Any other `content:` or
 * `file:` URI is read through the content resolver.
 *
 * Besides play and pause, seeking and full screen the player has an A-B repeat ([AbRepeat]), a
 * repeat of the whole video, slow motion down to 0.25×, and a pinch zoom with pan
 * ([VideoGestureLayout]). One finger swipes seek and change brightness and volume.
 */
@OptIn(UnstableApi::class)
class VideoPlayerActivity : AppActivity(), VideoGestureLayout.Listener {
    private lateinit var binding: VideoPlayerActivityBinding
    private lateinit var systemUiHelper: ImmersiveSystemUi

    private var player: ExoPlayer? = null
    private var debugLog: VideoPlayerDebugLog? = null
    private val handler = Handler(Looper.getMainLooper())

    private val abRepeat = AbRepeat()
    private var speed = PlaybackSpeeds.NORMAL
    private var loop = false

    // Where to go on when the player is created, after a stop or a restart of the process.
    private var resumePositionMs = 0L
    private var resumePlayWhenReady = true

    private var source: VideoSource? = null
    private var positionStore: PlaybackPositionStore? = null
    private var positionKey: String? = null
    // A position from the store, applied only once the duration is known: the file at this path
    // may have been replaced by a shorter one. 0 when there is none left to apply.
    private var pendingStoredPositionMs = 0L
    private var isFullscreen = false
    private var isSeekBarDragging = false
    private var swipeStartPositionMs = 0L
    private var swipeTargetMs = 0L
    private var swipeStartLevel = 0f
    private var swipeWasPlaying = false

    private val ticker = object : Runnable {
        override fun run() {
            tick()
            if (player?.isPlaying == true) {
                handler.postDelayed(
                    this, if (abRepeat.isActive) AB_TICK_MILLIS else TICK_MILLIS
                )
            }
        }
    }
    private val hideControlsRunnable = Runnable {
        // TalkBack may have started after the hiding was planned.
        if (player?.isPlaying == true && !isSeekBarDragging && !isTouchExplorationOn) {
            systemUiHelper.hide()
        }
    }
    private val hideOverlayRunnable = Runnable { binding.overlayText.visibility = View.GONE }
    private val hideSeekOverlayRunnable = Runnable {
        binding.seekBackwardOverlay.visibility = View.GONE
        binding.seekForwardOverlay.visibility = View.GONE
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = VideoPlayerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // Our app bar will draw the status bar background.
        window.statusBarColor = Color.TRANSPARENT
        ImmersiveSystemUi.applySystemBarInsetsToPadding(binding.appBarLayout)
        ImmersiveSystemUi.applyBottomSystemBarInsetsToPadding(binding.controlsLayout)
        systemUiHelper = ImmersiveSystemUi(this) { visible: Boolean ->
            onSystemUiVisibilityChanged(visible)
        }
        // This will set up window flags.
        systemUiHelper.show()

        // Only a start through the player's own component, which only this app can start, may
        // read a URI of this app's file provider straight from its path.
        val internal = isStartedInternally()
        val source = VideoSource.fromIntent(intent, allowDirectPath = internal)
            ?.takeIf { internal || isVideoUriAllowedFromOtherApp(it.uri) }
        if (source == null) {
            showToast(R.string.video_player_cannot_open)
            finish()
            return
        }
        this.source = source
        title = source.title(this) ?: getString(R.string.video_player_title)

        // With "Remember position" off nothing is read from or written to the store.
        val store = PlaybackPositionStore.getInstance(this)
            .takeIf { AppSettings.PLAYBACK_REMEMBER_POSITION.valueCompat }
        positionStore = store
        val key = PlaybackPositionStore.keyFor(source.uri)
        positionKey = key
        loop = AppSettings.VIDEO_PLAYER_LOOP.valueCompat
        speed = PlaybackSpeeds.nearest(AppSettings.VIDEO_PLAYER_SPEED.valueCompat)
        if (savedInstanceState != null) {
            restoreState(savedInstanceState)
        } else {
            pendingStoredPositionMs = store?.get(key) ?: 0L
        }

        binding.gestureLayout.listener = this
        setUpSeekActions()
        observeSettings()
        binding.playPauseButton.setOnClickListener { togglePlayPause() }
        binding.abButton.setOnClickListener { onAbButton() }
        binding.loopButton.setOnClickListener { setLoop(!loop) }
        binding.speedButton.setOnClickListener { showSpeedMenu() }
        binding.fullscreenButton.setOnClickListener { setFullscreen(!isFullscreen) }
        binding.retryButton.setOnClickListener { retry() }
        binding.errorOpenWithButton.setOnClickListener { openWith() }
        binding.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    binding.positionText.text = VideoTime.format(progress.toLong())
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isSeekBarDragging = true
                handler.removeCallbacks(hideControlsRunnable)
                // Dragging goes to the nearest keyframe, which is much faster on a network.
                player?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isSeekBarDragging = false
                player?.setSeekParameters(SeekParameters.EXACT)
                player?.seekTo(seekBar.progress.toLong())
                scheduleHideControls()
            }
        })
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (isFullscreen) {
                        setFullscreen(false)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            }
        )
        updateControls()
    }

    private fun setUpSeekActions() {
        // TalkBack users cannot double tap a side of the video, so the seeks are also actions.
        ViewCompat.addAccessibilityAction(
            binding.gestureLayout, getString(R.string.video_player_seek_backward_action)
        ) { _, _ ->
            seekBy(-DoubleTapSeek.STEP_MS)
            true
        }
        ViewCompat.addAccessibilityAction(
            binding.gestureLayout, getString(R.string.video_player_seek_forward_action)
        ) { _, _ ->
            seekBy(DoubleTapSeek.STEP_MS)
            true
        }
    }

    private fun observeSettings() {
        // The loop and the speed are app-wide settings, so a change elsewhere applies here too.
        AppSettings.VIDEO_PLAYER_LOOP.observe(this) { if (it != loop) applyLoop(it) }
        AppSettings.VIDEO_PLAYER_SPEED.observe(this) {
            val value = PlaybackSpeeds.nearest(it)
            if (value != speed) applySpeed(value)
        }
    }

    override fun onStart() {
        super.onStart()

        if (source != null) {
            initializePlayer()
        }
    }

    override fun onPause() {
        super.onPause()

        savePlaybackPosition(positionStore, positionKey, player)
    }

    override fun onStop() {
        super.onStop()

        releasePlayer()
    }

    override fun onDestroy() {
        super.onDestroy()

        handler.removeCallbacksAndMessages(null)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        player?.let {
            resumePositionMs = it.currentPosition
            resumePlayWhenReady = it.playWhenReady
        }
        outState.putLong(STATE_POSITION, resumePositionMs)
        outState.putLong(STATE_PENDING_STORED_POSITION, pendingStoredPositionMs)
        outState.putBoolean(STATE_PLAY_WHEN_READY, resumePlayWhenReady)
        outState.putBoolean(STATE_FULLSCREEN, isFullscreen)
        abRepeat.a?.let { outState.putLong(STATE_AB_A, it) }
        abRepeat.b?.let { outState.putLong(STATE_AB_B, it) }
    }

    /**
     * Whether this player was started through its own component, which only this app can start
     * because it is not exported. A start through the exported alias comes from another app.
     */
    private fun isStartedInternally(): Boolean =
        intent.component?.className == VideoPlayerActivity::class.java.name

    private fun restoreState(state: Bundle) {
        resumePositionMs = state.getLong(STATE_POSITION, 0)
        pendingStoredPositionMs = state.getLong(STATE_PENDING_STORED_POSITION, 0)
        resumePlayWhenReady = state.getBoolean(STATE_PLAY_WHEN_READY, true)
        if (state.getBoolean(STATE_FULLSCREEN, false)) {
            setFullscreen(true)
        }
        abRepeat.restore(
            if (state.containsKey(STATE_AB_A)) state.getLong(STATE_AB_A) else null,
            if (state.containsKey(STATE_AB_B)) state.getLong(STATE_AB_B) else null
        )
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.video_player, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_open_with -> {
                openWith()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    // Player

    private fun initializePlayer() {
        if (player != null) {
            return
        }
        val source = source ?: return
        binding.errorLayout.visibility = View.GONE
        val player = try {
            ExoPlayer.Builder(this)
                .setMediaSourceFactory(DefaultMediaSourceFactory(source.dataSourceFactory(this)))
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(C.USAGE_MEDIA)
                        .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                        .build(),
                    /* handleAudioFocus = */ true
                )
                .setHandleAudioBecomingNoisy(true)
                .build()
        } catch (e: RuntimeException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in initializePlayer")
            showError(R.string.video_player_error_other)
            return
        }
        this.player = player
        player.addListener(PlayerListener())
        debugLog = VideoPlayerDebugLog().also { player.addAnalyticsListener(it) }
        player.setSeekParameters(SeekParameters.EXACT)
        player.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        player.setPlaybackSpeed(speed)
        binding.playerView.player = player
        try {
            player.setMediaItem(source.mediaItem(), resumePositionMs)
        } catch (e: RuntimeException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in initializePlayer")
            releasePlayer()
            showError(R.string.video_player_error_other)
            return
        }
        player.playWhenReady = resumePlayWhenReady
        player.prepare()
        updateControls()
    }

    private fun releasePlayer() {
        val player = player ?: return
        savePlaybackPosition(positionStore, positionKey, player)
        // Come back where the video was left, and paused: the user did not ask to hear it again.
        resumePositionMs = player.currentPosition
        resumePlayWhenReady = false
        handler.removeCallbacks(ticker)
        debugLog?.onReleased()
        debugLog = null
        binding.playerView.player = null
        this.player = null
        player.release()
        binding.playerView.keepScreenOn = false
        updateControls()
    }

    private fun retry() {
        releasePlayer()
        resumePlayWhenReady = true
        initializePlayer()
    }

    private inner class PlayerListener : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_ENDED) {
                // A B at the very end is never reached by the position.
                abRepeat.seekTarget(player?.currentPosition ?: 0, ended = true)?.let {
                    player?.seekTo(it)
                    player?.play()
                    return
                }
                savePlaybackPosition(positionStore, positionKey, player, ended = true)
            }
            if (playbackState == Player.STATE_READY) {
                val duration = player?.duration ?: C.TIME_UNSET
                if (duration != C.TIME_UNSET && abRepeat.dropIfBeyond(duration)) {
                    updateAbButton()
                }
            }
            updateControls()
        }

        // The timeline brings the duration, before the player is ready and renders anything.
        override fun onTimelineChanged(timeline: Timeline, @Player.TimelineChangeReason reason: Int) {
            if (applyStoredPosition(positionStore, positionKey, player, pendingStoredPositionMs)) {
                pendingStoredPositionMs = 0L
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // The screen stays on while the video plays, and may turn off when it pauses or ends.
            binding.playerView.keepScreenOn = isPlaying
            handler.removeCallbacks(ticker)
            if (isPlaying) {
                // Once the video plays, a late jump to the stored position would interrupt it.
                pendingStoredPositionMs = 0L
                handler.post(ticker)
                scheduleHideControls()
            } else {
                savePlaybackPosition(positionStore, positionKey, player)
                handler.removeCallbacks(hideControlsRunnable)
            }
            updateControls()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            @Player.DiscontinuityReason reason: Int
        ) {
            // A loop that wraps around has played the file to its end.
            // A seek by the user decides the position, the stored one no longer applies.
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                pendingStoredPositionMs = 0L
            }
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                positionKey?.let { positionStore?.remove(it) }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            error.logFailure(FAILURE_LOG_TAG, "Failure in playing the video")
            showError(errorMessageOf(error))
        }
    }

    private fun showError(@StringRes messageRes: Int) {
        val cause = player?.playerError
        // The error of an NFS server is told in the words of the server.
        val nfsMessage = cause?.findCauseByClass<ClientException>()?.toUserMessage()
        binding.errorText.text = nfsMessage ?: getString(messageRes)
        binding.errorLayout.visibility = View.VISIBLE
        systemUiHelper.show()
        handler.removeCallbacks(hideControlsRunnable)
    }

    // Controls

    private fun togglePlayPause() {
        val player = player ?: return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(abRepeat.a ?: 0)
            player.play()
        } else if (player.isPlaying) {
            player.pause()
        } else {
            player.play()
        }
        scheduleHideControls()
    }

    private fun onAbButton() {
        val player = player ?: return
        if (!abRepeat.onButton(player.currentPosition)) {
            showOverlayText(getString(R.string.video_player_ab_range_needs_length))
        }
        updateAbButton()
        scheduleHideControls()
    }

    private fun setLoop(loop: Boolean) {
        AppSettings.VIDEO_PLAYER_LOOP.putValue(loop)
        applyLoop(loop)
        scheduleHideControls()
    }

    private fun applyLoop(loop: Boolean) {
        this.loop = loop
        player?.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        updateLoopButton()
    }

    private fun setSpeed(speed: Float) {
        val normalized = PlaybackSpeeds.nearest(speed)
        AppSettings.VIDEO_PLAYER_SPEED.putValue(normalized)
        applySpeed(normalized)
        scheduleHideControls()
    }

    private fun applySpeed(speed: Float) {
        this.speed = speed
        player?.setPlaybackSpeed(speed)
        updateSpeedButton()
    }

    private fun showSpeedMenu() {
        handler.removeCallbacks(hideControlsRunnable)
        val menu = PopupMenu(this, binding.speedButton)
        PlaybackSpeeds.ALL.forEachIndexed { index, value ->
            menu.menu.add(0, index, index, PlaybackSpeeds.label(value)).apply {
                isCheckable = true
                isChecked = value == speed
            }
        }
        menu.menu.setGroupCheckable(0, true, true)
        menu.setOnMenuItemClickListener {
            setSpeed(PlaybackSpeeds.ALL[it.itemId])
            true
        }
        menu.setOnDismissListener { scheduleHideControls() }
        menu.show()
    }

    private fun setFullscreen(fullscreen: Boolean) {
        isFullscreen = fullscreen
        requestedOrientation = if (fullscreen) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        if (fullscreen) {
            systemUiHelper.hide()
        } else {
            systemUiHelper.show()
        }
        binding.fullscreenButton.setImageResource(
            if (fullscreen) {
                R.drawable.fullscreen_exit_icon_white_24dp
            } else {
                R.drawable.fullscreen_icon_white_24dp
            }
        )
        binding.fullscreenButton.contentDescription = getString(
            if (fullscreen) R.string.video_player_exit_fullscreen else R.string.video_player_fullscreen
        )
    }

    private fun onSystemUiVisibilityChanged(visible: Boolean) {
        val duration = mediumAnimTime.toLong()
        binding.appBarLayout.animate()
            .alpha(if (visible) 1f else 0f)
            .translationY(if (visible) 0f else -binding.appBarLayout.bottom.toFloat())
            .setDuration(duration)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()
        binding.controlsLayout.animate()
            .alpha(if (visible) 1f else 0f)
            .translationY(if (visible) 0f else binding.controlsLayout.height.toFloat())
            .setDuration(duration)
            .setInterpolator(FastOutSlowInInterpolator())
            .start()
        // Hidden controls must not take touches that are meant for the video, and must not be
        // reachable for accessibility services while they are invisible.
        setControlsInteractive(binding.controlsLayout, visible)
        setControlsInteractive(binding.appBarLayout, visible)
        if (visible) {
            scheduleHideControls()
        }
    }

    private fun setControlsInteractive(group: View, interactive: Boolean) {
        group.isEnabled = interactive
        group.importantForAccessibility = if (interactive) {
            View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
        } else {
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        if (group is android.view.ViewGroup) {
            for (index in 0 until group.childCount) {
                setControlsInteractive(group.getChildAt(index), interactive)
            }
        }
    }

    private fun scheduleHideControls() {
        handler.removeCallbacks(hideControlsRunnable)
        if (player?.isPlaying == true && !isTouchExplorationOn) {
            handler.postDelayed(hideControlsRunnable, HIDE_CONTROLS_MILLIS)
        }
    }

    private fun updateControls() {
        val player = player
        val playing = player?.isPlaying == true
        binding.playPauseButton.setImageResource(
            if (playing) R.drawable.pause_icon_white_24dp else R.drawable.play_icon_white_24dp
        )
        binding.playPauseButton.contentDescription = getString(
            if (playing) R.string.video_player_pause else R.string.video_player_play
        )
        updateSpeedButton()
        updateLoopButton()
        updateAbButton()
        tick()
    }

    /** The highlight of an active control, from the brand palette of the theme. */
    private val activeColor: Int
        get() = getColorByAttr(R.attr.colorVideoPlayerActive)

    private fun updateSpeedButton() {
        binding.speedButton.text = PlaybackSpeeds.label(speed)
        binding.speedButton.setTextColor(
            if (speed == PlaybackSpeeds.NORMAL) {
                Color.WHITE
            } else {
                activeColor
            }
        )
    }

    private fun updateLoopButton() {
        binding.loopButton.alpha = if (loop) 1f else INACTIVE_ALPHA
        binding.loopButton.setColorFilter(
            if (loop) activeColor else Color.WHITE
        )
        ViewCompat.setStateDescription(
            binding.loopButton,
            getString(if (loop) R.string.video_player_state_on else R.string.video_player_state_off)
        )
    }

    private fun updateAbButton() {
        val button = binding.abButton
        button.text = when (abRepeat.phase) {
            AbRepeat.Phase.OFF -> getString(R.string.video_player_ab_off)
            AbRepeat.Phase.A_SET -> getString(
                R.string.video_player_ab_a_format, VideoTime.format(abRepeat.a!!)
            )
            AbRepeat.Phase.ACTIVE -> getString(
                R.string.video_player_ab_ab_format, VideoTime.format(abRepeat.a!!),
                VideoTime.format(abRepeat.b!!)
            )
        }
        button.setTextColor(
            if (abRepeat.phase == AbRepeat.Phase.OFF) {
                Color.WHITE
            } else {
                activeColor
            }
        )
        ViewCompat.setStateDescription(
            button,
            getString(
                when (abRepeat.phase) {
                    AbRepeat.Phase.OFF -> R.string.video_player_state_off
                    AbRepeat.Phase.A_SET -> R.string.video_player_ab_state_a_set
                    AbRepeat.Phase.ACTIVE -> R.string.video_player_state_on
                }
            )
        )
    }

    /** Moves the seek bar and the texts, and keeps the A-B repeat inside its range. */
    private fun tick() {
        val player = player
        if (player == null) {
            return
        }
        val position = player.currentPosition
        abRepeat.seekTarget(position)?.let {
            player.seekTo(it)
            return
        }
        val duration = player.duration.takeIf { it != C.TIME_UNSET && it >= 0 } ?: 0L
        val max = duration.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (binding.seekBar.max != max) {
            binding.seekBar.max = max
        }
        if (!isSeekBarDragging) {
            binding.seekBar.progress = position.coerceIn(0, binding.seekBar.max.toLong()).toInt()
            binding.positionText.text = VideoTime.format(position)
        }
        binding.seekBar.secondaryProgress =
            player.bufferedPosition.coerceIn(0, binding.seekBar.max.toLong()).toInt()
        binding.durationText.text = VideoTime.format(duration)
    }

    // Gestures

    override fun onTap() {
        systemUiHelper.toggle()
    }

    override fun onDoubleTap() {
        if (binding.gestureLayout.zoom.isZoomed) {
            binding.gestureLayout.resetZoom()
        } else {
            togglePlayPause()
        }
    }

    override fun onSeekStep(zone: DoubleTapZone, stepMs: Long): Long = seekBy(stepMs)

    override fun onSeekBurst(zone: DoubleTapZone, totalMs: Long) {
        if (player != null) {
            showSeekOverlay(zone, totalMs)
        }
    }

    /**
     * Seeks by [deltaMs] and returns how far the position really moved. Nothing is sent to the
     * player when it is already at the start, or at the end, or when the end is unknown.
     */
    private fun seekBy(deltaMs: Long): Long {
        val player = player ?: return 0L
        val position = player.currentPosition
        val target = DoubleTapSeek.targetPosition(position, deltaMs, player.duration)
        if (target != null) {
            player.seekTo(target)
            tick()
        }
        return if (target != null) target - position else 0L
    }

    private fun showSeekOverlay(zone: DoubleTapZone, totalDeltaMs: Long) {
        val seconds = (abs(totalDeltaMs) + MILLIS_PER_SECOND / 2) / MILLIS_PER_SECOND
        val (shown, hidden, formatRes) = if (zone == DoubleTapZone.LEFT) {
            Triple(
                binding.seekBackwardOverlay,
                binding.seekForwardOverlay,
                R.string.video_player_seek_backward_format
            )
        } else {
            Triple(
                binding.seekForwardOverlay,
                binding.seekBackwardOverlay,
                R.string.video_player_seek_forward_format
            )
        }
        hidden.visibility = View.GONE
        shown.text = getString(formatRes, seconds.toInt())
        shown.visibility = View.VISIBLE
        shown.animate().cancel()
        shown.alpha = SEEK_OVERLAY_PULSE_ALPHA
        shown.scaleX = SEEK_OVERLAY_PULSE_SCALE
        shown.scaleY = SEEK_OVERLAY_PULSE_SCALE
        shown.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(SEEK_OVERLAY_PULSE_MILLIS)
            .start()
        handler.removeCallbacks(hideSeekOverlayRunnable)
        handler.postDelayed(hideSeekOverlayRunnable, OVERLAY_MILLIS)
    }

    override fun onSwipeStart(action: SwipeAction) {
        val player = player
        when (action) {
            SwipeAction.SEEK -> {
                swipeStartPositionMs = player?.currentPosition ?: 0
                swipeTargetMs = swipeStartPositionMs
                swipeWasPlaying = player?.isPlaying == true
                player?.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            }
            SwipeAction.BRIGHTNESS -> swipeStartLevel = currentBrightness()
            SwipeAction.VOLUME -> swipeStartLevel = currentVolume()
            SwipeAction.NONE -> {}
        }
    }

    override fun onSwipe(action: SwipeAction, dx: Float, dy: Float) {
        val view = binding.gestureLayout
        when (action) {
            SwipeAction.SEEK -> {
                val duration = player?.duration?.takeIf { it != C.TIME_UNSET } ?: return
                swipeTargetMs = SwipeGesture.seekTarget(
                    swipeStartPositionMs, dx, view.width.toFloat(), duration
                )
                showOverlayText(
                    "${VideoTime.format(swipeTargetMs)} / ${VideoTime.format(duration)}", keep = true
                )
            }
            SwipeAction.BRIGHTNESS -> {
                val level = SwipeGesture.level(swipeStartLevel, dy, view.height.toFloat())
                window.attributes = window.attributes.apply {
                    screenBrightness = level.coerceAtLeast(MIN_BRIGHTNESS)
                }
                showOverlayText(
                    getString(R.string.video_player_brightness_format, (level * 100).roundToInt())
                )
            }
            SwipeAction.VOLUME -> {
                val level = SwipeGesture.level(swipeStartLevel, dy, view.height.toFloat())
                val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                audioManager.setStreamVolume(
                    AudioManager.STREAM_MUSIC, (level * max).roundToInt(), 0
                )
                showOverlayText(
                    getString(R.string.video_player_volume_format, (level * 100).roundToInt())
                )
            }
            SwipeAction.NONE -> {}
        }
    }

    override fun onSwipeEnd(action: SwipeAction, cancelled: Boolean) {
        if (action == SwipeAction.SEEK) {
            player?.setSeekParameters(SeekParameters.EXACT)
            if (!cancelled) {
                player?.seekTo(swipeTargetMs)
            }
            handler.removeCallbacks(hideOverlayRunnable)
            handler.postDelayed(hideOverlayRunnable, OVERLAY_MILLIS)
        }
    }

    override fun onZoomChanged(zoom: VideoZoom) {
        val text = if (zoom.isZoomed) {
            String.format(Locale.ROOT, "%.1f×", zoom.scale)
        } else {
            "1×"
        }
        showOverlayText(text)
    }

    private fun showOverlayText(text: String, keep: Boolean = false) {
        binding.overlayText.text = text
        binding.overlayText.visibility = View.VISIBLE
        handler.removeCallbacks(hideOverlayRunnable)
        if (!keep) {
            handler.postDelayed(hideOverlayRunnable, OVERLAY_MILLIS)
        }
    }

    /** The brightness of this window as `0..1`, or that of the system if the window has none. */
    private fun currentBrightness(): Float {
        val own = window.attributes.screenBrightness
        if (own >= 0) {
            return own
        }
        return try {
            Settings.System.getInt(contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
        } catch (_: Settings.SettingNotFoundException) {
            0.5f
        }
    }

    private fun currentVolume(): Float {
        val audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        return if (max <= 0) 0f else audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) / max.toFloat()
    }

    // Open with

    private fun openWith() {
        val source = source ?: return
        // The external chooser must not offer this player again.
        val chooser = Intent.createChooser(source.viewIntent(), null).putExtra(
            Intent.EXTRA_EXCLUDE_COMPONENTS,
            arrayOf(
                ComponentName(this, VideoPlayerActivity::class.java),
                ComponentName(packageName, EXTERNAL_VIDEO_PLAYER_CLASS_NAME)
            )
        )
        startActivitySafe(chooser)
    }

    companion object {
        private const val STATE_POSITION = "position"
        private const val STATE_PENDING_STORED_POSITION = "pending_stored_position"
        private const val STATE_PLAY_WHEN_READY = "play_when_ready"
        private const val STATE_FULLSCREEN = "fullscreen"
        private const val STATE_AB_A = "ab_a"
        private const val STATE_AB_B = "ab_b"

        private const val TICK_MILLIS = 200L
        private const val AB_TICK_MILLIS = 30L
        private const val HIDE_CONTROLS_MILLIS = 3500L
        private const val OVERLAY_MILLIS = 900L
        private const val MILLIS_PER_SECOND = 1000L
        private const val SEEK_OVERLAY_PULSE_ALPHA = 0.7f
        private const val SEEK_OVERLAY_PULSE_SCALE = 0.92f
        private const val SEEK_OVERLAY_PULSE_MILLIS = 120L
        private const val INACTIVE_ALPHA = 0.55f
        private const val MIN_BRIGHTNESS = 0.01f
        private const val FAILURE_LOG_TAG = "VideoPlayerActivity"
    }
}

/**
 * What the player plays: a URI, and where its bytes come from.
 */
@OptIn(UnstableApi::class)
class VideoSource private constructor(
    internal val uri: Uri,
    private val mimeType: String?,
    /**
     * Tells the path of the video if it is on a storage of this app, which is read without the
     * provider, or null if the video is read through the content resolver. It is called when
     * the video is opened, on the loading thread, because resolving a path of a network storage
     * can connect to the server.
     */
    private val resolvePath: (() -> Path)?
) {
    fun mediaItem(): MediaItem =
        MediaItem.Builder()
            .setUri(uri)
            .apply {
                // A wildcard tells the extractors nothing.
                mimeType?.takeIf { !it.endsWith("/*") }?.let { setMimeType(it) }
            }
            .build()

    fun dataSourceFactory(context: Context): DataSource.Factory =
        resolvePath?.let { resolve ->
            PathDataSource.Factory { resolve().newViewerByteChannel() }
        } ?: DefaultDataSource.Factory(context)

    fun title(context: Context): String? =
        resolvePath?.let { fileProviderDisplayName(uri) } ?: queryDisplayName(context)

    fun viewIntent(): Intent =
        Intent(Intent.ACTION_VIEW)
            // Calling setType() will clear data.
            .setDataAndType(uri, mimeType ?: "video/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

    private fun queryDisplayName(context: Context): String? =
        try {
            context.contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotEmpty() } else null
            }
        } catch (e: RuntimeException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in queryDisplayName")
            null
        }

    companion object {
        private const val FAILURE_LOG_TAG = "VideoSource"

        /**
         * The video of an `ACTION_VIEW` intent, or `null` if the intent has none the player can
         * play. [resolvePath] tells the path of a URI of this app's file provider.
         */
        fun fromIntent(
            intent: Intent,
            allowDirectPath: Boolean = true,
            resolvePath: (Uri) -> Path = { it.fileProviderPath }
        ): VideoSource? {
            val uri = intent.data?.takeIf {
                it.scheme == ContentResolver.SCHEME_CONTENT || it.scheme == ContentResolver.SCHEME_FILE
            } ?: return null
            val direct = uri.isFileProviderUri && allowDirectPath
            return VideoSource(uri, intent.type, if (direct) ({ resolvePath(uri) }) else null)
        }
    }
}

/**
 * Whether the video player may open [uri] for a call from another app, which starts it through
 * its exported alias. Another app must not get this app to play a file that it cannot read
 * itself, using this app's access to all files. It gets no `file:` URI, which has no access check
 * at all, and no URI of this app's own file provider: the caller of such a start cannot be
 * identified reliably, so its grant cannot be checked, and this app reads its own provider
 * without a grant check anyway. A URI of another app's provider is opened through that provider,
 * which checks the grant. A start by this app itself goes through the non-exported component and
 * may play anything this app can read.
 */
internal fun isVideoUriAllowedFromOtherApp(uri: Uri): Boolean = isMediaUriAllowedFromOtherApp(uri)

/**
 * The file name in a URI of this app's file provider, read from the URI itself without resolving
 * the path, which can touch the file system.
 */
internal fun fileProviderDisplayName(uri: Uri): String? {
    val path = uri.path ?: return null
    val address = Uri.parse(Uri.decode(path).removePrefix("/"))
    val name = when (address.scheme) {
        // The path inside an archive or a document tree is carried in the query.
        "archive", "document" -> address.encodedQuery?.substringAfterLast('/')?.let(Uri::decode)
        else -> address.lastPathSegment
    }
    return name?.takeIf { it.isNotEmpty() }
}

private fun savePlaybackPosition(
    store: PlaybackPositionStore?,
    key: String?,
    player: ExoPlayer?,
    ended: Boolean = false
) {
    if (store == null || key == null || player == null) {
        return
    }
    val durationMs = player.duration
    if (durationMs != C.TIME_UNSET && durationMs > 0L) {
        val positionMs = if (ended || player.playbackState == Player.STATE_ENDED) {
            durationMs
        } else {
            player.currentPosition
        }
        store.save(key, positionMs, durationMs)
    }
}

/**
 * Seeks to a stored position once the duration is known, or drops it when the file at this path
 * was replaced by a shorter one. Returns false while the duration is still unknown.
 */
private fun applyStoredPosition(
    store: PlaybackPositionStore?,
    key: String?,
    player: ExoPlayer?,
    positionMs: Long
): Boolean {
    val durationMs = player?.duration ?: C.TIME_UNSET
    if (store == null || key == null || durationMs == C.TIME_UNSET) {
        return false
    }
    if (positionMs > 0L && store.validate(key, positionMs, durationMs)) {
        player?.seekTo(positionMs)
    }
    return true
}

// With touch exploration (TalkBack) on, hidden controls cannot be found again and lose the focus,
// so they stay.
private val Context.isTouchExplorationOn: Boolean
    get() = getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled

@StringRes
private fun errorMessageOf(error: PlaybackException): Int =
    when (VideoErrorKind.fromErrorCode(error.errorCode)) {
        VideoErrorKind.NOT_FOUND -> R.string.video_player_error_not_found
        VideoErrorKind.NO_PERMISSION -> R.string.video_player_error_no_permission
        VideoErrorKind.READ_FAILED -> R.string.video_player_error_read_failed
        VideoErrorKind.DAMAGED -> R.string.video_player_error_damaged
        VideoErrorKind.UNSUPPORTED -> R.string.video_player_error_unsupported
        VideoErrorKind.DECODER -> R.string.video_player_error_decoder
        VideoErrorKind.OTHER -> R.string.video_player_error_other
    }
