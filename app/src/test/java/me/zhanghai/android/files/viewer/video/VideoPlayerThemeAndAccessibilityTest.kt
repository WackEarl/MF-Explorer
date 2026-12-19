/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.Intent
import android.net.Uri
import android.widget.ImageButton
import android.widget.TextView
import androidx.core.view.ViewCompat
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings as AppSettings
import me.zhanghai.android.files.util.getColorByAttr
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Active controls of the video player are highlighted in a colour of the theme, which
 * comes from the brand palette, and the loop and A-B buttons tell accessibility services whether
 * they are on.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerThemeAndAccessibilityTest {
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
    }

    private fun start() = Robolectric.buildActivity(
        VideoPlayerActivity::class.java,
        Intent(context, VideoPlayerActivity::class.java).setAction(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://com.example.documents/nonexistent/clip.mp4"), "video/mp4")
    ).create().start().resume().visible()

    private fun checkHighlightFollowsTheTheme() {
        val controller = start()
        val activity = controller.get()
        val primary = activity.getColorByAttr(R.attr.colorVideoPlayerActive)
        assertNotEquals("the theme defines the highlight colour", 0, primary)
        assertNotEquals("the highlight is not the amber it replaces", 0xFFFFD54F.toInt(), primary)

        val loop = activity.findViewById<ImageButton>(R.id.loopButton)
        loop.performClick()
        assertEquals("loop highlight", primary, loop.colorFilter?.let { loopColor(loop) })

        val ab = activity.findViewById<TextView>(R.id.abButton)
        ab.performClick()
        assertEquals("A-B highlight", primary, ab.currentTextColor)
        controller.pause().stop().destroy()
    }

    private fun loopColor(loop: ImageButton): Int {
        val filter = loop.colorFilter as android.graphics.PorterDuffColorFilter
        val field = android.graphics.PorterDuffColorFilter::class.java.getDeclaredField("mColor")
        field.isAccessible = true
        return field.getInt(filter)
    }

    @Test
    @Config(sdk = [35], qualifiers = "notnight")
    fun activeControlsUseTheBrandHighlightInLightMode() = checkHighlightFollowsTheTheme()

    @Test
    @Config(sdk = [35], qualifiers = "night")
    fun activeControlsUseTheBrandHighlightInDarkMode() = checkHighlightFollowsTheTheme()

    @Test
    fun loopButtonAnnouncesWhetherTheLoopIsOn() {
        val controller = start()
        val loop = controller.get().findViewById<ImageButton>(R.id.loopButton)
        val off = context.getString(R.string.video_player_state_off)
        val on = context.getString(R.string.video_player_state_on)

        assertEquals(off, ViewCompat.getStateDescription(loop)?.toString())
        loop.performClick()
        assertEquals(on, ViewCompat.getStateDescription(loop)?.toString())
        loop.performClick()
        assertEquals(off, ViewCompat.getStateDescription(loop)?.toString())
        controller.pause().stop().destroy()
    }

    @Test
    fun abButtonAnnouncesItsPhase() {
        val controller = start()
        val ab = controller.get().findViewById<TextView>(R.id.abButton)

        assertEquals(
            context.getString(R.string.video_player_state_off),
            ViewCompat.getStateDescription(ab)?.toString()
        )
        ab.performClick()
        assertEquals(
            context.getString(R.string.video_player_ab_state_a_set),
            ViewCompat.getStateDescription(ab)?.toString()
        )
        controller.pause().stop().destroy()
    }

}
