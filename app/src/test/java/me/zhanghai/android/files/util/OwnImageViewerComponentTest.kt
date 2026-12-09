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
 * Tapping an image in the file list sent an implicit `ACTION_VIEW image` intent. It matches this
 * app's image viewer and "Save as" activity, and the same activities of upstream Material Files,
 * so with both apps installed the system showed a chooser with several entries all labelled
 * "MF Explorer". Images opened from inside the app without "Open with" now go to this app's own
 * image viewer through an explicit component.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OwnImageViewerComponentTest {
    private val context = RuntimeEnvironment.getApplication()
    private val imageUri: Uri =
        Uri.parse("content://${context.packageName}.file_provider/storage/emulated/0/Download/a.jpg")
    private val ownImageViewer =
        ComponentName(context.packageName, "$UPSTREAM_PACKAGE.viewer.image.ImageViewerActivity")

    private fun viewIntent(mimeType: String): Intent =
        imageUri.createViewIntent(mimeType.asMimeType())
            .addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)

    @Test
    fun internalImageOpenTargetsTheOwnImageViewer() {
        val intent = viewIntent("image/jpeg")
            .setOwnImageViewerComponent("image/jpeg".asMimeType(), withChooser = false)

        assertEquals(ownImageViewer, intent.component)
        // The viewer still gets the image and the write grant.
        assertEquals(imageUri, intent.data)
        assertEquals("image/jpeg", intent.type)
        assertEquals(
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        )
    }

    @Test
    fun openWithKeepsTheChooserForImages() {
        val intent = viewIntent("image/png")
            .setOwnImageViewerComponent("image/png".asMimeType(), withChooser = true)

        assertNull(intent.component)
    }

    @Test
    fun internalOpenOfOtherTypesStaysImplicit() {
        for (mimeType in listOf("application/pdf", "text/plain", "video/mp4")) {
            val intent = viewIntent(mimeType)
                .setOwnImageViewerComponent(mimeType.asMimeType(), withChooser = false)

            assertNull("$mimeType should stay implicit", intent.component)
        }
    }

    companion object {
        private const val UPSTREAM_PACKAGE = "me.zhanghai.android.files"
    }
}
