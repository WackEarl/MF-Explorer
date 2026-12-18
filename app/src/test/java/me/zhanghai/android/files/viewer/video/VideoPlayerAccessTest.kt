/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Other apps reach the video player through its exported alias, and must not get it to play a
 * file that they cannot read themselves. This app starts the player through its own component,
 * which is not exported.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerAccessTest {
    private val context = RuntimeEnvironment.getApplication()
    private val ownProviderUri =
        Uri.parse("content://${context.packageName}.file_provider/file%3A%2F%2F%2Fdata%2Fa.mp4")
    private val foreignProviderUri = Uri.parse("content://com.example.provider/video/1")
    private val fileUri = Uri.parse("file:///storage/emulated/0/a.mp4")
    private val external = ComponentName(context.packageName, EXTERNAL_VIDEO_PLAYER_CLASS_NAME)
    private val internal = ComponentName(context, VideoPlayerActivity::class.java)

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
    }

    private fun started(component: ComponentName, uri: Uri): VideoPlayerActivity {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(component)
            .setDataAndType(uri, "video/mp4")
        return Robolectric.buildActivity(VideoPlayerActivity::class.java, intent).create().get()
    }

    @Test
    fun anotherAppCannotOpenAUriOfThisAppsFileProvider() {
        assertFalse(isVideoUriAllowedFromOtherApp(ownProviderUri))
    }

    @Test
    fun theExportedAliasRefusesAFileUri() {
        assertTrue(started(external, fileUri).isFinishing)
    }

    @Test
    fun theExportedAliasRefusesAUriOfThisAppsFileProvider() {
        assertTrue(started(external, ownProviderUri).isFinishing)
    }

    @Test
    fun theExportedAliasOpensAUriOfAnotherAppsProvider() {
        assertFalse(started(external, foreignProviderUri).isFinishing)
    }

    @Test
    fun theInternalComponentIsTrustedForOwnProviderAndFileUris() {
        assertFalse(started(internal, ownProviderUri).isFinishing)
        assertFalse(started(internal, fileUri).isFinishing)
    }

    @Test
    fun theInternalComponentsAreNotExportedAndTheAliasIs() {
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(internal, 0).exported)
        val alias = pm.getActivityInfo(external, PackageManager.GET_META_DATA)
        assertTrue(alias.exported)
        assertTrue(alias.targetActivity == VideoPlayerActivity::class.java.name)
    }
}
