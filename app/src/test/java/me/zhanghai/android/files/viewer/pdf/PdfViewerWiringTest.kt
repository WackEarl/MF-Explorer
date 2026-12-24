/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.view.MenuInflater
import androidx.appcompat.view.menu.MenuBuilder
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The AndroidX PDF viewer accepts only `content:` and `file:` URIs and throws for any other
 * scheme, so the activity must reject the rest before it hands the URI over.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerWiringTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun viewIntent(uri: String?): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            if (uri != null) {
                setDataAndType(Uri.parse(uri), "application/pdf")
            } else {
                type = "application/pdf"
            }
        }

    @Test
    fun contentAndFileUrisAreDocuments() {
        for (uri in listOf(
            "content://${context.packageName}.file_provider/storage/emulated/0/a.pdf",
            "content://com.example.provider/doc/1",
            "file:///storage/emulated/0/a.pdf"
        )) {
            assertEquals(uri, Uri.parse(uri), viewIntent(uri).pdfDocumentUri)
        }
    }

    @Test
    fun otherSchemesAndNoDataAreNotDocuments() {
        for (uri in listOf("https://example.com/a.pdf", "ftp://example.com/a.pdf", "/a.pdf")) {
            assertNull(uri, viewIntent(uri).pdfDocumentUri)
        }
        assertNull(viewIntent(null).pdfDocumentUri)
    }

    @Test
    fun manifestResolvesOpeningAPdfToThePdfViewer() {
        val intent = viewIntent(
            "content://${context.packageName}.file_provider/storage/emulated/0/a.pdf"
        ).setPackage(context.packageName)

        val names = context.packageManager.queryIntentActivities(intent, 0)
            .map { it.activityInfo.name }

        // "Save as" matches every type as well.
        assertTrue(names.toString(), "me.zhanghai.android.files.viewer.pdf.PdfViewerActivityExternal" in names)
    }

    /**
     * The viewer reads the document in a service of the library, which the manifest merger must
     * bring in. Without it the viewer would load forever.
     */
    @Test
    fun libraryDocumentServiceIsMergedIntoTheManifest() {
        val service = context.packageManager.getServiceInfo(
            ComponentName(context.packageName, "androidx.pdf.service.PdfDocumentServiceImpl"), 0
        )

        assertNotNull(service)
        assertFalse(service.exported)
    }

    @Test
    fun pdfViewerActivityIsExportedForOtherApps() {
        val alias = context.packageManager.getActivityInfo(
            ComponentName(
                context.packageName,
                "me.zhanghai.android.files.viewer.pdf.PdfViewerActivityExternal"
            ), 0
        )

        assertTrue(alias.exported)
    }

    @Test
    fun searchIsHiddenUntilTheDocumentSupportsIt() {
        val menu = MenuBuilder(context)
        MenuInflater(context).inflate(R.menu.pdf_viewer, menu)

        // The library has no search entry, and searching needs SDK extension 13, so the activity
        // shows this item only after the loaded document reports that it can be searched.
        assertFalse(menu.findItem(R.id.action_search).isVisible)
        // Going to a page needs a loaded document with more than one page.
        assertFalse(menu.findItem(R.id.action_go_to_page).isVisible)
        assertTrue(menu.findItem(R.id.action_open_with).isVisible)
    }

    @Test
    fun openWithOffersEveryPdfAppExceptTheOwnViewer() {
        val uri = Uri.parse(
            "content://${context.packageName}.file_provider/storage/emulated/0/a.pdf"
        )
        val ownViewer = ComponentName(context.packageName, PdfViewerActivity::class.java.name)

        val chooser = uri.createOpenPdfWithIntent(ownViewer)

        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        @Suppress("DEPRECATION")
        val target = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
        assertEquals(Intent.ACTION_VIEW, target.action)
        assertEquals(uri, target.data)
        assertEquals("application/pdf", target.type)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            target.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        // The implicit target must stay implicit, or the chooser would not list other apps.
        assertNull(target.component)
        @Suppress("DEPRECATION")
        val excluded = chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!
        assertEquals(listOf<Any>(ownViewer), excluded.toList())
    }
}
