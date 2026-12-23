/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.show

/** Asks before the stored credentials that cannot be read are removed. */
class ResetStorageSecretsDialogFragment : AppCompatDialogFragment() {
    private val listener: Listener
        get() = requireParentFragment() as Listener

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext(), theme)
            .setTitle(R.string.storage_list_reset_secrets_title)
            .setMessage(R.string.storage_list_reset_secrets_message)
            .setPositiveButton(R.string.reset) { _, _ -> listener.resetStorageSecrets() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

    companion object {
        fun show(fragment: Fragment) {
            ResetStorageSecretsDialogFragment().show(fragment)
        }
    }

    interface Listener {
        fun resetStorageSecrets()
    }
}
