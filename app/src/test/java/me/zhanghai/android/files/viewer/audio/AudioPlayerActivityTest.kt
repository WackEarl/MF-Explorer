/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Intent
import android.net.Uri
import android.view.View
import android.widget.TextView
import androidx.core.view.ViewCompat
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.EXTERNAL_AUDIO_PLAYER_CLASS_NAME
import org.junit.After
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
import org.robolectric.annotation.Config

/**
 * The screen of the player on Robolectric: it inflates, and an intent that the player must not
 * play ends it instead of crashing. Sound is not covered: Robolectric has no audio output.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AudioPlayerActivityTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        // AppProvider sets the application at startup, together with initializers this test
        // does not need.
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        AudioSessionState.setActiveNow(false)
    }

    @After
    fun tearDown() {
        AudioSessionState.setActiveNow(false)
    }

    private fun intent(uri: Uri?, external: Boolean = false): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setClassName(
                context.packageName,
                if (external) EXTERNAL_AUDIO_PLAYER_CLASS_NAME
                else AudioPlayerActivity::class.java.name
            )
            if (uri != null) {
                setDataAndType(uri, "audio/mpeg")
            }
        }

    private fun start(intent: Intent) =
        Robolectric.buildActivity(AudioPlayerActivity::class.java, intent)
            .create()

    @Test
    fun inflatesWithAllControls() {
        val controller = start(intent(Paths.get("/storage/emulated/0/Music/a.mp3").fileProviderUri))
        val activity = controller.get()

        for (id in listOf(
            R.id.coverImage, R.id.titleText, R.id.seekBar, R.id.playPauseButton, R.id.previousButton,
            R.id.nextButton, R.id.shuffleButton, R.id.repeatButton, R.id.speedButton
        )) {
            assertNotNull(activity.findViewById<View>(id))
        }
        assertEquals("1×", activity.findViewById<TextView>(R.id.speedButton).text.toString())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun controlButtonsHaveNamesForTalkBack() {
        val controller = start(intent(Paths.get("/storage/emulated/0/Music/a.mp3").fileProviderUri))
        val activity = controller.get()
        for (id in listOf(
            R.id.playPauseButton, R.id.previousButton, R.id.nextButton, R.id.shuffleButton,
            R.id.repeatButton, R.id.speedButton
        )) {
            val view = activity.findViewById<View>(id)
            assertTrue(id.toString(), !view.contentDescription.isNullOrEmpty())
        }
    }

    @Test
    fun shuffleAndRepeatSayTheirStateWithoutChangingTheirName() {
        val controller = start(intent(Paths.get("/storage/emulated/0/Music/a.mp3").fileProviderUri))
        val activity = controller.get()
        val shuffle = activity.findViewById<View>(R.id.shuffleButton)
        val repeat = activity.findViewById<View>(R.id.repeatButton)

        // The controller is not connected yet: both are off.
        assertEquals("Off", ViewCompat.getStateDescription(shuffle)?.toString())
        assertEquals("Repeat off", ViewCompat.getStateDescription(repeat)?.toString())
        assertEquals("Shuffle", shuffle.contentDescription.toString())
        assertEquals("Repeat", repeat.contentDescription.toString())
    }

    @Test
    fun fileUriFromAnotherAppEndsThePlayer() {
        val controller = start(intent(Uri.parse("file:///storage/emulated/0/a.mp3"), external = false)
            .setClassName(context.packageName, EXTERNAL_AUDIO_PLAYER_CLASS_NAME))
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun ownProviderUriFromAnotherAppEndsThePlayer() {
        val uri = Paths.get("/storage/emulated/0/Music/a.mp3").fileProviderUri
        val controller = start(intent(uri, external = true))
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun intentWithoutUriFromAnotherAppEndsThePlayer() {
        val controller = start(intent(null, external = true))
        assertTrue(controller.get().isFinishing)
    }

    @Test
    fun foreignContentUriFromAnotherAppIsAccepted() {
        val controller = start(intent(Uri.parse("content://com.example.music/track/1"), external = true))
        assertFalse(controller.get().isFinishing)
    }
}
