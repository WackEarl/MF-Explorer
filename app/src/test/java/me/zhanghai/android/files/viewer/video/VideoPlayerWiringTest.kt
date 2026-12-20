/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.setOwnVideoPlayerComponent
import java8.nio.file.Path
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import me.zhanghai.android.files.viewer.media.PathDataSource
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Opening a video inside the app goes to the own player through an explicit component, "Open with"
 * keeps the chooser, and the manifest lets other apps hand over a video too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VideoPlayerWiringTest {
    private val context = RuntimeEnvironment.getApplication()
    private val provider = "${context.packageName}.file_provider"
    // Made like Path.fileProviderUri does: the URI of the file is the path of the content URI.
    private val videoUri: Uri = Uri.Builder()
        .scheme("content")
        .authority(provider)
        .path(Uri.encode("file:///storage/emulated/0/Movies/a.mp4"))
        .build()
    private val ownPlayer =
        ComponentName(context.packageName, VideoPlayerActivity::class.java.name)

    private fun viewIntent(mimeType: String, uri: Uri = videoUri): Intent =
        uri.createViewIntent(mimeType.asMimeType())

    @Test
    fun internalVideoOpenTargetsTheOwnPlayer() {
        val intent = viewIntent("video/mp4")
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            .setOwnVideoPlayerComponent("video/mp4".asMimeType(), withChooser = false)

        assertEquals(ownPlayer, intent.component)
        // The player still gets the video and the grants.
        assertEquals(videoUri, intent.data)
        assertEquals("video/mp4", intent.type)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }

    @Test
    fun openWithKeepsTheChooserForVideos() {
        val intent = viewIntent("video/mp4")
            .setOwnVideoPlayerComponent("video/mp4".asMimeType(), withChooser = true)

        assertNull(intent.component)
    }

    @Test
    fun otherTypesDoNotGoToThePlayer() {
        for (type in listOf("image/png", "application/pdf", "audio/mpeg", "text/plain")) {
            val intent = viewIntent(type)
                .setOwnVideoPlayerComponent(type.asMimeType(), withChooser = false)

            assertNull(type, intent.component)
        }
    }

    @Test
    fun otherVideoTypesGoToThePlayerToo() {
        for (type in listOf("video/x-matroska", "video/webm", "video/3gpp", "video/quicktime")) {
            val intent = viewIntent(type)
                .setOwnVideoPlayerComponent(type.asMimeType(), withChooser = false)

            assertEquals(type, ownPlayer, intent.component)
        }
    }

    @Test
    fun manifestResolvesOpeningAVideoToThePlayer() {
        val intent = viewIntent("video/mp4").setPackage(context.packageName)

        val names = context.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.name }

        assertTrue(names.toString(), EXTERNAL_VIDEO_PLAYER_CLASS_NAME in names)
    }

    @Test
    fun playerIsExportedAndHandlesRotationItself() {
        val activity = context.packageManager.getActivityInfo(ownPlayer, 0)
        val alias = context.packageManager.getActivityInfo(
            ComponentName(context.packageName, EXTERNAL_VIDEO_PLAYER_CLASS_NAME), 0
        )

        assertFalse(activity.exported)
        assertTrue(alias.exported)
        val handled = ActivityInfo.CONFIG_ORIENTATION or ActivityInfo.CONFIG_SCREEN_SIZE or
            ActivityInfo.CONFIG_SMALLEST_SCREEN_SIZE or ActivityInfo.CONFIG_SCREEN_LAYOUT
        assertEquals(handled, activity.configChanges and handled)
    }

    private val somePath: Path =
        Proxy.newProxyInstance(Path::class.java.classLoader, arrayOf(Path::class.java)) { _, method, _ ->
            throw UnsupportedOperationException(method.name)
        } as Path

    @Test
    fun onlyContentAndFileUrisAreVideos() {
        for (uri in listOf(
            videoUri.toString(),
            "content://com.example.provider/video/1",
            "file:///storage/emulated/0/a.mp4"
        )) {
            assertNotNull(
                uri, VideoSource.fromIntent(viewIntent("video/mp4", Uri.parse(uri))) { somePath }
            )
        }
        for (uri in listOf("https://example.com/a.mp4", "ftp://example.com/a.mp4", "/a.mp4")) {
            assertNull(
                uri, VideoSource.fromIntent(viewIntent("video/mp4", Uri.parse(uri))) { somePath }
            )
        }
        assertNull(VideoSource.fromIntent(Intent(Intent.ACTION_VIEW).setType("video/mp4")))
    }

    @Test
    fun aUriOfThisAppsFileProviderIsReadFromItsPathAndAnyOtherThroughTheResolver() {
        val own = VideoSource.fromIntent(viewIntent("video/mp4")) { somePath }!!
        val foreign = VideoSource.fromIntent(
            viewIntent("video/mp4", Uri.parse("content://com.example.provider/video/1"))
        ) { throw AssertionError("a foreign URI has no path to resolve") }!!

        assertTrue(own.dataSourceFactory(context) is PathDataSource.Factory)
        assertFalse(foreign.dataSourceFactory(context) is PathDataSource.Factory)
    }

    @Test
    fun aUriOfTheFileProviderThatHasNoPathFailsWhenOpenedInsteadOfCrashing() {
        // The path is resolved when the video is opened, on the loading thread, not before.
        for (failure in listOf(
            IllegalArgumentException("no scheme"),
            java8.nio.file.FileSystemNotFoundException("no provider")
        )) {
            val source = VideoSource.fromIntent(viewIntent("video/mp4")) { throw failure }!!
            val dataSource = source.dataSourceFactory(context).createDataSource()
            try {
                dataSource.open(androidx.media3.datasource.DataSpec(videoUri))
                org.junit.Assert.fail("Expected the failure of the path")
            } catch (e: androidx.media3.datasource.DataSourceException) {
                assertEquals(failure.javaClass.name, failure.javaClass, e.cause!!.javaClass)
            }
        }
    }

    @Test
    fun thePathOfAUriOfThisAppsFileProviderIsNotResolvedBeforeTheVideoIsOpened() {
        var resolved = 0
        val source = VideoSource.fromIntent(viewIntent("video/mp4")) {
            resolved++
            somePath
        }!!

        assertEquals(0, resolved)
        source.title(context)
        assertEquals("starting the player resolves no path", 0, resolved)
        try {
            source.dataSourceFactory(context).createDataSource()
                .open(androidx.media3.datasource.DataSpec(videoUri))
        } catch (e: Exception) {
            // The proxy path cannot open a channel.
        }
        assertEquals(1, resolved)
    }

    @Test
    fun aUriOfThisAppsFileProviderIsReadThroughTheResolverWhenTheDirectPathIsNotAllowed() {
        val source = VideoSource.fromIntent(
            viewIntent("video/mp4"), allowDirectPath = false
        ) { throw AssertionError("must not resolve the path") }!!

        assertFalse(source.dataSourceFactory(context) is PathDataSource.Factory)
    }

    @Test
    fun anotherAppCannotOpenAFileUri() {
        assertFalse(isVideoUriAllowedFromOtherApp(Uri.parse("file:///storage/emulated/0/a.mp4")))
        assertTrue(isVideoUriAllowedFromOtherApp(Uri.parse("content://com.example.provider/video/1")))
    }

    @Test
    fun theMediaItemKeepsTheTypeUnlessItIsAWildcard() {
        val typed = VideoSource.fromIntent(viewIntent("video/x-matroska")) { somePath }!!
        val wildcard = VideoSource.fromIntent(viewIntent("video/*")) { somePath }!!

        assertEquals("video/x-matroska", typed.mediaItem().localConfiguration!!.mimeType)
        assertNull(wildcard.mediaItem().localConfiguration!!.mimeType)
        assertEquals(videoUri, typed.mediaItem().localConfiguration!!.uri)
    }

    @Test
    fun viewIntentForOpenWithCarriesTheVideoAndAReadGrant() {
        val intent = VideoSource.fromIntent(viewIntent("video/mp4")) { somePath }!!.viewIntent()

        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals(videoUri, intent.data)
        assertEquals("video/mp4", intent.type)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }

    @Test
    fun onlyUrisOfThisAppsFileProviderAreRecognizedAsOwn() {
        assertTrue(videoUri.isFileProviderUri)
        assertFalse(Uri.parse("content://com.example.provider/a").isFileProviderUri)
        assertFalse(Uri.parse("file:///$provider/a").isFileProviderUri)
        assertFalse(Uri.parse("content://${provider}x/a").isFileProviderUri)
    }
}
