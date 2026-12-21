/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.Menu
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.EXTERNAL_PDF_VIEWER_CLASS_NAME
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Other apps reach the PDF viewer through its exported alias, and must not get it to show a file
 * that they cannot read themselves. This app starts the viewer through its own component, which
 * is not exported.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerAccessTest {
    private val context = RuntimeEnvironment.getApplication()
    private val ownProviderUri =
        Uri.parse("content://${context.packageName}.file_provider/file%3A%2F%2F%2Fdata%2Fa.pdf")
    private val foreignProviderUri = Uri.parse("content://com.example.provider/doc/1")
    private val fileUri = Uri.parse("file:///storage/emulated/0/a.pdf")
    private val external = ComponentName(context.packageName, EXTERNAL_PDF_VIEWER_CLASS_NAME)
    private val internal = ComponentName(context, PdfViewerActivity::class.java)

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

    private fun started(component: ComponentName, uri: Uri): PdfViewerActivity {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(component)
            .setDataAndType(uri, "application/pdf")
        return Robolectric.buildActivity(PdfViewerActivity::class.java, intent).create().get()
    }

    @Test
    fun anotherAppCannotOpenAFileUri() {
        assertFalse(isPdfDocumentUriAllowedFromOtherApp(fileUri))
    }

    @Test
    fun anotherAppCannotOpenAUriOfThisAppsFileProvider() {
        assertFalse(isPdfDocumentUriAllowedFromOtherApp(ownProviderUri))
    }

    @Test
    fun anotherAppCanOpenAUriOfItsOwnProvider() {
        assertTrue(isPdfDocumentUriAllowedFromOtherApp(foreignProviderUri))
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
        assertTrue(alias.targetActivity == PdfViewerActivity::class.java.name)
    }

    @Test
    fun theSearchAvailabilityIsSavedForARecreatedViewer() {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(internal)
            .setDataAndType(foreignProviderUri, "application/pdf")
        val activity = Robolectric.buildActivity(PdfViewerActivity::class.java, intent).create().get()
        assertNull(activity.supportActionBar!!.subtitle)
        activity.onDocumentLoaded(isSearchAvailable = true, pageCount = 12)
        activity.onFirstVisiblePageChanged(2)
        assertEquals("Page 3 of 12", activity.supportActionBar!!.subtitle.toString())

        val state = android.os.Bundle()
        PdfViewerActivity::class.java
            .getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java)
            .apply { isAccessible = true }
            .invoke(activity, state)

        assertTrue(state.getBoolean("search_available"))

        val restored = Robolectric.buildActivity(PdfViewerActivity::class.java, intent)
            .create(state).get()
        val menu: Menu = restored.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).menu
        restored.onCreateOptionsMenu(menu)
        restored.onPrepareOptionsMenu(menu)

        assertTrue(menu.findItem(R.id.action_search).isVisible)
        assertTrue(menu.findItem(R.id.action_go_to_page).isVisible)
        assertEquals("Page 3 of 12", restored.supportActionBar!!.subtitle.toString())
    }

    @Test
    fun aSinglePageDocumentHasNoGoToPageEntry() {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(internal)
            .setDataAndType(foreignProviderUri, "application/pdf")
        val activity = Robolectric.buildActivity(PdfViewerActivity::class.java, intent).create().get()
        activity.onDocumentLoaded(isSearchAvailable = false, pageCount = 1)
        val menu: Menu = activity.findViewById<androidx.appcompat.widget.Toolbar>(R.id.toolbar).menu
        activity.onCreateOptionsMenu(menu)
        activity.onPrepareOptionsMenu(menu)

        assertFalse(menu.findItem(R.id.action_go_to_page).isVisible)
        assertEquals("Page 1 of 1", activity.supportActionBar!!.subtitle.toString())
    }

    private fun createActivity(state: android.os.Bundle? = null): PdfViewerActivity {
        val intent = Intent(Intent.ACTION_VIEW).setComponent(internal)
            .setDataAndType(foreignProviderUri, "application/pdf")
        val builder = Robolectric.buildActivity(PdfViewerActivity::class.java, intent)
        return (if (state == null) builder.create() else builder.create(state)).get()
    }

    @Test
    fun onlyAFreshStartRestoresTheReadingPosition() {
        val activity = createActivity()
        assertTrue(activity.documentFragment!!.restoresReadingPosition)

        val state = android.os.Bundle()
        PdfViewerActivity::class.java
            .getDeclaredMethod("onSaveInstanceState", android.os.Bundle::class.java)
            .apply { isAccessible = true }
            .invoke(activity, state)
        // After a configuration change the library restores its own position; the fragment of a
        // recreated activity is not asked to restore anything.
        assertFalse(createActivity(state).documentFragment?.restoresReadingPosition ?: false)
    }

    @Test
    fun stoppingBeforeTheDocumentHasShownAnythingSavesNothing() {
        val store = PdfReadingPositionStore.getInstance(RuntimeEnvironment.getApplication())
        store.clear()
        val controller = Robolectric.buildActivity(
            PdfViewerActivity::class.java,
            Intent(Intent.ACTION_VIEW).setComponent(internal)
                .setDataAndType(foreignProviderUri, "application/pdf")
        )
        controller.create().start().resume().pause().stop()

        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(
            PdfReadingPositionStore.PREFS_NAME, android.content.Context.MODE_PRIVATE
        )
        assertTrue(prefs.all.isEmpty())
    }
}
