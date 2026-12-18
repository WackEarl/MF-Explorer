/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Intent
import android.net.Uri
import android.view.Menu
import android.view.MenuItem
import me.zhanghai.android.files.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The PDF viewer is exported so that other apps can open a PDF with it. Another app must not get
 * it to show a file that the other app cannot read itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerAccessTest {
    private val context = RuntimeEnvironment.getApplication()
    private val ownProviderUri =
        Uri.parse("content://${context.packageName}.file_provider/file%3A%2F%2F%2Fdata%2Fa.pdf")
    private val foreignProviderUri = Uri.parse("content://com.example.provider/doc/1")
    private val fileUri = Uri.parse("file:///storage/emulated/0/a.pdf")

    private val noGrant: (Uri) -> Boolean = { false }
    private val grant: (Uri) -> Boolean = { true }

    @Test
    fun anotherAppCannotOpenAFileUri() {
        assertFalse(isPdfDocumentUriAllowed(fileUri, launchedByThisApp = false, noGrant))
    }

    @Test
    fun anotherAppCannotOpenAUriOfThisAppsFileProviderWithoutAGrant() {
        assertFalse(isPdfDocumentUriAllowed(ownProviderUri, launchedByThisApp = false, noGrant))
    }

    @Test
    fun anotherAppCanOpenAUriOfThisAppsFileProviderItWasGranted() {
        assertTrue(isPdfDocumentUriAllowed(ownProviderUri, launchedByThisApp = false, grant))
    }

    @Test
    fun anotherAppCanOpenAUriOfItsOwnProvider() {
        assertTrue(isPdfDocumentUriAllowed(foreignProviderUri, launchedByThisApp = false, noGrant))
    }

    @Test
    fun thisAppCanOpenFileAndOwnProviderUris() {
        assertTrue(isPdfDocumentUriAllowed(fileUri, launchedByThisApp = true, noGrant))
        assertTrue(isPdfDocumentUriAllowed(ownProviderUri, launchedByThisApp = true, noGrant))
    }

    @Test
    fun aCallFromOutsideTheAppWithAFileUriFinishesTheViewer() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(fileUri, "application/pdf")

        // Robolectric does not start the activity as this app, like a call from another app.
        val activity = Robolectric.buildActivity(PdfViewerActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
    }

    @Test
    fun theSearchAvailabilityIsSavedForARecreatedViewer() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(Uri.parse("content://com.example.provider/doc/1"), "application/pdf")
        val activity = Robolectric.buildActivity(PdfViewerActivity::class.java, intent).create().get()
        activity.onDocumentLoaded(isSearchAvailable = true)

        val state = android.os.Bundle()
        PdfViewerActivity::class.java
            .getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java)
            .apply { isAccessible = true }
            .invoke(activity, state)

        assertTrue(state.getBoolean("search_available"))

        // A new activity with the saved state, before the library reports the document again.
        val restored = Robolectric.buildActivity(PdfViewerActivity::class.java, intent)
            .create(state).get()
        val menu: Menu = restored.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).menu
        restored.onCreateOptionsMenu(menu)
        restored.onPrepareOptionsMenu(menu)

        assertTrue(menu.findItem(R.id.action_search).isVisible)
    }
}
