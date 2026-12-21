/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.annotation.SuppressLint
import android.util.SparseArray
import android.graphics.RectF
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.PdfFeature
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment
import me.zhanghai.android.files.util.logFailure

/**
 * The AndroidX PDF viewer. It shows its own error text for a document it cannot load, such as a
 * damaged file, and asks for the password of an encrypted one where the platform supports that.
 * This adds the redacted failure log and tells the activity whether the loaded document can be
 * searched, because the library has no search entry of its own: the host has to turn on
 * [isTextSearchActive], which opens the library's search bar.
 *
 * The library's toolbox is not a search entry. It is only the button that sends the document to an
 * app that handles `android.intent.action.ANNOTATE`, so it needs no handling here.
 */
class PdfDocumentFragment : PdfViewerFragment() {
    // The library's own `pdfView` property is restricted API, but the view is handed to this
    // public hook every time the fragment creates it, which includes a recreation on rotation.
    private var documentView: PdfView? = null

    @OptIn(ExperimentalPdfApi::class)
    override fun onPdfViewCreated(pdfView: PdfView) {
        documentView = pdfView
        pdfView.addOnViewportChangedListener(
            object : PdfView.OnViewportChangedListener {
                override fun onViewportChanged(
                    firstVisiblePage: Int,
                    visiblePagesCount: Int,
                    pageLocations: SparseArray<RectF>,
                    zoomLevel: Float
                ) {
                    if (pdfView.pdfDocument != null) {
                        (activity as? PdfViewerActivity)?.onFirstVisiblePageChanged(firstVisiblePage)
                    }
                }
            }
        )
    }

    override fun onDestroyView() {
        documentView = null
        super.onDestroyView()
    }

    /** Scrolls to the 0-based [page]. */
    fun goToPage(page: Int) {
        documentView?.scrollToPage(page)
    }

    // The library marks the feature check as restricted, but it is the only source of truth for
    // what the platform's PDF renderer supports (search needs SDK extension 13).
    @SuppressLint("RestrictedApi")
    override fun onLoadDocumentSuccess(document: PdfDocument) {
        // Called again after a configuration change, when the view is recreated.
        (activity as? PdfViewerActivity)?.onDocumentLoaded(
            isSearchAvailable = document.isFeatureSupported(PdfFeature.SEARCH),
            pageCount = document.pageCount
        )
    }

    override fun onLoadDocumentError(error: Throwable) {
        error.logFailure(FAILURE_LOG_TAG, "Failure in loading the PDF document")
    }
}

private const val FAILURE_LOG_TAG = "PdfDocumentFragment"
