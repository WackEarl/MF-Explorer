/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.text.TextUtils
import android.widget.AutoCompleteTextView

/**
 * The index of the adapter item whose text equals the current text of this view, or `-1` if there is
 * none.
 *
 * The comparison uses [TextUtils.equals], so a styled text with the same characters matches.
 *
 * The result is not bounds-checked: using `-1` as an index throws, as it did before.
 */
val AutoCompleteTextView.selectedIndex: Int
    get() {
        val adapter = adapter
        val items = List(adapter.count) { adapter.getItem(it) as CharSequence }
        val selectedItem = text
        return items.indexOfFirst { TextUtils.equals(it, selectedItem) }
    }

/**
 * Select the adapter item at [index] by setting its text without filtering.
 *
 * The index is not bounds-checked: an invalid [index] throws an [IndexOutOfBoundsException] from the
 * adapter, as it did before.
 */
fun AutoCompleteTextView.selectIndex(index: Int) {
    setText(adapter.getItem(index) as CharSequence, false)
}
