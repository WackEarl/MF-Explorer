/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import androidx.pdf.viewer.fragment.PdfViewerFragment
import me.zhanghai.android.files.util.logFailure

/**
 * The AndroidX PDF viewer. It shows its own error text for a document it cannot load, such as a
 * damaged file, and asks for the password of an encrypted one where the platform supports that.
 * This only adds the redacted failure log.
 */
class PdfDocumentFragment : PdfViewerFragment() {
    override fun onLoadDocumentError(error: Throwable) {
        error.logFailure(FAILURE_LOG_TAG, "Failure in loading the PDF document")
    }
}

private const val FAILURE_LOG_TAG = "PdfDocumentFragment"
