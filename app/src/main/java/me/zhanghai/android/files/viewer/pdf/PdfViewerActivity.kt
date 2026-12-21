/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.ComponentName
import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Menu
import android.view.MenuItem
import androidx.fragment.app.commitNow
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.AppActivity
import me.zhanghai.android.files.databinding.PdfViewerActivityBinding
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.BuildConfig
import me.zhanghai.android.files.util.createViewIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.EXTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe

/**
 * Shows a PDF document with the AndroidX PDF viewer.
 *
 * The document comes in as the data of an `ACTION_VIEW` intent, normally a URI of this app's
 * [me.zhanghai.android.files.file.FileProvider], which also serves files from network storages as
 * a seekable file descriptor. The AndroidX viewer reads the file descriptor and renders in an
 * isolated process, so no copy of the file is made here.
 */
class PdfViewerActivity : AppActivity() {
    private var documentUri: Uri? = null

    private var isSearchAvailable = false

    // Zero until the document has loaded; the page indicator and the go-to-page entry depend on it.
    private var pageCount = 0

    private var firstVisiblePage = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The views of androidx.pdf use Material 3 theme attributes that the Material Components
        // themes of this app lack. Fill in only the missing ones, so that Material 3 themes keep
        // their own values.
        theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_PdfViewer, false)

        val uri = intent.pdfDocumentUri?.takeIf { isStartedInternally() || isPdfDocumentUriAllowedFromOtherApp(it) }
        if (uri == null) {
            showToast(R.string.pdf_viewer_cannot_open)
            finish()
            return
        }

        documentUri = uri
        isSearchAvailable = savedInstanceState?.getBoolean(STATE_SEARCH_AVAILABLE) ?: false
        pageCount = savedInstanceState?.getInt(STATE_PAGE_COUNT) ?: 0
        firstVisiblePage = savedInstanceState?.getInt(STATE_FIRST_VISIBLE_PAGE) ?: 0

        val binding = PdfViewerActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        setSupportActionBar(binding.toolbar)
        supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        title = intent.extraPath?.fileName?.toString() ?: queryDisplayName(uri)
            ?: getString(R.string.pdf_viewer_title)
        updatePageIndicator()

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

    /**
     * Whether this viewer was started through its own component, which only this app can start
     * because it is not exported. A start through the exported alias comes from another app.
     */
    private fun isStartedInternally(): Boolean =
        intent.component?.className == PdfViewerActivity::class.java.name

    /**
     * Called by the fragment when the document has loaded, and again after a configuration change.
     * The library offers no search entry of its own, so the search item of the menu appears only
     * for a document that supports searching. Without SDK extension 13 the library renders the
     * pages but cannot search them, select text or ask for a password.
     */
    internal fun onDocumentLoaded(isSearchAvailable: Boolean, pageCount: Int) {
        if (this.isSearchAvailable != isSearchAvailable || this.pageCount != pageCount) {
            this.isSearchAvailable = isSearchAvailable
            this.pageCount = pageCount
            invalidateOptionsMenu()
        }
        updatePageIndicator()
    }

    /** Called by the fragment whenever the viewport changes, with the 0-based first page in it. */
    internal fun onFirstVisiblePageChanged(page: Int) {
        firstVisiblePage = page
        updatePageIndicator()
    }

    /** Shows "Page x of y" as the toolbar subtitle once the document is loaded. */
    private fun updatePageIndicator() {
        val subtitle = if (pageCount > 0) pdfPageIndicator(firstVisiblePage, pageCount) else null
        val actionBar = supportActionBar ?: return
        // A scroll gesture reports the viewport continuously, so touch the toolbar only on change.
        if (actionBar.subtitle?.toString() != subtitle) {
            actionBar.subtitle = subtitle
        }
    }

    internal fun goToPage(page: Int) {
        (supportFragmentManager.findFragmentByTag(FRAGMENT_TAG) as? PdfDocumentFragment)
            ?.goToPage(page)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(STATE_SEARCH_AVAILABLE, isSearchAvailable)
        outState.putInt(STATE_PAGE_COUNT, pageCount)
        outState.putInt(STATE_FIRST_VISIBLE_PAGE, firstVisiblePage)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.pdf_viewer, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_search).isVisible = isSearchAvailable
        menu.findItem(R.id.action_go_to_page).isVisible = pageCount > 1
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_search -> {
                (supportFragmentManager.findFragmentByTag(FRAGMENT_TAG) as? PdfDocumentFragment)
                    ?.isTextSearchActive = true
                true
            }
            R.id.action_go_to_page -> {
                GoToPageDialogFragment.newInstance(pageCount, firstVisiblePage)
                    .show(supportFragmentManager, GO_TO_PAGE_TAG)
                true
            }
            R.id.action_open_with -> {
                documentUri?.let {
                    startActivitySafe(
                        it.createOpenPdfWithIntent(ownViewerComponent(), externalViewerComponent())
                    )
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun ownViewerComponent() = ComponentName(this, PdfViewerActivity::class.java)

    private fun externalViewerComponent() = ComponentName(packageName, EXTERNAL_PDF_VIEWER_CLASS_NAME)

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
        private const val GO_TO_PAGE_TAG = "pdf_go_to_page_dialog"
        private const val STATE_SEARCH_AVAILABLE = "search_available"
        private const val STATE_PAGE_COUNT = "page_count"
        private const val STATE_FIRST_VISIBLE_PAGE = "first_visible_page"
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

/**
 * A chooser that offers every app that opens a PDF document except this viewer. It is the way out
 * for what the AndroidX viewer cannot do on a device without SDK extension 13, such as opening an
 * encrypted document, and for a document it fails to load.
 */
fun Uri.createOpenPdfWithIntent(vararg ownViewers: ComponentName): Intent =
    Intent.createChooser(createViewIntent(MimeType.PDF), null)
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, ownViewers)

private const val FAILURE_LOG_TAG = "PdfViewerActivity"

/**
 * Whether the PDF viewer may open [uri] for a call from another app, which starts it through its
 * exported alias. Another app must not get this app to show a file that it cannot read itself,
 * using this app's access to all files. It gets no `file:` URI, which has no access check at all,
 * and no URI of this app's own file provider: the caller of such a start cannot be identified
 * reliably, so its grant cannot be checked. A URI of another app's provider is opened through
 * that provider, which checks the grant. A start by this app itself goes through the
 * non-exported component and may open anything this app can read.
 */
internal fun isPdfDocumentUriAllowedFromOtherApp(uri: Uri): Boolean =
    uri.scheme == ContentResolver.SCHEME_CONTENT &&
        uri.authority != BuildConfig.FILE_PROVIDER_AUTHORITY
