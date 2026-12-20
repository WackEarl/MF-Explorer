/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import java.util.concurrent.ExecutionException
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.AudioPlayerActivityBinding
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.showToast

/**
 * The screen of the audio player. It owns no player: the player and the media session live in
 * [AudioPlaybackService], so that playback goes on with the screen off and the app in the
 * background, and this activity is a controller of that session, like the notification is.
 */
class AudioPlayerActivity : AppActivity() {
    private lateinit var binding: AudioPlayerActivityBinding
    private lateinit var ui: AudioPlayerUi
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var request: AudioPlayRequest = AudioPlayRequest.ShowOnly
    private var requestApplied = false

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // Playback works without the notification, so any answer is fine.
        }

    private val playerListener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            ui.update()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        binding = AudioPlayerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.toolbar.setNavigationOnClickListener { finish() }
        requestApplied = savedInstanceState?.getBoolean(STATE_REQUEST_APPLIED, false) ?: false

        ui = AudioPlayerUi(this, binding) { controller }
        ui.setUp()
        readRequest(intent)
        if (!isFinishing) {
            if (savedInstanceState == null && needsNotificationPermission()) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            ui.update()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestApplied = false
        readRequest(intent)
        applyRequestIfConnected()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_REQUEST_APPLIED, requestApplied)
    }

    override fun onStart() {
        super.onStart()
        if (controllerFuture == null) {
            val token = SessionToken(this, ComponentName(this, AudioPlaybackService::class.java))
            val future = MediaController.Builder(this, token).buildAsync()
            controllerFuture = future
            future.addListener({ onControllerReady(future) }, ContextCompat.getMainExecutor(this))
        }
    }

    override fun onStop() {
        super.onStop()
        ui.stopTicking()
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::ui.isInitialized) {
            ui.release()
        }
    }

    /**
     * A start through the player's own component, which only this app can start, may play this
     * app's file provider URIs. A start through the exported alias comes from another app.
     */
    private fun readRequest(intent: Intent) {
        val internal = intent.component?.className == AudioPlayerActivity::class.java.name
        request = AudioPlayRequest.fromIntent(intent, internal)
        if (request == AudioPlayRequest.Rejected) {
            showToast(R.string.audio_player_cannot_open)
            finish()
        }
    }

    private fun onControllerReady(future: ListenableFuture<MediaController>) {
        if (controllerFuture !== future) {
            // The screen went away while it connected.
            MediaController.releaseFuture(future)
            return
        }
        val connected = try {
            future.get()
        } catch (e: ExecutionException) {
            e.logFailure(LOG_TAG, "Failure in connecting to the playback service")
            null
        }
        if (connected == null) {
            showToast(R.string.audio_player_cannot_open)
            finish()
        } else {
            controller = connected
            connected.addListener(playerListener)
            applyRequestIfConnected()
            // With nothing to play and no queue, for example because the notification outlived
            // the queue, there is nothing to show.
            if (connected.mediaItemCount == 0 && request !is AudioPlayRequest.Play) {
                finish()
            }
            ui.update()
        }
    }

    private fun applyRequestIfConnected() {
        val controller = controller
        val request = request
        if (controller != null && request is AudioPlayRequest.Play && !requestApplied) {
            requestApplied = true
            controller.setMediaItems(request.items, request.startIndex, C.TIME_UNSET)
            controller.prepare()
            controller.play()
        }
    }

    private companion object {
        const val STATE_REQUEST_APPLIED = "request_applied"
        const val LOG_TAG = "AudioPlayerActivity"
    }
}

/** Android 13 and later asks before an app may show a notification, the one of the player too. */
private fun Context.needsNotificationPermission(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
        PackageManager.PERMISSION_GRANTED
