/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.net.Uri
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings as AppSettings
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The video player remembers where a file was left, per path hash, across openings. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerResumePositionTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        AppSettings.VIDEO_PLAYER_LOOP.putValue(false)
        AppSettings.VIDEO_PLAYER_SPEED.putValue(PlaybackSpeeds.NORMAL)
        PlaybackPositionStore.resetInstanceForTesting()
        PlaybackPositionStore.getInstance(context).clear()
    }

    private fun start(uri: String) =
        Robolectric.buildActivity(
            VideoPlayerActivity::class.java,
            Intent(context, VideoPlayerActivity::class.java).setAction(Intent.ACTION_VIEW)
                .setDataAndType(Uri.parse(uri), "video/mp4")
        ).create().start().resume().visible()

    // Overrides the fake duration, e.g. C.TIME_UNSET for a duration that is not known yet.
    private var fakeDurationMs: Long? = null
    private var seekCount = 0

    private fun timelineChanged(activity: VideoPlayerActivity) =
        playerListener(activity).onTimelineChanged(
            androidx.media3.common.Timeline.EMPTY,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE
        )

    private fun storeAt(uri: String, positionMs: Long) =
        PlaybackPositionStore.getInstance(context)
            .save(PlaybackPositionStore.keyFor(Uri.parse(uri)), positionMs, 600_000L)

    private fun installFakePlaybackState(
        activity: VideoPlayerActivity,
        durationMs: Long,
        initialPositionMs: Long = 0L,
        playbackState: Int = Player.STATE_READY
    ): Pair<ExoPlayer, () -> Long> {
        val playerField = VideoPlayerActivity::class.java.getDeclaredField("player")
            .apply { isAccessible = true }
        val realPlayer = playerField.get(activity) as ExoPlayer
        var positionMs = initialPositionMs
        val proxy = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            when (method.name) {
                "getDuration" -> fakeDurationMs ?: durationMs
                "getCurrentPosition" -> positionMs
                "getPlaybackState" -> playbackState
                "seekTo" -> {
                    val target = args?.lastOrNull() as? Long
                    seekCount++
                    if (target != null) {
                        positionMs = target.coerceIn(0L, durationMs)
                    }
                    Unit
                }
                else -> {
                    val actualArgs = args ?: emptyArray()
                    method.invoke(realPlayer, *actualArgs)
                }
            }
        } as ExoPlayer
        playerField.set(activity, proxy)
        return proxy to { positionMs }
    }

    @Test
    fun resumesSavedPositionWhenReopened() {
        val uri = "content://com.example.documents/movies/feature-film.mp4"
        val firstController = start(uri)
        val firstActivity = firstController.get()
        val (proxyPlayer, _) = installFakePlaybackState(
            firstActivity, durationMs = 600_000L, initialPositionMs = 0L
        )

        proxyPlayer.seekTo(150_000L)
        firstController.pause().stop().destroy()

        val prefs = context.getSharedPreferences(
            PlaybackPositionStore.PREFS_NAME, android.content.Context.MODE_PRIVATE
        )
        assertEquals(1, prefs.all.size)
        for ((key, value) in prefs.all) {
            assertFalse("$key=$value", "feature-film" in key || "movies" in key)
            assertFalse("$key=$value", "feature-film" in value.toString())
        }

        val secondController = start(uri)
        val secondActivity = secondController.get()
        val (_, reopenedPosition) = installFakePlaybackState(
            secondActivity, durationMs = 600_000L, initialPositionMs = 0L,
            playbackState = Player.STATE_BUFFERING
        )
        playerListener(secondActivity).onTimelineChanged(
            androidx.media3.common.Timeline.EMPTY,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE
        )

        assertEquals(150_000L, reopenedPosition())
        secondController.pause().stop().destroy()
    }

    @Test
    fun finishedVideoClearsSavedPositionAndStartsFromZero() {
        val uri = "content://com.example.documents/movies/completed-film.mp4"
        val key = PlaybackPositionStore.keyFor(Uri.parse(uri))
        PlaybackPositionStore.getInstance(context).save(key, positionMs = 180_000L, durationMs = 600_000L)

        val firstController = start(uri)
        val firstActivity = firstController.get()
        installFakePlaybackState(
            firstActivity,
            durationMs = 600_000L,
            initialPositionMs = 580_000L,
            playbackState = Player.STATE_ENDED
        )
        firstController.pause().stop().destroy()

        val secondController = start(uri)
        val secondActivity = secondController.get()
        val resumeField = VideoPlayerActivity::class.java.getDeclaredField("resumePositionMs")
            .apply { isAccessible = true }
        assertEquals(0L, resumeField.getLong(secondActivity))
        secondController.pause().stop().destroy()
    }

    @Test
    fun rotationKeepsPositionEvenForShortVideos() {
        val uri = "content://com.example.documents/movies/short-clip.mp4"
        val controller = start(uri)
        val activity = controller.get()
        installFakePlaybackState(activity, durationMs = 120_000L, initialPositionMs = 45_000L)

        val recreated = controller.recreate().get()
        val resumeField = VideoPlayerActivity::class.java.getDeclaredField("resumePositionMs")
            .apply { isAccessible = true }
        assertEquals(45_000L, resumeField.getLong(recreated))
        assertEquals(null, PlaybackPositionStore.getInstance(context).get(PlaybackPositionStore.keyFor(Uri.parse(uri))))
        controller.pause().stop().destroy()
    }

    private fun playerListener(activity: VideoPlayerActivity): Player.Listener {
        val listenerClass = Class.forName(
            "me.zhanghai.android.files.viewer.video.VideoPlayerActivity\$PlayerListener"
        )
        val constructor = listenerClass.getDeclaredConstructor(VideoPlayerActivity::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(activity) as Player.Listener
    }

    private fun storedPosition(uri: String): Long? =
        PlaybackPositionStore.getInstance(context).get(PlaybackPositionStore.keyFor(Uri.parse(uri)))

    @Test
    fun onPauseSavesThePositionWithoutReleasingThePlayer() {
        val uri = "content://com.example.documents/movies/paused.mp4"
        val controller = start(uri)
        installFakePlaybackState(controller.get(), durationMs = 600_000L, initialPositionMs = 200_000L)

        controller.pause()

        assertEquals(200_000L, storedPosition(uri))
        controller.stop().destroy()
    }

    @Test
    fun pausingPlaybackSavesThePosition() {
        val uri = "content://com.example.documents/movies/is-playing.mp4"
        val controller = start(uri)
        val activity = controller.get()
        installFakePlaybackState(activity, durationMs = 600_000L, initialPositionMs = 222_000L)

        playerListener(activity).onIsPlayingChanged(false)

        assertEquals(222_000L, storedPosition(uri))
        controller.pause().stop().destroy()
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun aLoopThatWrapsAroundClearsTheSavedPosition() {
        val uri = "content://com.example.documents/movies/looping.mp4"
        PlaybackPositionStore.getInstance(context)
            .save(PlaybackPositionStore.keyFor(Uri.parse(uri)), 300_000L, 600_000L)
        val controller = start(uri)
        val activity = controller.get()
        installFakePlaybackState(activity, durationMs = 600_000L, initialPositionMs = 2_000L)
        val position = Player.PositionInfo(
            null, 0, null, null, 0, 0L, 0L,
            androidx.media3.common.C.INDEX_UNSET, androidx.media3.common.C.INDEX_UNSET
        )

        playerListener(activity).onPositionDiscontinuity(
            position, position, Player.DISCONTINUITY_REASON_AUTO_TRANSITION
        )

        assertEquals(null, storedPosition(uri))
        controller.pause().stop().destroy()
        assertEquals(null, storedPosition(uri))
    }

    @Test
    @androidx.annotation.OptIn(UnstableApi::class)
    fun aStoredPositionIsOnlyAppliedOnceTheDurationIsKnown() {
        val uri = "content://com.example.documents/movies/replaced-shorter.mp4"
        PlaybackPositionStore.getInstance(context)
            .save(PlaybackPositionStore.keyFor(Uri.parse(uri)), 400_000L, 600_000L)
        val controller = start(uri)
        val activity = controller.get()
        val playerField = VideoPlayerActivity::class.java.getDeclaredField("player")
            .apply { isAccessible = true }

        // The duration is not known yet, so the player must not start at the stored position,
        // which may lie beyond the end of a file that was replaced by a shorter one.
        assertEquals(0L, (playerField.get(activity) as ExoPlayer).currentPosition)

        val (_, position) = installFakePlaybackState(
            activity, durationMs = 300_000L, initialPositionMs = 0L,
            playbackState = Player.STATE_BUFFERING
        )
        playerListener(activity).onTimelineChanged(
            androidx.media3.common.Timeline.EMPTY,
            Player.TIMELINE_CHANGE_REASON_SOURCE_UPDATE
        )

        assertEquals(0L, position())
        assertEquals(null, storedPosition(uri))
        controller.pause().stop().destroy()
    }

    @Test
    fun aSecondTimelineChangeDoesNotSeekAgain() {
        val uri = "content://com.example.documents/movies/two-timelines.mp4"
        storeAt(uri, 150_000L)
        val controller = start(uri)
        val activity = controller.get()
        val (_, position) = installFakePlaybackState(
            activity, durationMs = 600_000L, playbackState = Player.STATE_BUFFERING
        )

        timelineChanged(activity)
        timelineChanged(activity)

        assertEquals(150_000L, position())
        assertEquals(1, seekCount)
        controller.pause().stop().destroy()
    }

    @Test
    fun aDurationThatIsKnownOnlyLaterStillAppliesThePosition() {
        val uri = "content://com.example.documents/movies/late-duration.mkv"
        storeAt(uri, 150_000L)
        val controller = start(uri)
        val activity = controller.get()
        val (_, position) = installFakePlaybackState(
            activity, durationMs = 600_000L, playbackState = Player.STATE_BUFFERING
        )
        fakeDurationMs = androidx.media3.common.C.TIME_UNSET

        timelineChanged(activity)
        assertEquals(0, seekCount)

        fakeDurationMs = null
        timelineChanged(activity)

        assertEquals(150_000L, position())
        assertEquals(1, seekCount)
        controller.pause().stop().destroy()
    }

    @Test
    fun aPendingPositionIsDroppedOncePlaybackStarted() {
        val uri = "content://com.example.documents/movies/late-duration.ts"
        storeAt(uri, 150_000L)
        val controller = start(uri)
        val activity = controller.get()
        val (_, position) = installFakePlaybackState(
            activity, durationMs = 600_000L, initialPositionMs = 3_000L
        )
        fakeDurationMs = androidx.media3.common.C.TIME_UNSET
        timelineChanged(activity)

        playerListener(activity).onIsPlayingChanged(true)
        fakeDurationMs = null
        timelineChanged(activity)

        assertEquals(3_000L, position())
        assertEquals(0, seekCount)
        // Only the pending jump is dropped, the stored entry stays for the next opening.
        assertEquals(150_000L, storedPosition(uri))
        controller.pause().stop().destroy()
    }

    @Test
    fun aPendingPositionIsDroppedAfterASeekByTheUser() {
        val uri = "content://com.example.documents/movies/user-seek.mkv"
        storeAt(uri, 150_000L)
        val controller = start(uri)
        val activity = controller.get()
        val (_, position) = installFakePlaybackState(
            activity, durationMs = 600_000L, initialPositionMs = 40_000L,
            playbackState = Player.STATE_BUFFERING
        )
        val info = Player.PositionInfo(
            null, 0, null, null, 0, 0L, 0L,
            androidx.media3.common.C.INDEX_UNSET, androidx.media3.common.C.INDEX_UNSET
        )
        playerListener(activity).onPositionDiscontinuity(
            info, info, Player.DISCONTINUITY_REASON_SEEK
        )

        timelineChanged(activity)

        assertEquals(40_000L, position())
        assertEquals(0, seekCount)
        assertEquals(150_000L, storedPosition(uri))
        controller.stop().destroy()
    }

    @Test
    fun rotationWithAPendingPositionAppliesItOnceAfterwards() {
        val uri = "content://com.example.documents/movies/rotated-while-loading.mp4"
        storeAt(uri, 150_000L)
        val controller = start(uri)

        val recreated = controller.recreate().get()
        val playerField = VideoPlayerActivity::class.java.getDeclaredField("player")
            .apply { isAccessible = true }
        // The recreated player does not start at the unchecked position either.
        assertEquals(0L, (playerField.get(recreated) as ExoPlayer).currentPosition)

        val (_, position) = installFakePlaybackState(
            recreated, durationMs = 600_000L, playbackState = Player.STATE_BUFFERING
        )
        timelineChanged(recreated)
        timelineChanged(recreated)

        assertEquals(150_000L, position())
        assertEquals(1, seekCount)
        controller.pause().stop().destroy()
    }
}
