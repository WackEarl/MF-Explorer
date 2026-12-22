/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import android.content.Intent
import android.net.Uri
import java8.nio.file.Path
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the player makes of the intent that starts it, from this app and from another app.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioPlayRequestTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun path(name: String): Path = Paths.get("/storage/emulated/0/Music/$name")

    private fun internalIntent(paths: List<Path>, start: Int, cover: Path? = null): Intent =
        Intent(Intent.ACTION_VIEW).setData(paths[start].fileProviderUri).also {
            AudioPlayRequest.putExtras(it, paths, start, cover)
        }

    @Test
    fun internalStartPlaysTheQueueFromTheTappedFile() {
        val paths = listOf(path("a.mp3"), path("b.mp3"), path("c.mp3"))
        val cover = path("cover.jpg")

        val request = AudioPlayRequest.fromIntent(internalIntent(paths, 1, cover), true)

        request as AudioPlayRequest.Play
        assertEquals(3, request.items.size)
        assertEquals(1, request.startIndex)
        assertEquals(paths[1].fileProviderUri.toString(), request.items[1].mediaId)
        assertEquals("b", AudioMediaItems.fileTitleOf(request.items[1].mediaMetadata))
        assertEquals(cover.fileProviderUri, AudioMediaItems.folderCoverOf(request.items[0].mediaMetadata))
    }

    @Test
    fun internalStartWithoutQueuePlaysTheFileAlone() {
        val intent = Intent(Intent.ACTION_VIEW).setData(path("a.mp3").fileProviderUri)

        val request = AudioPlayRequest.fromIntent(intent, true) as AudioPlayRequest.Play

        assertEquals(1, request.items.size)
        assertEquals(0, request.startIndex)
    }

    @Test
    fun queueWithoutTheTappedFilePlaysTheTappedFileAlone() {
        val intent = Intent(Intent.ACTION_VIEW).setData(path("x.mp3").fileProviderUri)
        AudioPlayRequest.putExtras(intent, listOf(path("a.mp3")), 0, null)

        val request = AudioPlayRequest.fromIntent(intent, true) as AudioPlayRequest.Play

        assertEquals(1, request.items.size)
        assertEquals(path("x.mp3").fileProviderUri.toString(), request.items[0].mediaId)
        assertEquals("x", AudioMediaItems.fileTitleOf(request.items[0].mediaMetadata))
    }

    @Test
    fun internalStartWithoutDataOnlyShowsThePlayer() {
        assertSame(AudioPlayRequest.ShowOnly, AudioPlayRequest.fromIntent(Intent(), true))
    }

    @Test
    fun internalStartWithAnotherSchemeIsRejected() {
        val intent = Intent(Intent.ACTION_VIEW).setData(Uri.parse("http://example.com/a.mp3"))
        assertSame(AudioPlayRequest.Rejected, AudioPlayRequest.fromIntent(intent, true))
    }

    @Test
    fun otherAppMayHandOverAContentUriOfAnotherProvider() {
        val uri = Uri.parse("content://com.example.music/track/7")
        val intent = Intent(Intent.ACTION_VIEW).setData(uri)
            // A queue in the extras means nothing to an app that is not this one.
        AudioPlayRequest.putExtras(intent, listOf(path("a.mp3"), path("b.mp3")), 0, null)

        val request = AudioPlayRequest.fromIntent(intent, false) as AudioPlayRequest.Play

        assertEquals(1, request.items.size)
        assertEquals(uri.toString(), request.items[0].mediaId)
    }

    @Test
    fun otherAppMayNotHandOverAFileUri() {
        val intent = Intent(Intent.ACTION_VIEW).setData(Uri.parse("file:///storage/emulated/0/a.mp3"))
        assertSame(AudioPlayRequest.Rejected, AudioPlayRequest.fromIntent(intent, false))
    }

    @Test
    fun otherAppMayNotReachTheFilesOfThisApp() {
        // The file provider of this app reads any path of this app: not for another app.
        val intent = Intent(Intent.ACTION_VIEW).setData(path("a.mp3").fileProviderUri)
        assertSame(AudioPlayRequest.Rejected, AudioPlayRequest.fromIntent(intent, false))
    }

    @Test
    fun otherAppWithoutDataIsRejected() {
        assertSame(AudioPlayRequest.Rejected, AudioPlayRequest.fromIntent(Intent(), false))
    }

    @Test
    fun garbledQueueDoesNotCrash() {
        val intent = Intent(Intent.ACTION_VIEW).setData(path("a.mp3").fileProviderUri)
        intent.putExtra("${BuildConfig.APPLICATION_ID}.extra.PATH_URI_LIST", "not a list")
        val request = AudioPlayRequest.fromIntent(intent, true)
        assertTrue(request is AudioPlayRequest.Play)
    }

    @Test
    fun coverOfAnotherProviderIsIgnored() {
        val paths = listOf(path("a.mp3"))
        val intent = internalIntent(paths, 0)
        intent.putExtra(
            "me.zhanghai.android.files.viewer.audio.extra.COVER_URI", "content://evil/cover"
        )
        val request = AudioPlayRequest.fromIntent(intent, true) as AudioPlayRequest.Play
        assertNull(AudioMediaItems.folderCoverOf(request.items[0].mediaMetadata))
        assertFalse(request.items.isEmpty())
    }
}
