/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import me.zhanghai.android.files.file.asMimeType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A PDF document opened from inside the app without "Open with" goes to this app's own PDF viewer
 * through an explicit component. "Open with" and every other type keep the implicit intent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OwnPdfViewerComponentTest {
    private val context = RuntimeEnvironment.getApplication()
    private val pdfUri: Uri =
        Uri.parse("content://${context.packageName}.file_provider/storage/emulated/0/Download/a.pdf")
    private val ownPdfViewer =
        ComponentName(context.packageName, "$UPSTREAM_PACKAGE.viewer.pdf.PdfViewerActivity")

    private fun viewIntent(mimeType: String): Intent =
        pdfUri.createViewIntent(mimeType.asMimeType())
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    @Test
    fun internalPdfOpenTargetsTheOwnPdfViewer() {
        val intent = viewIntent("application/pdf")
            .setOwnPdfViewerComponent("application/pdf".asMimeType(), withChooser = false)

        assertEquals(ownPdfViewer, intent.component)
        // The viewer still gets the document and the grants.
        assertEquals(pdfUri, intent.data)
        assertEquals("application/pdf", intent.type)
        assertEquals(
            Intent.FLAG_GRANT_READ_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
        assertEquals(
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }

    @Test
    fun openWithKeepsTheChooserForPdf() {
        val intent = viewIntent("application/pdf")
            .setOwnPdfViewerComponent("application/pdf".asMimeType(), withChooser = true)

        assertNull(intent.component)
    }

    @Test
    fun internalOpenOfOtherTypesStaysImplicit() {
        for (mimeType in listOf("image/jpeg", "text/plain", "video/mp4", "application/zip")) {
            val intent = viewIntent(mimeType)
                .setOwnPdfViewerComponent(mimeType.asMimeType(), withChooser = false)

            assertNull("$mimeType should stay implicit", intent.component)
        }
    }

    companion object {
        private const val UPSTREAM_PACKAGE = "me.zhanghai.android.files"
    }
}
