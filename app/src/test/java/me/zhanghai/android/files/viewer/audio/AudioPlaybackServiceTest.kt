/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.android.controller.ServiceController
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** The service builds its session and player, and keeps the state of the file list's action. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioPlaybackServiceTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        // Settings needs the providers before it can be touched.
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        AudioSessionState.setActiveNow(false)
    }

    private val services = mutableListOf<ServiceController<AudioPlaybackService>>()

    private fun createService(): ServiceController<AudioPlaybackService> =
        Robolectric.buildService(AudioPlaybackService::class.java).create().also { services += it }

    @After
    fun tearDown() {
        // A test that failed half way must not leave its session behind: ids are unique.
        services.forEach { runCatching { it.destroy() } }
        services.clear()
        AudioSessionState.setActiveNow(false)
    }

    /**
     * Runs the main looper until [condition] holds. The player does part of its work on a thread
     * of its own and posts the result to the main looper, which Robolectric only runs when the
     * test idles it.
     */
    private fun idleUntil(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        looper.idle()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Condition not met on the main looper" }
            Thread.sleep(2)
            looper.idleFor(Duration.ofMillis(10))
        }
    }

    private fun connect(context: Context, session: MediaSession): MediaController {
        val future = MediaController.Builder(context, session.token).buildAsync()
        idleUntil { future.isDone }
        return future.get()
    }

    private fun item(name: String) =
        AudioMediaItems.create(Uri.parse("content://com.example/$name"), "$name.mp3", null, false)

    @Test
    fun serviceBuildsOneSessionWithAMusicPlayer() {
        val controller = createService()
        val service = controller.get()

        val player = service.currentPlayer!!
        assertEquals(C.USAGE_MEDIA, player.audioAttributes.usage)
        assertEquals(C.AUDIO_CONTENT_TYPE_MUSIC, player.audioAttributes.contentType)
    }

    @Test
    fun theSessionShowsItsControllersTheMetadataWrapperNotThePlayer() {
        val service = createService().get()

        assertTrue(service.currentSession!!.player is AudioMetadataPlayer)
        assertFalse(service.currentSession!!.player is ExoPlayer)
        assertTrue(service.currentPlayer is ExoPlayer)
    }

    @Test
    fun aControllerSeesTheFileNameAndFolderCoverWhereTheTagsHaveNone() {
        val service = createService().get()
        val controller = connect(context, service.currentSession!!)
        try {
            // The controller is connected first: what it sees afterwards is what the session
            // took from the change event, not what it asked the player on connecting.
            service.currentPlayer!!.setMediaItems(
                listOf(
                    AudioMediaItems.create(
                        Uri.parse("content://com.example/short-4min.mp3"),
                        "short-4min.mp3",
                        Uri.parse("content://com.example/cover.png"),
                        false
                    )
                )
            )

            idleUntil { controller.mediaMetadata.title != null }

            assertEquals("short-4min", controller.mediaMetadata.title.toString())
            assertEquals(
                Uri.parse("content://com.example/cover.png"), controller.mediaMetadata.artworkUri
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun listActionFollowsTheQueue() {
        val controller = createService()
        val player = controller.get().currentSession!!.player

        player.setMediaItems(listOf(item("a"), item("b")))
        idleUntil { AudioSessionState.isActive }

        player.clearMediaItems()
        idleUntil { !AudioSessionState.isActive }
    }

    @Test
    fun destroyingTheServiceClearsTheActionOfTheList() {
        val controller = createService()
        controller.get().currentSession!!.player.setMediaItems(listOf(item("a")))
        idleUntil { AudioSessionState.isActive }

        controller.destroy()
        idleUntil { !AudioSessionState.isActive }
    }

    @Test
    fun shuffledQueueStartsWithTheCurrentFile() {
        val controller = createService()
        val player = controller.get().currentPlayer!!
        player.setMediaItems((0 until 12).map { item("f$it") }, 5, C.TIME_UNSET)
        shadowOf(Looper.getMainLooper()).idle()

        player.shuffleModeEnabled = true
        shadowOf(Looper.getMainLooper()).idle()

        // The shuffle order puts the current file first, so previous has nothing before it.
        assertEquals(5, player.currentMediaItemIndex)
        assertFalse(player.hasPreviousMediaItem())
        // Every other file is still reachable.
        val seen = mutableSetOf(player.currentMediaItemIndex)
        repeat(11) {
            player.seekToNextMediaItem()
            seen += player.currentMediaItemIndex
        }
        assertEquals((0 until 12).toSet(), seen)
    }

    @Test
    fun pausedPlayerStopsTheServiceAfterFifteenMinutes() {
        val controller = createService()
        val service = controller.get()
        val player = service.currentSession!!.player
        player.setMediaItems(listOf(item("a")))
        idleUntil { AudioSessionState.isActive }
        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        player.pause()
        // The listener hears of the pause on the main looper.
        shadowOf(Looper.getMainLooper()).idle()

        shadowOf(Looper.getMainLooper()).idleFor(
            Duration.ofMillis(AudioPlaybackService.IDLE_STOP_MILLIS + 1_000L)
        )

        assertTrue(shadowOf(service).isStoppedBySelf)
        assertEquals(0, player.mediaItemCount)
    }

    @Test
    fun playingPlayerIsNotStoppedAsIdle() {
        val controller = createService()
        val service = controller.get()
        val player = service.currentSession!!.player
        player.setMediaItems(listOf(item("a")))
        idleUntil { AudioSessionState.isActive }
        player.play()
        shadowOf(Looper.getMainLooper()).idle()
        player.pause()
        shadowOf(Looper.getMainLooper()).idle()
        player.play()
        shadowOf(Looper.getMainLooper()).idle()

        // Ten minutes are not enough to stop a service that has been paused for ten minutes of
        // the fifteen, and the play in between starts the count again.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10 * 60 * 1000L))

        assertFalse(shadowOf(service).isStoppedBySelf)
    }

    private fun noisyReceiverIsRegistered(): Boolean =
        shadowOf(context).registeredReceivers.any {
            it.intentFilter?.hasAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) == true
        }

    private fun playAndWaitForTheReceiver(): Boolean {
        val player = createService().get().currentSession!!.player
        player.setMediaItems(listOf(item("a")))
        player.prepare()
        player.play()
        return try {
            idleUntil { noisyReceiverIsRegistered() }
            true
        } catch (expected: IllegalStateException) {
            // The receiver did not show up in time.
            false
        }
    }

    @Test
    fun playerListensForUnpluggedHeadphonesWhenTheSettingIsOn() {
        Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.putValue(true)
        assertTrue(playAndWaitForTheReceiver())
    }

    @Test
    fun playerIgnoresUnpluggedHeadphonesWhenTheSettingIsOff() {
        Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.putValue(false)
        try {
            val player = createService().get().currentSession!!.player
            player.setMediaItems(listOf(item("a")))
            player.prepare()
            player.play()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            assertFalse(noisyReceiverIsRegistered())
        } finally {
            Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.putValue(true)
        }
    }
}
