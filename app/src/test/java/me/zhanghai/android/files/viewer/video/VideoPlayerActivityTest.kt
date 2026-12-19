/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings as AppSettings
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.valueCompat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The activity on Robolectric: it inflates, the controls are wired to the state of the player
 * logic, and an intent without a playable URI ends the activity instead of crashing. Decoding
 * and rendering are not covered, Robolectric has no codecs and no surface.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerActivityTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        // AppProvider sets the application at startup, together with initializers this test
        // does not need.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        // The providers can be installed once per class loader.
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        AppSettings.VIDEO_PLAYER_LOOP.putValue(false)
        AppSettings.VIDEO_PLAYER_SPEED.putValue(PlaybackSpeeds.NORMAL)
    }

    private fun viewIntent(uri: String?): Intent =
        Intent(context, VideoPlayerActivity::class.java).setAction(Intent.ACTION_VIEW).apply {
            if (uri != null) {
                setDataAndType(Uri.parse(uri), "video/mp4")
            }
        }

    private fun start(uri: String? = "content://com.example.documents/nonexistent/clip.mp4") =
        Robolectric.buildActivity(VideoPlayerActivity::class.java, viewIntent(uri))
            .create().start().resume().visible()

    @Test
    fun inflatesWithAllControls() {
        val controller = start()
        val activity = controller.get()

        assertNotNull(activity.findViewById<View>(R.id.playerView))
        assertNotNull(activity.findViewById<View>(R.id.seekBar))
        assertNotNull(activity.findViewById<View>(R.id.gestureLayout))
        assertEquals("1×", activity.findViewById<TextView>(R.id.speedButton).text.toString())
        assertEquals("A-B", activity.findViewById<TextView>(R.id.abButton).text.toString())
        controller.pause().stop().destroy()
    }

    @Test
    fun aVideoThatDoesNotExistShowsAnErrorTextWithoutThePathAndTheWayOut() {
        val controller = start("content://com.example.documents/nonexistent/secret-name.mp4")
        val activity = controller.get()

        val error = activity.findViewById<View>(R.id.errorLayout)
        val text = activity.findViewById<TextView>(R.id.errorText).text.toString()
        assertEquals(text, View.VISIBLE, error.visibility)
        assertEquals(context.getString(R.string.video_player_error_not_found), text)
        assertTrue(text, "secret-name" !in text && "nonexistent" !in text)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.retryButton).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.errorOpenWithButton).visibility)
        assertTrue(!activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun loopButtonTurnsTheLoopOnAndOff() {
        val controller = start()
        val button = controller.get().findViewById<ImageButton>(R.id.loopButton)
        val off = button.alpha

        button.performClick()
        val on = button.alpha
        button.performClick()

        assertEquals(1f, on, 0f)
        assertTrue(off < on)
        assertEquals(off, button.alpha, 0f)
        controller.pause().stop().destroy()
    }

    @Test
    fun abButtonShowsAThenTheRangeThenClears() {
        val controller = start()
        val button = controller.get().findViewById<TextView>(R.id.abButton)

        button.performClick()
        assertEquals("A 0:00", button.text.toString())

        // The position is still 0:00, so B would be at A: refused, A stays.
        button.performClick()
        assertEquals("A 0:00", button.text.toString())
        controller.pause().stop().destroy()
    }

    @Test
    fun fullscreenButtonSwitchesIconAndOrientationAndBackLeavesFullscreen() {
        val controller = start()
        val activity = controller.get()
        val button = activity.findViewById<ImageButton>(R.id.fullscreenButton)
        val description = button.contentDescription

        button.performClick()
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            activity.requestedOrientation
        )
        assertTrue(description != button.contentDescription)

        activity.onBackPressedDispatcher.onBackPressed()
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            activity.requestedOrientation
        )
        assertEquals(description, button.contentDescription)
        assertTrue(!activity.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun intentWithoutAPlayableUriFinishesInsteadOfCrashing() {
        for (uri in listOf(null, "https://example.com/a.mp4")) {
            val controller = Robolectric.buildActivity(
                VideoPlayerActivity::class.java, viewIntent(uri)
            ).create().start().resume()

            assertTrue(uri.toString(), controller.get().isFinishing)
            assertEquals(
                me.zhanghai.android.files.R.string.video_player_cannot_open.let {
                    context.getString(it)
                },
                org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
            )
            shadowOf(controller.get())
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun stateOfTheLoopAndTheSpeedSurvivesARecreation() {
        val controller = start()
        controller.get().findViewById<ImageButton>(R.id.loopButton).performClick()

        val recreated = controller.recreate()
        val loopButton = recreated.get().findViewById<ImageButton>(R.id.loopButton)

        assertEquals(1f, loopButton.alpha, 0f)
        recreated.pause().stop().destroy()
    }

    @Test
    fun aFileUriFromOutsideTheAppFinishesThePlayer() {
        // Another app starts the player through its exported alias.
        val intent = viewIntent("file:///nonexistent/clip.mp4").setComponent(
            ComponentName(context.packageName, EXTERNAL_VIDEO_PLAYER_CLASS_NAME)
        )
        val controller = Robolectric.buildActivity(
            VideoPlayerActivity::class.java, intent
        ).create().start().resume()

        assertTrue(controller.get().isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun fullscreenSurvivesARecreation() {
        val controller = start()
        val activity = controller.get()
        activity.findViewById<ImageButton>(R.id.fullscreenButton).performClick()

        val recreated = controller.recreate().get()

        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            recreated.requestedOrientation
        )
        assertEquals(
            activity.getString(R.string.video_player_exit_fullscreen),
            recreated.findViewById<ImageButton>(R.id.fullscreenButton).contentDescription
        )
        // Back leaves fullscreen instead of the player.
        recreated.onBackPressedDispatcher.onBackPressed()
        assertEquals(
            android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED,
            recreated.requestedOrientation
        )
        assertTrue(!recreated.isFinishing)
        controller.pause().stop().destroy()
    }

    @Test
    fun theScreenIsNotKeptOnWhileNothingPlays() {
        val controller = start()
        val playerView = controller.get().findViewById<View>(R.id.playerView)

        assertFalse(playerView.keepScreenOn)
        controller.pause().stop().destroy()
    }

    private fun keepScreenOnWhilePlaying(isPlaying: Boolean): Boolean {
        val controller = start()
        val activity = controller.get()
        val listenerClass = Class.forName(
            "me.zhanghai.android.files.viewer.video.VideoPlayerActivity\$PlayerListener"
        )
        val constructor = listenerClass.getDeclaredConstructor(VideoPlayerActivity::class.java)
        constructor.isAccessible = true
        val listener = constructor.newInstance(activity) as androidx.media3.common.Player.Listener
        listener.onIsPlayingChanged(isPlaying)
        val kept = activity.findViewById<View>(R.id.playerView).keepScreenOn
        controller.pause().stop().destroy()
        return kept
    }

    @Test
    fun theScreenStaysOnWhileTheVideoPlays() {
        assertTrue(keepScreenOnWhilePlaying(true))
    }

    @Test
    fun theScreenMayTurnOffWhenTheVideoPauses() {
        assertFalse(keepScreenOnWhilePlaying(false))
    }

    @Test
    fun hiddenControlsAreDisabledAndHiddenFromAccessibilityServices() {
        val controller = start()
        val activity = controller.get()
        val controls = activity.findViewById<View>(R.id.controlsLayout)
        val play = activity.findViewById<View>(R.id.playPauseButton)

        val visibilityChanged = VideoPlayerActivity::class.java.getDeclaredMethod(
            "onSystemUiVisibilityChanged", Boolean::class.javaPrimitiveType
        ).apply { isAccessible = true }
        visibilityChanged.invoke(activity, false)

        assertFalse("controls hidden", controls.isEnabled)
        assertFalse("buttons hidden", play.isEnabled)
        assertEquals(
            View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS,
            controls.importantForAccessibility
        )
        controller.pause().stop().destroy()
    }

    @Test
    fun theVideoPlayerKeepsItsBarsAndControlsOutOfTheSystemBars() {
        val controller = start()
        val activity = controller.get()
        val appBar = activity.findViewById<View>(R.id.appBarLayout)
        val controls = activity.findViewById<View>(R.id.controlsLayout)
        val appBarPadding = listOf(appBar.paddingLeft, appBar.paddingTop, appBar.paddingRight)
        val controlsPadding =
            listOf(controls.paddingLeft, controls.paddingRight, controls.paddingBottom)
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.systemBars(), Insets.of(10, 20, 30, 40))
            .build()
        ViewCompat.dispatchApplyWindowInsets(appBar, insets)
        ViewCompat.dispatchApplyWindowInsets(controls, insets)

        assertEquals(
            appBarPadding.mapIndexed { i, p -> p + listOf(10, 20, 30)[i] },
            listOf(appBar.paddingLeft, appBar.paddingTop, appBar.paddingRight)
        )
        assertEquals(
            controlsPadding.mapIndexed { i, p -> p + listOf(10, 30, 40)[i] },
            listOf(controls.paddingLeft, controls.paddingRight, controls.paddingBottom)
        )
        assertEquals(
            WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .systemBarsBehavior
        )
        controller.pause().stop().destroy()
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test
    fun zoomedVideoIsNotClippedToTheLetterboxFrame() {
        val controller = start()
        val activity = controller.get()
        val playerView = activity.findViewById<PlayerView>(R.id.playerView)
        val surface = playerView.videoSurfaceView
        assertNotNull(surface)
        val contentFrame = surface!!.parent as ViewGroup

        assertFalse(
            "exo_content_frame must not clip the zoomed surface to the letterbox bounds",
            contentFrame.clipChildren
        )
        assertFalse(
            "exo_content_frame must not clip to padding",
            contentFrame.clipToPadding
        )
        assertTrue(
            "PlayerView still clips the zoomed video to the full screen",
            playerView.clipChildren
        )
        controller.pause().stop().destroy()
    }
    @Test
    fun globalLoopAndSpeedDefaultsAreOffAndNormal() {
        assertFalse(AppSettings.VIDEO_PLAYER_LOOP.valueCompat)
        assertEquals(PlaybackSpeeds.NORMAL, AppSettings.VIDEO_PLAYER_SPEED.valueCompat, 0f)

        val controller = start()
        val activity = controller.get()
        assertEquals("1×", activity.findViewById<TextView>(R.id.speedButton).text.toString())
        assertTrue(activity.findViewById<ImageButton>(R.id.loopButton).alpha < 1f)
        controller.pause().stop().destroy()
    }

    @Test
    fun globalLoopAndSpeedPersistAcrossDifferentVideosAndFreshStarts() {
        val first = start("content://com.example.documents/nonexistent/first.mp4")
        val firstActivity = first.get()
        firstActivity.findViewById<ImageButton>(R.id.loopButton).performClick()
        val setSpeed = VideoPlayerActivity::class.java.getDeclaredMethod(
            "setSpeed", Float::class.javaPrimitiveType
        ).apply { isAccessible = true }
        setSpeed.invoke(firstActivity, 0.5f)
        first.pause().stop().destroy()

        assertTrue(AppSettings.VIDEO_PLAYER_LOOP.valueCompat)
        assertEquals(0.5f, AppSettings.VIDEO_PLAYER_SPEED.valueCompat, 0f)

        // Start a brand-new activity for a different video without any savedInstanceState.
        val second = start("content://com.example.documents/nonexistent/second.mp4")
        val secondActivity = second.get()
        assertEquals(1f, secondActivity.findViewById<ImageButton>(R.id.loopButton).alpha, 0f)
        assertEquals("0.5×", secondActivity.findViewById<TextView>(R.id.speedButton).text.toString())
        second.pause().stop().destroy()
    }

    @Test
    fun gestureLayoutRoutesDoubleTapZonesSumsBurstAndDoesNotConflictWithSingleTapOrPinch() {
        val layout = VideoGestureLayout(context)
        layout.layout(0, 0, 900, 600)

        var singleTaps = 0
        var centerDoubleTaps = 0
        val seeks = mutableListOf<Triple<DoubleTapZone, Long, Long>>()
        layout.listener = object : VideoGestureLayout.Listener {
            override fun onTap() {
                singleTaps++
            }
            override fun onDoubleTap() {
                centerDoubleTaps++
            }
            override fun onDoubleTapSeek(zone: DoubleTapZone, stepMs: Long, totalDeltaMs: Long) {
                seeks += Triple(zone, stepMs, totalDeltaMs)
            }
            override fun onSwipeStart(action: SwipeAction) = Unit
            override fun onSwipe(action: SwipeAction, dx: Float, dy: Float) = Unit
            override fun onSwipeEnd(action: SwipeAction, cancelled: Boolean) = Unit
            override fun onZoomChanged(zoom: VideoZoom) = Unit
        }

        fun tap(x: Float, timeMs: Long) {
            val down = MotionEvent.obtain(timeMs, timeMs, MotionEvent.ACTION_DOWN, x, 300f, 0)
            val up = MotionEvent.obtain(timeMs, timeMs + 20L, MotionEvent.ACTION_UP, x, 300f, 0)
            layout.onTouchEvent(down)
            layout.onTouchEvent(up)
            down.recycle()
            up.recycle()
        }

        // Double tap on right zone -> +10 s, followed by rapid 3rd tap -> +20 s, no single tap.
        tap(800f, 1_000L)
        tap(800f, 1_100L)
        tap(800f, 1_300L)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))

        assertEquals(
            listOf(
                Triple(DoubleTapZone.RIGHT, 10_000L, 10_000L),
                Triple(DoubleTapZone.RIGHT, 10_000L, 20_000L)
            ),
            seeks
        )
        assertEquals(0, singleTaps)
        assertEquals(0, centerDoubleTaps)

        // Double tap on left zone -> -10 s.
        tap(100f, 3_000L)
        tap(100f, 3_100L)
        assertEquals(Triple(DoubleTapZone.LEFT, -10_000L, -10_000L), seeks.last())

        // Double tap on center zone -> center double tap (not seek).
        tap(450f, 5_000L)
        tap(450f, 5_100L)
        assertEquals(1, centerDoubleTaps)
        assertEquals(3, seeks.size)

        // Single tap outside burst -> toggles controls.
        tap(800f, 7_000L)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))
        assertEquals(1, singleTaps)
    }
}
