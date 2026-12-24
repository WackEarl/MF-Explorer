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
import androidx.core.widget.doAfterTextChanged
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
        // Focusing the field and the keyboard resize the window after the dialog was shown, and
        // Android then scrolls a dialog that became too short to the focused field, which cut the
        // label off. Do not rely on when that happens: whenever the scroll view gets another size
        // or the error changes, put it where the user needs it.
        binding.root.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) alignScroll()
        }
        binding.pageEdit.doAfterTextChanged { alignScroll() }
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
                    alignScroll()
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
            alignScroll()
            return
        }
        (activity as? PdfViewerActivity)?.documentFragment?.goToPage(page - 1)
        dismiss()
    }

    /**
     * A dialog that is too short for everything scrolls. Show the label above the box, and while
     * the error line is up the end of the content, the error line, because that is the answer
     * to what the user just did.
     */
    private fun alignScroll() {
        val scroll = binding.root
        val content = scroll.getChildAt(0) ?: return
        val range = (content.height + scroll.paddingTop + scroll.paddingBottom - scroll.height)
            .coerceAtLeast(0)
        scroll.scrollTo(0, if (binding.pageLayout.error != null) range else 0)
    }

    @Parcelize
    class Args(val pageCount: Int, val currentPage: Int) : ParcelableArgs

    companion object {
        /** Below this height of the window the title is dropped to leave room for the field. */
        private const val MIN_HEIGHT_DP_WITH_TITLE = 480

        /**
         * Above this font scale label, field and error line are so tall that the title would
         * leave the field no room next to an open keyboard.
         */
        private const val MAX_FONT_SCALE_WITH_TITLE = 1.15f

        internal fun hasRoomForTitle(resources: Resources): Boolean =
            resources.configuration.screenHeightDp >= MIN_HEIGHT_DP_WITH_TITLE &&
                resources.configuration.fontScale <= MAX_FONT_SCALE_WITH_TITLE

        fun newInstance(pageCount: Int, currentPage: Int) =
            GoToPageDialogFragment().putArgs(Args(pageCount, currentPage))
    }
}
