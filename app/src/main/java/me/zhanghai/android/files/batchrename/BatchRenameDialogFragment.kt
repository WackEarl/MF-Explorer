/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import android.app.Dialog
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.core.view.isVisible
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.BatchRenameDialogBinding
import me.zhanghai.android.files.databinding.BatchRenamePreviewItemBinding
import me.zhanghai.android.files.filelist.DialogFilesOwner
import me.zhanghai.android.files.filelist.FileItemSet
import me.zhanghai.android.files.filelist.name
import me.zhanghai.android.files.provider.common.getFileStore
import me.zhanghai.android.files.provider.document.isDocumentPath
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

/** Lets the user rename several selected files at once, with a live preview. */
class BatchRenameDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private lateinit var binding: BatchRenameDialogBinding

    private var previews: List<BatchRenamePreview> = emptyList()

    /** False until the dialog is first started, so that restoring its fields computes nothing. */
    private var isPreviewStarted = false

    /** Asked once per folder, as reading the file system type of a path reads all mounts. */
    private val storage: BatchRenameStorage by lazy {
        BatchRenameStorageRules.ofFolders(files.toList().map { it.path }, { it.parent }) {
            it.batchRenameStorage()
        }
    }

    private val listener: Listener
        get() = requireParentFragment() as Listener

    /** Null if the process has died, in which case this dialog closes without doing anything. */
    private var dialogFiles: FileItemSet? = null

    private val files: FileItemSet
        get() = dialogFiles!!

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        dialogFiles = listener.getDialogFiles(args.filesKey)
        if (dialogFiles == null) {
            showsDialog = false
            dismissAllowingStateLoss()
        }
    }

    override fun onDestroy() {
        super.onDestroy()

        // Not on a configuration change, after which the dialog comes back.
        if (isRemoving) {
            listener.releaseDialogFiles(args.filesKey)
        }
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        binding = BatchRenameDialogBinding.inflate(LayoutInflater.from(requireContext()))
        isPreviewStarted = false
        binding.scrollView.setOnScrollChangeListener(
            NestedScrollView.OnScrollChangeListener { view, _, scrollY, _, oldScrollY ->
                // Only downwards: a shorter list moves the position up without the user scrolling.
                val remaining = view.getChildAt(0).height - view.height - scrollY
                if (scrollY > oldScrollY && remaining < view.height) {
                    addPreviewRows()
                }
            }
        )
        if (savedInstanceState == null) {
            binding.modeGroup.check(R.id.patternButton)
            binding.patternEdit.setText(DEFAULT_PATTERN)
            binding.startEdit.setText("1")
            binding.paddingEdit.setText("")
        }
        binding.modeGroup.addOnButtonCheckedListener { _, _, _ -> updateModeVisibility() }
        val watcher: (android.text.Editable?) -> Unit = { updatePreview() }
        for (edit in listOf(
            binding.patternEdit, binding.startEdit, binding.paddingEdit, binding.searchEdit,
            binding.replacementEdit
        )) {
            edit.doAfterTextChanged(watcher)
        }
        for (check in listOf(binding.regexCheck, binding.ignoreCaseCheck, binding.fullNameCheck)) {
            check.setOnCheckedChangeListener { _, _ -> updatePreview() }
        }
        updateModeVisibility()
        val dialog = MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(getString(R.string.batch_rename_title_format, files.size))
            .setView(binding.root)
            .setPositiveButton(R.string.rename, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                rename()
            }
        }
        return dialog
    }

    override fun onStart() {
        super.onStart()

        // The fields are restored and the buttons exist now, and the layout has not run yet, so
        // the restored scroll position still finds the first rows.
        if (showsDialog && !isPreviewStarted) {
            isPreviewStarted = true
            updatePreview()
        }
    }

    private fun updateModeVisibility() {
        val pattern = binding.modeGroup.checkedButtonId != R.id.searchReplaceButton
        binding.patternContainer.isVisible = pattern
        binding.searchReplaceContainer.isVisible = !pattern
        updatePreview()
    }

    private fun readRules(): BatchRenameRules =
        BatchRenameRules(
            mode = if (binding.modeGroup.checkedButtonId == R.id.searchReplaceButton) {
                BatchRenameMode.SEARCH_REPLACE
            } else {
                BatchRenameMode.PATTERN
            },
            pattern = binding.patternEdit.text?.toString().orEmpty(),
            startNumber = binding.startEdit.text?.toString()?.trim()?.toIntOrNull() ?: 1,
            padding = (binding.paddingEdit.text?.toString()?.trim()?.toIntOrNull() ?: 0)
                .coerceIn(0, 20),
            search = binding.searchEdit.text?.toString().orEmpty(),
            replacement = binding.replacementEdit.text?.toString().orEmpty(),
            regex = binding.regexCheck.isChecked,
            ignoreCase = binding.ignoreCaseCheck.isChecked,
            searchFullName = binding.fullNameCheck.isChecked
        )

    private fun updatePreview() {
        if (!isPreviewStarted) {
            return
        }
        val files = files.toList()
        val items = files.map {
            BatchRenameItem(
                it.name, it.attributesNoFollowLinks.isDirectory,
                it.attributes.lastModifiedTime().toMillis()
            )
        }
        val parents = files.map { it.path.parent?.toString().orEmpty() }
        val rules = readRules()
        previews = BatchRenamePlanner.preview(
            items, parents, rules,
            caseInsensitiveDuplicates = storage.isCaseInsensitive,
            restrictedCharacters = storage.hasRestrictedCharacters
        )
        binding.patternLayout.error =
            if (previews.any { it.problem == BatchRenameProblem.INVALID_PATTERN }) {
                getString(R.string.batch_rename_error_invalid_pattern)
            } else {
                null
            }
        binding.searchLayout.error =
            if (previews.any { it.problem == BatchRenameProblem.INVALID_REGEX }) {
                getString(R.string.batch_rename_error_invalid_regex)
            } else {
                null
            }
        binding.previewList.removeAllViews()
        addPreviewRows()
        val errorCount = previews.count { it.problem != null }
        binding.errorText.isVisible = errorCount > 0
        binding.errorText.text = resources.getQuantityString(
            R.plurals.batch_rename_error_count_format, errorCount, errorCount
        )
        val changed = previews.any { it.isChanged }
        (dialog as? androidx.appcompat.app.AlertDialog)
            ?.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.isEnabled =
            errorCount == 0 && changed
    }

    /** Adds the next rows only: thousands of them at once would block the app. */
    private fun addPreviewRows() {
        val list = binding.previewList
        val inflater = LayoutInflater.from(list.context)
        val end = minOf(previews.size, list.childCount + PREVIEW_PAGE_SIZE)
        for (preview in previews.subList(list.childCount, end)) {
            list.addView(createPreviewRow(inflater, list, preview))
        }
    }

    private fun createPreviewRow(
        inflater: LayoutInflater,
        parent: ViewGroup,
        preview: BatchRenamePreview
    ): View {
        val item = BatchRenamePreviewItemBinding.inflate(inflater, parent, false)
        item.oldNameText.text = preview.oldName
        item.newNameText.text = getString(R.string.batch_rename_preview_new_format, preview.newName)
        val problem = preview.problem
        if (problem != null) {
            item.newNameText.setTextColor(errorColor)
            item.problemText.isVisible = true
            item.problemText.text = getString(problem.messageRes)
        }
        item.root.contentDescription = if (problem != null) {
            getString(
                R.string.batch_rename_preview_problem_description_format, preview.oldName,
                preview.newName, getString(problem.messageRes)
            )
        } else {
            getString(
                R.string.batch_rename_preview_description_format, preview.oldName,
                preview.newName
            )
        }
        return item.root
    }

    private val errorColor: Int
        get() = com.google.android.material.color.MaterialColors.getColor(
            binding.root, androidx.appcompat.R.attr.colorError
        )

    private fun rename() {
        updatePreview()
        if (previews.any { it.problem != null } || previews.none { it.isChanged }) {
            return
        }
        val files = files.toList()
        listener.batchRenameFiles(files.map { it.path }, previews.map { it.newName })
        dismiss()
    }

    companion object {
        const val DEFAULT_PATTERN = "{name}.{ext}"

        private const val PREVIEW_PAGE_SIZE = 50

        fun show(files: FileItemSet, fragment: Fragment) {
            val key = (fragment as Listener).putDialogFiles(files)
            BatchRenameDialogFragment().putArgs(Args(key)).show(fragment)
        }
    }

    @Parcelize
    class Args(val filesKey: String) : ParcelableArgs

    interface Listener : DialogFilesOwner {
        fun batchRenameFiles(paths: List<java8.nio.file.Path>, newNames: List<String>)
    }
}

private val BatchRenameProblem.messageRes: Int
    get() = when (this) {
        BatchRenameProblem.EMPTY -> R.string.batch_rename_problem_empty
        BatchRenameProblem.INVALID -> R.string.batch_rename_problem_invalid
        BatchRenameProblem.DUPLICATE -> R.string.batch_rename_problem_duplicate
        BatchRenameProblem.TOO_LONG -> R.string.batch_rename_problem_too_long
        BatchRenameProblem.INVALID_REGEX -> R.string.batch_rename_error_invalid_regex
        BatchRenameProblem.INVALID_PATTERN -> R.string.batch_rename_error_invalid_pattern
    }

private fun java8.nio.file.Path.batchRenameStorage(): BatchRenameStorage {
    val type = linuxFileSystemType()
    return BatchRenameStorage(
        BatchRenameStorageRules.isCaseInsensitive(
            isLinuxPath, isSmbPath, isDocumentPath, toString(), type
        ),
        BatchRenameStorageRules.hasRestrictedCharacters(
            isLinuxPath, isSmbPath, isDocumentPath, toString(), type
        )
    )
}

/** The mounted file system type of a Linux path, or null if it cannot be read. */
internal fun java8.nio.file.Path.linuxFileSystemType(): String? {
    if (!isLinuxPath) {
        return null
    }
    return try {
        getFileStore().type()
    } catch (e: Exception) {
        null
    }
}
