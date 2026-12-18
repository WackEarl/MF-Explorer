/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.content.Context
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.FrameLayout
import androidx.appcompat.app.AlertDialog
import me.zhanghai.android.files.R

/**
 * The "Delete permanently" checkbox of a delete confirmation. It is only offered while the trash
 * is in use; otherwise a delete is permanent, as before.
 */
class TrashDeleteOption(context: Context) {
    val isOffered: Boolean = Trash.isEnabled()

    private val checkBox = CheckBox(context).apply {
        setText(R.string.trash_delete_permanently_checkbox)
        minHeight = (48 * resources.displayMetrics.density).toInt()
    }

    fun attachTo(builder: AlertDialog.Builder): AlertDialog.Builder {
        if (!isOffered) {
            return builder
        }
        val margin = (20 * checkBox.resources.displayMetrics.density).toInt()
        val container = FrameLayout(checkBox.context).apply {
            setPadding(margin, margin / 2, margin, 0)
            addView(
                checkBox,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        return builder.setView(container)
    }

    /** Whether the confirmed delete is permanent: always when the trash is off. */
    val deletePermanently: Boolean
        get() = !isOffered || checkBox.isChecked

    fun saveState(): Boolean = checkBox.isChecked

    fun restoreState(checked: Boolean) {
        checkBox.isChecked = checked
    }
}
