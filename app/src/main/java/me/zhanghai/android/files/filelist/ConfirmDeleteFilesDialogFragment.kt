/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.trash.TrashDeleteOption
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.getQuantityString
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

class ConfirmDeleteFilesDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    private lateinit var trashOption: TrashDeleteOption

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
        val files = files
        val message = if (files.size == 1) {
            val file = files.single()
            val messageRes = if (file.attributesNoFollowLinks.isDirectory) {
                R.string.file_delete_message_directory_format
            } else {
                R.string.file_delete_message_file_format
            }
            getString(messageRes, file.name)
        } else {
            val allDirectories = files.all { it.attributesNoFollowLinks.isDirectory }
            val allFiles = files.none { it.attributesNoFollowLinks.isDirectory }
            val messageRes = when {
                allDirectories -> R.plurals.file_delete_message_multiple_directories_format
                allFiles -> R.plurals.file_delete_message_multiple_files_format
                else -> R.plurals.file_delete_message_multiple_mixed_format
            }
            getQuantityString(messageRes, files.size, files.size)
        }
        trashOption = TrashDeleteOption(requireContext())
        if (savedInstanceState != null) {
            trashOption.restoreState(savedInstanceState.getBoolean(STATE_DELETE_PERMANENTLY))
        }
        return trashOption.attachTo(
            MaterialAlertDialogBuilder(requireContext(), theme)
                .setMessage(message)
        )
            .setPositiveButton(android.R.string.ok) { _, _ ->
                listener.deleteFiles(files, trashOption.deletePermanently)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        // Not initialized if the dialog was not created because its files are gone.
        if (::trashOption.isInitialized) {
            outState.putBoolean(STATE_DELETE_PERMANENTLY, trashOption.saveState())
        }
    }

    companion object {
        private const val STATE_DELETE_PERMANENTLY = "deletePermanently"

        fun show(files: FileItemSet, fragment: Fragment) {
            val key = (fragment as Listener).putDialogFiles(files)
            ConfirmDeleteFilesDialogFragment().putArgs(Args(key)).show(fragment)
        }
    }

    @Parcelize
    class Args(val filesKey: String) : ParcelableArgs

    interface Listener : DialogFilesOwner {
        /** [permanently] is false when the files should go to the trash. */
        fun deleteFiles(files: FileItemSet, permanently: Boolean)
    }
}
