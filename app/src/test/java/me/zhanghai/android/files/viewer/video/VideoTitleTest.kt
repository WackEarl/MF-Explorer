/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import java8.nio.file.Paths
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.provider.FileSystemProviders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VideoTitleTest {
    @Before
    fun setUp() {
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    private fun assertLocalFileName(name: String) {
        val uri = Paths.get("/storage/emulated/0/Movies/$name").fileProviderUri
        assertEquals(name, fileProviderDisplayName(uri))
    }

    // Wraps an inner address the way fileProviderUri does.
    private fun providerUri(address: String): Uri =
        Uri.Builder()
            .scheme(ContentResolver.SCHEME_CONTENT)
            .authority(BuildConfig.FILE_PROVIDER_AUTHORITY)
            .path(Uri.encode(address))
            .build()

    @Test
    fun aSpaceIsShownAsASpace() {
        assertLocalFileName("Mountain Sunrise.mp4")
    }

    @Test
    fun aNonAsciiNameIsDecoded() {
        assertLocalFileName("Käse.mp4")
    }

    @Test
    fun aPercentSignIsKept() {
        assertLocalFileName("100%.mp4")
    }

    @Test
    fun aLiteralEscapeInTheNameIsDecodedOnlyOnce() {
        assertLocalFileName("a%20b.mp4")
    }

    @Test
    fun uriDelimitersInTheNameAreKept() {
        assertLocalFileName("a#b?c+d.mp4")
    }

    @Test
    fun theQueryOfAnNfsAddressIsNotShown() {
        val uri = providerUri("nfs://host/dir/a%20b.mp4?export=%2Fvol")
        assertEquals("a b.mp4", fileProviderDisplayName(uri))
    }

    @Test
    fun anArchiveEntryIsNamedFromTheQuery() {
        val uri = providerUri(
            "archive:///file%3A%2F%2F%2Fdata%2Fvideos.zip?/dir/a%20b.mp4"
        )
        assertEquals("a b.mp4", fileProviderDisplayName(uri))
    }

    @Test
    fun aDocumentIsNamedFromTheQuery() {
        val uri = providerUri(
            "document:///content%3A%2F%2Fcom.example%2Ftree%2Froot?/dir/a%20b.mp4"
        )
        assertEquals("a b.mp4", fileProviderDisplayName(uri))
    }

    @Test
    fun anAddressWithoutANameHasNone() {
        assertNull(fileProviderDisplayName(providerUri("file:///")))
        assertNull(fileProviderDisplayName(providerUri("archive:///file%3A%2F%2F%2Fa.zip")))
    }
}
