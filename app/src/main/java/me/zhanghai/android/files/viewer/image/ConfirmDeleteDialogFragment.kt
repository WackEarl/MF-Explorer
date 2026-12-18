/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.trash.TrashDeleteOption
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show

class ConfirmDeleteDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    private val listener: Listener
        get() = requireParentFragment() as Listener

    private lateinit var trashOption: TrashDeleteOption

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        trashOption = TrashDeleteOption(requireContext())
        if (savedInstanceState != null) {
            trashOption.restoreState(savedInstanceState.getBoolean(STATE_DELETE_PERMANENTLY))
        }
        return trashOption.attachTo(
            MaterialAlertDialogBuilder(requireContext(), theme)
                .setMessage(getString(R.string.image_viewer_delete_message_format, args.path.fileName))
        )
            .setPositiveButton(android.R.string.ok) { _, _ ->
                listener.delete(args.path, trashOption.deletePermanently)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putBoolean(STATE_DELETE_PERMANENTLY, trashOption.saveState())
    }

    companion object {
        private const val STATE_DELETE_PERMANENTLY = "deletePermanently"

        fun show(path: Path, fragment: Fragment) {
            ConfirmDeleteDialogFragment().putArgs(Args(path)).show(fragment)
        }
    }

    @Parcelize
    class Args(val path: @WriteWith<ParcelableParceler> Path) : ParcelableArgs

    interface Listener {
        /** [permanently] is false when the image should go to the trash. */
        fun delete(path: Path, permanently: Boolean)
    }
}
