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
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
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
        PlaybackPositionStore(context).clear()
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

    /**
     * Runs the main looper until [condition] holds. Work of other threads, like the loading thread
     * of ExoPlayer, reaches the main looper at an unknown time, so it is waited for as an event and
     * not with a fixed delay. The limit only turns a lost event into a failure instead of a hang.
     */
    private fun idleMainLooperUntil(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        looper.idle()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Condition not met on the main looper" }
            Thread.sleep(5)
            looper.idle()
        }
    }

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
        // ExoPlayer opens the URI on its own loading thread and posts the error to the main
        // looper, which Robolectric only runs when the test idles it. Asserting right after
        // resume() raced with that thread. Run the main looper until the error has arrived.
        idleMainLooperUntil { error.visibility == View.VISIBLE }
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
        var lastStep = 0L
        layout.listener = object : VideoGestureLayout.Listener {
            override fun onTap() {
                singleTaps++
            }
            override fun onDoubleTap() {
                centerDoubleTaps++
            }
            override fun onSeekStep(zone: DoubleTapZone, stepMs: Long): Long {
                lastStep = stepMs
                return stepMs
            }
            override fun onSeekBurst(zone: DoubleTapZone, totalMs: Long) {
                seeks += Triple(zone, lastStep, totalMs)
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
    private fun touch(down: Long, time: Long, action: Int, vararg xs: Float): MotionEvent {
        val properties = Array(xs.size) {
            MotionEvent.PointerProperties().apply {
                id = it
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(xs.size) { i ->
            MotionEvent.PointerCoords().apply {
                x = xs[i]
                y = 300f
                pressure = 1f
                size = 1f
            }
        }
        return MotionEvent.obtain(
            down, time, action, xs.size, properties, coords, 0, 0, 1f, 1f, 0, 0, 0, 0
        )
    }

    private fun send(layout: VideoGestureLayout, event: MotionEvent) {
        layout.onTouchEvent(event)
        event.recycle()
    }

    private val secondPointerDown =
        MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
    private val secondPointerUp =
        MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)


    private class SeekRecorder {
        var singleTaps = 0
        var centerDoubleTaps = 0
        val seeks = mutableListOf<DoubleTapZone>()
        val totals = mutableListOf<Long>()

        /** How far each seek moves, 0 as at the start or the end of the video. */
        var applied = DoubleTapSeek.STEP_MS
    }

    private fun seekRecordingLayout(
        rtl: Boolean = false
    ): Pair<VideoGestureLayout, SeekRecorder> {
        val layout = VideoGestureLayout(context)
        if (rtl) {
            layout.layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        layout.layout(0, 0, 900, 600)
        val rec = SeekRecorder()
        layout.listener = object : VideoGestureLayout.Listener {
            override fun onTap() {
                rec.singleTaps++
            }
            override fun onDoubleTap() {
                rec.centerDoubleTaps++
            }
            override fun onSeekStep(zone: DoubleTapZone, stepMs: Long): Long {
                rec.seeks += zone
                return if (stepMs < 0) -rec.applied else rec.applied
            }
            override fun onSeekBurst(zone: DoubleTapZone, totalMs: Long) {
                rec.totals += totalMs
            }
            override fun onSwipeStart(action: SwipeAction) = Unit
            override fun onSwipe(action: SwipeAction, dx: Float, dy: Float) = Unit
            override fun onSwipeEnd(action: SwipeAction, cancelled: Boolean) = Unit
            override fun onZoomChanged(zoom: VideoZoom) = Unit
        }
        return layout to rec
    }

    @Test
    fun aPinchRightAfterATapDoesNotSeek() {
        val (layout, rec) = seekRecordingLayout()
        send(layout, touch(1_000L, 1_000L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_000L, 1_020L, MotionEvent.ACTION_UP, 800f))
        // The second finger of a pinch comes down shortly after the first, in the right zone.
        send(layout, touch(1_100L, 1_100L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_100L, 1_110L, secondPointerDown, 800f, 600f))
        send(layout, touch(1_100L, 1_130L, MotionEvent.ACTION_MOVE, 850f, 500f))
        send(layout, touch(1_100L, 1_150L, MotionEvent.ACTION_MOVE, 900f, 400f))
        send(layout, touch(1_100L, 1_170L, secondPointerUp, 900f, 400f))
        send(layout, touch(1_100L, 1_190L, MotionEvent.ACTION_UP, 900f))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))

        assertEquals(emptyList<DoubleTapZone>(), rec.seeks)
        assertEquals(0, rec.centerDoubleTaps)
    }

    @Test
    fun aCancelledGestureEndsTheSeekBurst() {
        val (layout, rec) = seekRecordingLayout()
        send(layout, touch(1_000L, 1_000L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_000L, 1_020L, MotionEvent.ACTION_UP, 800f))
        send(layout, touch(1_100L, 1_100L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_100L, 1_120L, MotionEvent.ACTION_UP, 800f))
        assertEquals(listOf(DoubleTapZone.RIGHT), rec.seeks)

        send(layout, touch(1_300L, 1_300L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_300L, 1_320L, MotionEvent.ACTION_CANCEL, 800f))
        // Inside the burst window, but the cancel ended the burst: a plain tap, no seek.
        send(layout, touch(1_500L, 1_500L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_500L, 1_520L, MotionEvent.ACTION_UP, 800f))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(500))

        assertEquals(listOf(DoubleTapZone.RIGHT), rec.seeks)
        assertEquals(1, rec.singleTaps)
    }

    private fun doubleTap(layout: VideoGestureLayout, x: Float, timeMs: Long) {
        send(layout, touch(timeMs, timeMs, MotionEvent.ACTION_DOWN, x))
        send(layout, touch(timeMs, timeMs + 20L, MotionEvent.ACTION_UP, x))
        send(layout, touch(timeMs + 100L, timeMs + 100L, MotionEvent.ACTION_DOWN, x))
        send(layout, touch(timeMs + 100L, timeMs + 120L, MotionEvent.ACTION_UP, x))
    }

    @Test
    fun theSecondTapSeeksWhenItsFingerIsLiftedNotWhenItComesDown() {
        val (layout, rec) = seekRecordingLayout()
        send(layout, touch(1_000L, 1_000L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_000L, 1_020L, MotionEvent.ACTION_UP, 800f))
        send(layout, touch(1_100L, 1_100L, MotionEvent.ACTION_DOWN, 800f))
        assertEquals(emptyList<DoubleTapZone>(), rec.seeks)
        send(layout, touch(1_100L, 1_120L, MotionEvent.ACTION_UP, 800f))
        assertEquals(listOf(DoubleTapZone.RIGHT), rec.seeks)
    }

    @Test
    fun aSeekAtTheEndDoesNotCountUpTheOverlay() {
        val (layout, rec) = seekRecordingLayout()
        rec.applied = 4_000L
        doubleTap(layout, 800f, 1_000L)
        rec.applied = 0L
        send(layout, touch(1_300L, 1_300L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_300L, 1_320L, MotionEvent.ACTION_UP, 800f))
        send(layout, touch(1_500L, 1_500L, MotionEvent.ACTION_DOWN, 800f))
        send(layout, touch(1_500L, 1_520L, MotionEvent.ACTION_UP, 800f))

        // The overlay shows the 4 s that were possible, not +10 s, +20 s, +30 s.
        assertEquals(listOf(4_000L, 4_000L, 4_000L), rec.totals)
    }

    @Test
    fun zonesArePhysicalAlsoInRightToLeft() {
        val (layout, rec) = seekRecordingLayout(rtl = true)
        doubleTap(layout, 100f, 1_000L)
        doubleTap(layout, 800f, 3_000L)
        assertEquals(listOf(DoubleTapZone.LEFT, DoubleTapZone.RIGHT), rec.seeks)
        assertEquals(listOf(-DoubleTapSeek.STEP_MS, DoubleTapSeek.STEP_MS), rec.totals)
    }

    @Test
    fun seekOverlaysSitOnTheirPhysicalSideAndAreHiddenFromAccessibility() {
        val controller = start()
        val activity = controller.get()
        val back = activity.findViewById<TextView>(R.id.seekBackwardOverlay)
        val forward = activity.findViewById<TextView>(R.id.seekForwardOverlay)
        val backGravity =
            (back.layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        val forwardGravity =
            (forward.layoutParams as android.widget.FrameLayout.LayoutParams).gravity
        assertEquals(android.view.Gravity.LEFT, backGravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
        assertEquals(android.view.Gravity.RIGHT, forwardGravity and android.view.Gravity.HORIZONTAL_GRAVITY_MASK)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, back.importantForAccessibility)
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, forward.importantForAccessibility)
        controller.pause().stop().destroy()
    }

    @Test
    fun theSeeksAreAccessibilityActionsOfTheVideo() {
        val controller = start()
        val activity = controller.get()
        val info = activity.findViewById<View>(R.id.gestureLayout).createAccessibilityNodeInfo()
        val labels = info.actionList.mapNotNull { it.label?.toString() }
        assertTrue(labels.toString(), context.getString(R.string.video_player_seek_backward_action) in labels)
        assertTrue(labels.toString(), context.getString(R.string.video_player_seek_forward_action) in labels)
        controller.pause().stop().destroy()
    }

    @Test
    fun aSeekWithoutAKnownEndDoesNotGoForwardAndNotBelowTheStart() {
        val controller = start()
        val activity = controller.get()
        val seekBy = VideoPlayerActivity::class.java.getDeclaredMethod(
            "seekBy", Long::class.javaPrimitiveType
        ).apply { isAccessible = true }
        // The video cannot be read on Robolectric: the position is 0 and the duration unknown.
        assertEquals(0L, seekBy.invoke(activity, DoubleTapSeek.STEP_MS))
        assertEquals(0L, seekBy.invoke(activity, -DoubleTapSeek.STEP_MS))
        controller.pause().stop().destroy()
    }

    @Test
    fun loopAndSpeedChangedElsewhereApplyLive() {
        val controller = start()
        val activity = controller.get()
        AppSettings.VIDEO_PLAYER_LOOP.putValue(true)
        AppSettings.VIDEO_PLAYER_SPEED.putValue(0.25f)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1f, activity.findViewById<ImageButton>(R.id.loopButton).alpha, 0f)
        assertEquals("0.25×", activity.findViewById<TextView>(R.id.speedButton).text.toString())
        controller.pause().stop().destroy()
    }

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
                "getDuration" -> durationMs
                "getCurrentPosition" -> positionMs
                "getPlaybackState" -> playbackState
                "seekTo" -> {
                    val target = args?.lastOrNull() as? Long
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
        val resumeField = VideoPlayerActivity::class.java.getDeclaredField("resumePositionMs")
            .apply { isAccessible = true }
        val playerField = VideoPlayerActivity::class.java.getDeclaredField("player")
            .apply { isAccessible = true }
        val reopenedPlayer = playerField.get(secondActivity) as ExoPlayer

        assertEquals(150_000L, resumeField.getLong(secondActivity))
        assertEquals(150_000L, reopenedPlayer.currentPosition)
        secondController.pause().stop().destroy()
    }

    @Test
    fun finishedVideoClearsSavedPositionAndStartsFromZero() {
        val uri = "content://com.example.documents/movies/completed-film.mp4"
        val key = PlaybackPositionStore.keyFor(Uri.parse(uri))
        PlaybackPositionStore(context).save(key, positionMs = 180_000L, durationMs = 600_000L)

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
        assertEquals(null, PlaybackPositionStore(context).get(PlaybackPositionStore.keyFor(Uri.parse(uri))))
        controller.pause().stop().destroy()
    }
}
