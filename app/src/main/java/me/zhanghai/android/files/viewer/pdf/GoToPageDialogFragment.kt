/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.app.Dialog
import android.content.res.Resources
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.PdfGoToPageDialogBinding
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.hideTextInputLayoutErrorOnTextChange
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.putArgs
import java.util.Locale

/**
 * Asks for a page number and tells [PdfViewerActivity] to scroll there. The typed text lives in an
 * `EditText` with an ID, so the dialog keeps it across a rotation by itself.
 */
class GoToPageDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private lateinit var binding: PdfGoToPageDialogBinding

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val context = requireContext()
        binding = PdfGoToPageDialogBinding.inflate(context.layoutInflater)
        binding.pageLayout.hint = getString(R.string.pdf_viewer_go_to_page_hint_format, args.pageCount)
        binding.pageEdit.hideTextInputLayoutErrorOnTextChange(binding.pageLayout)
        binding.pageEdit.setOnEditorActionListener { _, actionId, event ->
            val isConfirm = actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            if (isConfirm) onOk()
            isConfirm
        }
        if (savedInstanceState == null) {
            binding.pageEdit.setText(String.format(Locale.ROOT, "%d", args.currentPage + 1))
            binding.pageEdit.selectAll()
        }
        val title = getString(R.string.pdf_viewer_go_to_page)
        return MaterialAlertDialogBuilder(context, theme)
            .apply {
                // A short window (a phone in landscape with the keyboard open) has no room for the
                // title above the field: the title and the buttons took all of it and the field
                // was left with 7 px. The hint names the field; the window title is what
                // accessibility services announce.
                if (hasRoomForTitle(resources)) setTitle(title)
            }
            .setView(binding.root)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .apply {
                // Override the listener here so that we have control over when to close the dialog.
                setOnShowListener {
                    getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { onOk() }
                    binding.pageEdit.requestFocus()
                    // Focusing the field and the keyboard scroll a too short dialog to its end and
                    // hide the label above the box: start at the top, where the label is.
                    binding.root.post { binding.root.scrollTo(0, 0) }
                }
                window!!.setTitle(title)
                window!!.setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or
                        WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE
                )
            }
    }

    private fun onOk() {
        val page = parsePageNumber(binding.pageEdit.text, args.pageCount)
        if (page == null) {
            binding.pageLayout.error =
                getString(R.string.pdf_viewer_go_to_page_error_format, args.pageCount)
            return
        }
        (activity as? PdfViewerActivity)?.documentFragment?.goToPage(page - 1)
        dismiss()
    }

    @Parcelize
    class Args(val pageCount: Int, val currentPage: Int) : ParcelableArgs

    companion object {
        /** Below this height of the window the title is dropped to leave room for the field. */
        private const val MIN_HEIGHT_DP_WITH_TITLE = 480

        internal fun hasRoomForTitle(resources: Resources): Boolean =
            resources.configuration.screenHeightDp >= MIN_HEIGHT_DP_WITH_TITLE

        fun newInstance(pageCount: Int, currentPage: Int) =
            GoToPageDialogFragment().putArgs(Args(pageCount, currentPage))
    }
}
