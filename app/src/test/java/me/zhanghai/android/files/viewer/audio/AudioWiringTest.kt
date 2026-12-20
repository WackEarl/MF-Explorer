/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.analytics.AnalyticsListener
import java8.nio.file.Paths
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.EXTERNAL_AUDIO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.INTERNAL_AUDIO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.chooserWithOwnAudioPlayer
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.setOwnAudioPlayerComponent
import me.zhanghai.android.files.util.setOwnVideoPlayerComponent
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.files.viewer.media.isMediaUriAllowedFromOtherApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * How the audio player hangs together with the rest of the app: which intents reach it, what the
 * manifest declares, the settings and the data sources. No sound is played here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioWiringTest {
    private val context = RuntimeEnvironment.getApplication()
    private val ownPlayer = ComponentName(context.packageName, AudioPlayerActivity::class.java.name)

    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private val audioUri: Uri
        get() = Paths.get("/storage/emulated/0/Music/a.mp3").fileProviderUri

    private fun viewIntent(mimeType: String): Intent =
        audioUri.createViewIntent(mimeType.asMimeType())

    @Test
    fun classNamesMatchTheManifest() {
        assertEquals(AudioPlayerActivity::class.java.name, INTERNAL_AUDIO_PLAYER_CLASS_NAME)
        assertEquals(
            "${AudioPlayerActivity::class.java.name}External", EXTERNAL_AUDIO_PLAYER_CLASS_NAME
        )
    }

    @Test
    fun internalAudioOpenTargetsTheOwnPlayer() {
        for (type in listOf("audio/mpeg", "audio/flac", "audio/ogg", "audio/x-wav", "audio/mp4")) {
            val intent = viewIntent(type)
                .setOwnAudioPlayerComponent(type.asMimeType(), withChooser = false)
            assertEquals(type, ownPlayer, intent.component)
        }
    }

    @Test
    fun openWithKeepsTheChooserForAudio() {
        val intent = viewIntent("audio/mpeg")
            .setOwnAudioPlayerComponent("audio/mpeg".asMimeType(), withChooser = true)
        assertNull(intent.component)
    }

    @Test
    fun otherTypesDoNotGoToTheAudioPlayerAndAudioNotToTheVideoPlayer() {
        for (type in listOf("video/mp4", "image/png", "application/pdf", "text/plain")) {
            val intent = viewIntent(type)
                .setOwnAudioPlayerComponent(type.asMimeType(), withChooser = false)
            assertNull(type, intent.component)
        }
        val intent = viewIntent("audio/mpeg")
            .setOwnVideoPlayerComponent("audio/mpeg".asMimeType(), withChooser = false)
        assertNull(intent.component)
    }

    @Test
    fun chooserListsTheOwnPlayerButNotTheAliasForTheOwnProvider() {
        val view = viewIntent("audio/mpeg")
        val chooser = view.chooserWithOwnAudioPlayer(Intent(view).setComponent(ownPlayer))

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.toList()
        assertEquals(
            listOf<Any>(ComponentName(context.packageName, EXTERNAL_AUDIO_PLAYER_CLASS_NAME)),
            excluded
        )
    }

    @Test
    fun manifestResolvesOpeningAudioToThePlayer() {
        val intent = viewIntent("audio/mpeg").setPackage(context.packageName)

        val names = context.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.name }

        assertTrue(names.toString(), EXTERNAL_AUDIO_PLAYER_CLASS_NAME in names)
    }

    @Test
    fun activityIsNotExportedAndTheAliasIs() {
        val pm = context.packageManager
        val activity = pm.getActivityInfo(ownPlayer, 0)
        val alias = pm.getActivityInfo(
            ComponentName(context.packageName, EXTERNAL_AUDIO_PLAYER_CLASS_NAME),
            PackageManager.GET_META_DATA
        )
        assertFalse(activity.exported)
        assertTrue(alias.exported)
        assertEquals(AudioPlayerActivity::class.java.name, alias.targetActivity)
    }

    @Test
    fun serviceIsNotExportedAndIsAMediaPlaybackService() {
        val info = context.packageManager.getServiceInfo(
            ComponentName(context.packageName, AudioPlaybackService::class.java.name), 0
        )
        assertFalse(info.exported)
        assertEquals(
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            info.foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
    }

    @Test
    fun serviceAnswersTheSessionServiceIntentSoThatControllersFindIt() {
        val intent = Intent("androidx.media3.session.MediaSessionService")
            .setPackage(context.packageName)
        val names = context.packageManager.queryIntentServices(intent, 0)
            .map { it.serviceInfo.name }
        assertTrue(names.toString(), AudioPlaybackService::class.java.name in names)
    }

    @Test
    fun manifestDeclaresTheMediaPlaybackPermission() {
        val info = context.packageManager.getPackageInfo(
            context.packageName, PackageManager.GET_PERMISSIONS
        )
        val permissions = info.requestedPermissions.orEmpty().toList()
        assertTrue(permissions.toString(), "android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" in permissions)
    }

    @Test
    fun settingsStartWithTheDefaultsOfTheSpec() {
        assertTrue(Settings.PLAYBACK_REMEMBER_POSITION.valueCompat)
        assertTrue(Settings.AUDIO_PAUSE_ON_HEADPHONES_UNPLUG.valueCompat)
        assertTrue(Settings.AUDIO_FOLDER_COVER.valueCompat)
    }

    @Test
    fun networkFilesKeepTheWifiAwake() {
        val local = AudioMediaItems.create(Uri.parse("content://x/1"), "a.mp3", null, false)
        val network = AudioMediaItems.create(Uri.parse("content://x/2"), "b.mp3", null, true)
        assertEquals(C.WAKE_MODE_LOCAL, AudioMediaItems.wakeModeFor(local))
        assertEquals(C.WAKE_MODE_NETWORK, AudioMediaItems.wakeModeFor(network))
        assertEquals(C.WAKE_MODE_LOCAL, AudioMediaItems.wakeModeFor(null))
    }

    @Test
    fun titleIsTheFileNameWithoutItsLastExtension() {
        assertEquals("Song", AudioMediaItems.titleOf("Song.mp3"))
        assertEquals("a.b", AudioMediaItems.titleOf("a.b.flac"))
        assertEquals(".hidden", AudioMediaItems.titleOf(".hidden"))
        assertEquals("noext", AudioMediaItems.titleOf("noext"))
    }

    @Test
    fun ownFilesAreReadFromThePathAndOtherUrisThroughTheContentResolver() {
        assertTrue(AudioDataSourceFactory.readsFromPath(audioUri))
        assertFalse(AudioDataSourceFactory.readsFromPath(Uri.parse("content://com.example/1")))
        assertFalse(AudioDataSourceFactory.readsFromPath(Uri.parse("file:///sdcard/a.mp3")))
    }

    @Test
    fun otherAppsMayOnlyHandOverContentUrisOfOtherProviders() {
        assertTrue(isMediaUriAllowedFromOtherApp(Uri.parse("content://com.example/1")))
        assertFalse(isMediaUriAllowedFromOtherApp(Uri.parse("file:///sdcard/a.mp3")))
        assertFalse(isMediaUriAllowedFromOtherApp(audioUri))
        assertFalse(isMediaUriAllowedFromOtherApp(Uri.parse("http://example.com/a.mp3")))
    }

    @Test
    fun sessionStateIsSetAndCleared() {
        AudioSessionState.setActiveNow(true)
        assertTrue(AudioSessionState.isActive)
        AudioSessionState.setActiveNow(false)
        assertFalse(AudioSessionState.isActive)
    }

    private val lines = mutableListOf<String>()
    private val eventTime = AnalyticsListener.EventTime(
        0L, Timeline.EMPTY, 0, null, 0L, Timeline.EMPTY, 0, null, 0L, 0L
    )

    @Test
    fun debugLogHasFormatErrorsAndActionsButNoTitlesOrPaths() {
        val log = AudioPlayerDebugLog(
            enabled = { true }, clock = { 5L }, wallClock = { 0L }, sink = { lines += it }
        )
        log.onAudioInputFormatChanged(
            eventTime,
            Format.Builder()
                .setSampleMimeType("audio/mpeg")
                .setCodecs("mp4a.40.2")
                .setContainerMimeType("/storage/emulated/0/Music/Secret Song.mp3")
                .build(),
            null
        )
        log.onPlayerError(
            eventTime,
            PlaybackException(
                "/storage/emulated/0/Music/Secret Song.mp3", null,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
            )
        )
        log.onErrorAction(AudioErrorAction.Retry(2_000L))
        log.onErrorAction(AudioErrorAction.SkipToNext)
        log.onErrorAction(AudioErrorAction.Pause(AudioPauseReason.TOO_MANY_FAILURES))

        val text = lines.joinToString("\n")
        assertTrue(text, "mime=audio/mpeg" in text)
        assertTrue(text, "codecs=mp4a.40.2" in text)
        assertTrue(text, "kind=not_found" in text)
        assertTrue(text, "action=retry delayMs=2000" in text)
        assertTrue(text, "action=skip" in text)
        assertTrue(text, "reason=too_many_failures" in text)
        assertFalse(text, "Secret" in text || "/storage" in text)
    }

    @Test
    fun debugLogWritesNothingWhenTheLogIsOff() {
        val log = AudioPlayerDebugLog(enabled = { false }, sink = { lines += it })
        log.onErrorAction(AudioErrorAction.SkipToNext)
        log.onPlaybackStateChanged(eventTime, Player.STATE_READY)
        assertTrue(lines.isEmpty())
    }
}
