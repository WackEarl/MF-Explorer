/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.saveas

import android.content.Intent
import android.net.Uri
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.saveAsPath
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Save as is exported, so the file to copy comes from another app. That app must not get this app
 * to copy a file that it cannot read itself, using this app's access to its own files and to all
 * files.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SaveAsAccessTest {
    private val privateFileUri = Uri.parse(
        "file:///data/data/${RuntimeEnvironment.getApplication().packageName}/shared_prefs/x.xml"
    )
    private val ownProviderUri =
        Uri.parse("content://${BuildConfig.FILE_PROVIDER_AUTHORITY}/file%3A%2F%2F%2Fdata%2Fa")
    private val foreignProviderUri = Uri.parse("content://com.example.provider/doc/1")

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
    }

    @Test
    fun aFileUriToViewIsRefused() {
        assertNull(Intent(Intent.ACTION_VIEW, privateFileUri).saveAsPath)
    }

    @Test
    fun aFileUriToSendIsRefused() {
        val intent = Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, privateFileUri)
        assertNull(intent.saveAsPath)
    }

    @Test
    fun aUriWithoutASchemeIsRefused() {
        assertNull(Intent(Intent.ACTION_VIEW, Uri.parse("/data/x")).saveAsPath)
    }

    @Test
    fun aUriOfThisAppsFileProviderIsRefused() {
        assertNull(Intent(Intent.ACTION_VIEW, ownProviderUri).saveAsPath)
    }

    @Test
    fun aUriOfAnotherAppsProviderIsAccepted() {
        assertNotNull(Intent(Intent.ACTION_VIEW, foreignProviderUri).saveAsPath)
    }
}
