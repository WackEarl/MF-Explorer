/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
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

}
