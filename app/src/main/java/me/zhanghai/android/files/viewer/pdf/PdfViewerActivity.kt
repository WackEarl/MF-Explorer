/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.fragment.app.commitNow
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.PdfViewerActivityBinding
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.showToast

/**
 * Shows a PDF document with the AndroidX PDF viewer.
 *
 * The document comes in as the data of an `ACTION_VIEW` intent, normally a URI of this app's
 * [me.zhanghai.android.files.file.FileProvider], which also serves files from network storages as
 * a seekable file descriptor. The AndroidX viewer reads the file descriptor and renders in an
 * isolated process, so no copy of the file is made here.
 */
class PdfViewerActivity : AppActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The views of androidx.pdf use Material 3 theme attributes that the Material Components
        // themes of this app lack. Fill in only the missing ones, so that Material 3 themes keep
        // their own values.
        theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_PdfViewer, false)

        val uri = intent.pdfDocumentUri
        if (uri == null) {
            showToast(R.string.pdf_viewer_cannot_open)
            finish()
            return
        }

        val binding = PdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        title = intent.extraPath?.fileName?.toString() ?: queryDisplayName(uri)
            ?: getString(R.string.pdf_viewer_title)

        // After a configuration change the restored fragment keeps its document, so only load it
        // for a new activity.
        if (savedInstanceState == null) {
            val fragment = PdfDocumentFragment()
            supportFragmentManager.commitNow {
                replace(R.id.pdfFragmentContainer, fragment, FRAGMENT_TAG)
            }
            fragment.documentUri = uri
        }
    }

    private fun queryDisplayName(uri: Uri): String? =
        try {
            contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotEmpty() } else null
            }
        } catch (e: RuntimeException) {
            e.logFailure(FAILURE_LOG_TAG, "Failure in queryDisplayName")
            null
        }

    companion object {
        private const val FRAGMENT_TAG = "pdf_document_fragment"
    }
}

/**
 * The document to show, or `null` if the intent has none the AndroidX PDF viewer can load. It
 * accepts only `content:` and `file:` URIs and throws for any other scheme.
 */
val Intent.pdfDocumentUri: Uri?
    get() = data?.takeIf {
        it.scheme == ContentResolver.SCHEME_CONTENT || it.scheme == ContentResolver.SCHEME_FILE
    }

private const val FAILURE_LOG_TAG = "PdfViewerActivity"
