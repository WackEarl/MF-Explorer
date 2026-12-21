/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings as AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * Review #217 K-3 and K-4: with TalkBack on, the controls of the video player stay visible and the
 * video area is a labeled node that a screen reader can click.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerTalkBackTest {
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
        setTouchExploration(false)
    }

    private fun setTouchExploration(enabled: Boolean) {
        shadowOf(context.getSystemService(AccessibilityManager::class.java))
            .setTouchExplorationEnabled(enabled)
    }

    private fun start() = Robolectric.buildActivity(
        VideoPlayerActivity::class.java,
        Intent(context, VideoPlayerActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://com.example.documents/movies/clip.mp4"), "video/mp4")
    ).create().start().resume().visible()

    private fun playerListener(activity: VideoPlayerActivity): Player.Listener {
        val listenerClass = Class.forName(
            "me.zhanghai.android.files.viewer.video.VideoPlayerActivity\$PlayerListener"
        )
        val constructor = listenerClass.getDeclaredConstructor(VideoPlayerActivity::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(activity) as Player.Listener
    }

    /** Makes the player report that it is playing, and tells the activity so. */
    private fun startPlaying(activity: VideoPlayerActivity) {
        val playerField = VideoPlayerActivity::class.java.getDeclaredField("player")
            .apply { isAccessible = true }
        val realPlayer = playerField.get(activity) as ExoPlayer
        val proxy = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader,
            arrayOf(ExoPlayer::class.java)
        ) { _, method, args ->
            if (method.name == "isPlaying") {
                true
            } else {
                method.invoke(realPlayer, *(args ?: emptyArray()))
            }
        } as ExoPlayer
        playerField.set(activity, proxy)
        playerListener(activity).onIsPlayingChanged(true)
    }

    private fun afterTheHideDelay() {
        // HIDE_CONTROLS_MILLIS is 3500.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(3501))
    }

    private fun isHidden(view: View) =
        view.importantForAccessibility == View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS

    @Test
    fun controlsStayVisibleWhileTouchExplorationIsOn() {
        setTouchExploration(true)
        val controller = start()
        val activity = controller.get()
        startPlaying(activity)

        afterTheHideDelay()

        val controls = activity.findViewById<View>(R.id.controlsLayout)
        assertEquals(1f, controls.alpha, 0f)
        assertTrue("the controls are hidden from TalkBack", !isHidden(controls))
        controller.pause().stop().destroy()
    }

    @Test
    fun controlsStayVisibleWhenTouchExplorationStartsAfterThePlanning() {
        val controller = start()
        val activity = controller.get()
        startPlaying(activity)
        setTouchExploration(true)

        afterTheHideDelay()

        val controls = activity.findViewById<View>(R.id.controlsLayout)
        assertEquals(1f, controls.alpha, 0f)
        assertTrue("the controls are hidden from TalkBack", !isHidden(controls))
        controller.pause().stop().destroy()
    }

    @Test
    fun controlsStillHideAfterTheDelayWithoutTouchExploration() {
        val controller = start()
        val activity = controller.get()
        startPlaying(activity)

        afterTheHideDelay()

        assertTrue(
            "the controls did not hide", isHidden(activity.findViewById(R.id.controlsLayout))
        )
        controller.pause().stop().destroy()
    }

    private class TapCounter {
        var taps = 0
    }

    private fun layoutWithCounter(counter: TapCounter): VideoGestureLayout {
        val layout = VideoGestureLayout(context)
        layout.layout(0, 0, 1000, 1000)
        layout.listener = Proxy.newProxyInstance(
            VideoGestureLayout.Listener::class.java.classLoader,
            arrayOf(VideoGestureLayout.Listener::class.java)
        ) { _, method, _ ->
            when {
                method.name == "onTap" -> {
                    counter.taps++
                    null
                }
                method.returnType == java.lang.Long.TYPE -> 0L
                else -> null
            }
        } as VideoGestureLayout.Listener
        return layout
    }

    @Test
    fun theVideoAreaIsALabeledClickableNode() {
        val activity = start().get()
        val layout = activity.findViewById<VideoGestureLayout>(R.id.gestureLayout)

        assertTrue(layout.isClickable)
        assertTrue(layout.isFocusable)
        assertEquals(
            context.getString(R.string.video_player_gesture_area), layout.contentDescription?.toString()
        )
    }

    @Test
    fun anAccessibilityClickTapsOnce() {
        val counter = TapCounter()
        val layout = layoutWithCounter(counter)

        val handled = layout.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)

        assertTrue(handled)
        assertEquals(1, counter.taps)
    }

    @Test
    fun aRealTapTapsOnce() {
        val counter = TapCounter()
        val layout = layoutWithCounter(counter)
        val down = SystemClock.uptimeMillis()

        layout.dispatchTouchEvent(
            MotionEvent.obtain(down, down, MotionEvent.ACTION_DOWN, 500f, 500f, 0)
        )
        layout.dispatchTouchEvent(
            MotionEvent.obtain(down, down + 40, MotionEvent.ACTION_UP, 500f, 500f, 0)
        )
        shadowOf(Looper.getMainLooper())
            .idleFor(Duration.ofMillis(ViewConfiguration.getDoubleTapTimeout() + 100L))

        assertEquals(1, counter.taps)
    }
}
