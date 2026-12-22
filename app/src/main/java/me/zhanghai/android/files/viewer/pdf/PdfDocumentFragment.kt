/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.annotation.SuppressLint
import android.graphics.RectF
import android.os.Bundle
import android.util.SparseArray
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.PdfDocument
import androidx.pdf.PdfFeature
import androidx.pdf.PdfPoint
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
 * It also reports the page in view for the page indicator, scrolls to a page on request, and saves
 * and restores the reading position of the document with [PdfReadingPositionStore].
 *
 * The library's toolbox is not a search entry. It is only the button that sends the document to an
 * app that handles `android.intent.action.ANNOTATE`, so it needs no handling here.
 */
class PdfDocumentFragment : PdfViewerFragment() {
    // The library's own `pdfView` property is restricted API, but the view is handed to this
    // public hook every time the fragment creates it, which includes a recreation on rotation.
    private var documentView: PdfView? = null

    // The zoom per pixel of view width the viewer chose by itself when it showed the document,
    // which the saved zoom is relative to. The library scales its zoom with the width of the view,
    // which a rotation changes, so only this width-neutral value stays valid. Zero until the first
    // content has shown; kept across a configuration change, when the viewer comes back with its
    // own restored zoom.
    private var initialZoomPerWidth = 0f

    /**
     * Whether to scroll to the saved reading position once the document shows its first content.
     * Only a fresh start of the activity asks for it: after a configuration change the library
     * restores its own position. It is used up by the first content.
     */
    var restoresReadingPosition = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        initialZoomPerWidth = savedInstanceState?.getFloat(STATE_INITIAL_ZOOM) ?: 0f
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putFloat(STATE_INITIAL_ZOOM, initialZoomPerWidth)
    }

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
                        (activity as? PdfViewerActivity)?.onCurrentPageChanged(
                            currentPage(pdfView, firstVisiblePage, pageLocations)
                        )
                    }
                }
            }
        )
        // The library calls onLoadDocumentSuccess before it gives the document to the view, so the
        // view can only be positioned once it has shown its first content.
        pdfView.addOnFirstContentLoadListener { onFirstContentLoad(pdfView) }
    }

    override fun onDestroyView() {
        documentView = null
        super.onDestroyView()
    }

    /** Scrolls to the 0-based [page]. */
    fun goToPage(page: Int) {
        documentView?.scrollToPage(page)
    }

    private fun onFirstContentLoad(view: PdfView) {
        if (initialZoomPerWidth <= 0f) {
            initialZoomPerWidth = PdfZoom.perWidth(view.zoom, view.width)
        }
        if (restoresReadingPosition) {
            restoresReadingPosition = false
            restoreReadingPosition(view)
        }
    }

    private fun restoreReadingPosition(view: PdfView) {
        runCatching {
            val key = documentUri?.let { PdfReadingPositionStore.keyFor(it) }
            val document = view.pdfDocument
            // Someone who has already scrolled or zoomed has taken over; leave them alone.
            if (key != null && document != null &&
                view.gestureState == PdfView.GESTURE_STATE_IDLE
            ) {
                applyReadingPosition(
                    view, PdfReadingPositionStore.getInstance(requireContext()), key,
                    document.pageCount, initialZoomPerWidth
                )
            }
        }.onFailure { it.logFailure(FAILURE_LOG_TAG, "Failure in restoring the reading position") }
    }

    /**
     * Saves where the reader is, or forgets the document if the reader is at its start with the
     * initial zoom. Does nothing before the document has shown its first content, or if the view
     * shows no page at its centre.
     */
    fun saveReadingPosition() {
        runCatching {
            val view = documentView
            val key = documentUri?.let { PdfReadingPositionStore.keyFor(it) }
            val document = view?.pdfDocument
            if (view != null && key != null && document != null) {
                storeReadingPosition(
                    view, PdfReadingPositionStore.getInstance(requireContext()), key,
                    document.pageCount, initialZoomPerWidth
                )
            }
        }.onFailure { it.logFailure(FAILURE_LOG_TAG, "Failure in saving the reading position") }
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

    private companion object {
        const val STATE_INITIAL_ZOOM = "initial_zoom_per_width"
    }
}

private const val FAILURE_LOG_TAG = "PdfDocumentFragment"

/**
 * The page the reader is on: the one at the centre of the view, which is also the one the saved
 * reading position and a jump to a page put there. The library's first visible page counts a strip
 * of the page above, so it is only the fallback while no page location is known.
 */
private fun currentPage(view: PdfView, firstVisiblePage: Int, pageLocations: SparseArray<RectF>): Int {
    val size = pageLocations.size()
    val pages = IntArray(size) { pageLocations.keyAt(it) }
    val tops = FloatArray(size) { pageLocations.valueAt(it).top }
    val bottoms = FloatArray(size) { pageLocations.valueAt(it).bottom }
    return pageAtViewCenter(pages, tops, bottoms, view.height.toFloat()) ?: firstVisiblePage
}

/**
 * Scrolls [view] to the position saved for [key] and sets the zoom relative to [initialZoomPerWidth]. A
 * position saved for a document with another page count belongs to a file that was replaced, so
 * it is deleted and the document opens at its start.
 */
private fun applyReadingPosition(
    view: PdfView,
    store: PdfReadingPositionStore,
    key: String,
    pageCount: Int,
    initialZoomPerWidth: Float
) {
    if (view.width <= 0) {
        return
    }
    val saved = store.get(key) ?: return
    val position = PdfReadingPositionStore.restorableOrNull(saved, pageCount)
    if (position == null) {
        store.remove(key)
    } else {
        view.zoom = PdfZoom.zoomFor(position.relativeZoom, initialZoomPerWidth, view.width)
            .coerceIn(view.minZoom, view.maxZoom)
        view.scrollToPosition(PdfPoint(position.page, position.x, position.y))
    }
}

/** Saves the centre of [view] and its zoom relative to [initialZoomPerWidth], or deletes the entry. */
private fun storeReadingPosition(
    view: PdfView,
    store: PdfReadingPositionStore,
    key: String,
    pageCount: Int,
    initialZoomPerWidth: Float
) {
    if (initialZoomPerWidth <= 0f || view.width <= 0) {
        return
    }
    val center = view.viewToPdfPoint(view.width / 2f, view.height / 2f) ?: return
    val top = view.viewToPdfPoint(view.width / 2f, 0f)
    val relativeZoom = PdfZoom.relative(view.zoom, view.width, initialZoomPerWidth)
    if (PdfReadingPositionStore.shouldStore(
            top?.pageNum ?: view.firstVisiblePage, top?.y ?: 0f, relativeZoom
        )
    ) {
        store.save(
            key, PdfReadingPosition(pageCount, center.pageNum, center.x, center.y, relativeZoom)
        )
    } else {
        store.remove(key)
    }
}
