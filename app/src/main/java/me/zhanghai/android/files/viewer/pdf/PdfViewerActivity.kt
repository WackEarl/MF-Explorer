/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.ComponentName
import android.content.pm.PackageManager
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
import me.zhanghai.android.files.util.isLaunchedByThisApp
import me.zhanghai.android.files.util.launchedFromUidCompat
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // The views of androidx.pdf use Material 3 theme attributes that the Material Components
        // themes of this app lack. Fill in only the missing ones, so that Material 3 themes keep
        // their own values.
        theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_PdfViewer, false)

        val uri = intent.pdfDocumentUri?.takeIf { isPdfDocumentUriAllowed(it) }
        if (uri == null) {
            showToast(R.string.pdf_viewer_cannot_open)
            finish()
            return
        }

        documentUri = uri
        isSearchAvailable = savedInstanceState?.getBoolean(STATE_SEARCH_AVAILABLE) ?: false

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

    /**
     * Whether this viewer may open [uri]. Another app may start this exported activity, so it
     * must not get this app to show a file that it cannot read itself with this app's access to
     * all files. Such a call gets no `file:` URI, which has no access check at all, and no URI of
     * this app's own file provider unless the caller was granted read access to it. A URI of
     * another app's provider is opened through that provider, which checks the grant. A call from
     * this app may open anything this app can read.
     */
    private fun isPdfDocumentUriAllowed(uri: Uri): Boolean =
        isPdfDocumentUriAllowed(uri, isLaunchedByThisApp()) { callerHasReadGrant(it) }

    private fun callerHasReadGrant(uri: Uri): Boolean {
        val callerUid = launchedFromUidCompat()
        return callerUid >= 0 && checkUriPermission(
            uri, -1, callerUid, Intent.FLAG_GRANT_READ_URI_PERMISSION
        ) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * Called by the fragment when the document has loaded, and again after a configuration change.
     * The library offers no search entry of its own, so the search item of the menu appears only
     * for a document that supports searching. Without SDK extension 13 the library renders the
     * pages but cannot search them, select text or ask for a password.
     */
    internal fun onDocumentLoaded(isSearchAvailable: Boolean) {
        if (this.isSearchAvailable != isSearchAvailable) {
            this.isSearchAvailable = isSearchAvailable
            invalidateOptionsMenu()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(STATE_SEARCH_AVAILABLE, isSearchAvailable)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.pdf_viewer, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_search).isVisible = isSearchAvailable
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_search -> {
                (supportFragmentManager.findFragmentByTag(FRAGMENT_TAG) as? PdfDocumentFragment)
                    ?.isTextSearchActive = true
                true
            }
            R.id.action_open_with -> {
                documentUri?.let {
                    startActivitySafe(it.createOpenPdfWithIntent(ownViewerComponent()))
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun ownViewerComponent() = ComponentName(this, PdfViewerActivity::class.java)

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
        private const val STATE_SEARCH_AVAILABLE = "search_available"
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
fun Uri.createOpenPdfWithIntent(ownViewer: ComponentName): Intent =
    Intent.createChooser(createViewIntent(MimeType.PDF), null)
        .putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(ownViewer))

private const val FAILURE_LOG_TAG = "PdfViewerActivity"

/**
 * Whether the PDF viewer may open [uri] for a call from this app ([launchedByThisApp]) or from
 * another app. Another app may start the exported viewer, so it must not get this app to show a
 * file that it cannot read itself, using this app's access to all files. Such a call gets no
 * `file:` URI, which has no access check at all, and no URI of this app's own file provider
 * unless the caller was granted read access to it ([callerHasReadGrant]). A URI of another app's
 * provider is opened through that provider, which checks the grant. A call from this app may
 * open anything this app can read.
 */
internal fun isPdfDocumentUriAllowed(
    uri: Uri,
    launchedByThisApp: Boolean,
    callerHasReadGrant: (Uri) -> Boolean
): Boolean {
    if (launchedByThisApp) {
        return true
    }
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
        return false
    }
    return uri.authority != BuildConfig.FILE_PROVIDIER_AUTHORITY || callerHasReadGrant(uri)
}
