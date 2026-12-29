/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AppCompatDialogFragment
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.show
import java.nio.charset.Charset

class UnencodableTextDialogFragment : AppCompatDialogFragment() {
    private val args by args<Args>()

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val charset = Charset.forName(args.charsetName)
        return MaterialAlertDialogBuilder(requireContext(), theme)
            .setMessage(getString(R.string.text_editor_unencodable_message, charset.displayName()))
            .setPositiveButton(R.string.keep_editing, null)
            .setNegativeButton(R.string.text_editor_save_anyway) { _, _ ->
                (requireParentFragment() as TextEditorFragment).saveAnyway()
            }
            .create()
    }

    companion object {
        fun show(charset: Charset, fragment: Fragment) {
            UnencodableTextDialogFragment().putArgs(Args(charset.name())).show(fragment)
        }
    }

    @Parcelize
    class Args(val charsetName: String) : ParcelableArgs
}
