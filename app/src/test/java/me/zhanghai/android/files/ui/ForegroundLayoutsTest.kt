/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatImageButton
import me.zhanghai.android.files.R
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The list items used foregroundcompat views for their android:foreground ripple. They use the
 * platform views now, which support a foreground on every view since API 23.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ForegroundLayoutsTest {
    private val context: Context
        get() = ContextThemeWrapper(
            RuntimeEnvironment.getApplication(), R.style.Theme_MaterialFiles
        )

    private fun inflate(layout: Int): View =
        LayoutInflater.from(context).inflate(layout, null, false)

    private fun View.descendants(): Sequence<View> = sequence {
        yield(this@descendants)
        if (this@descendants is ViewGroup) {
            for (index in 0 until childCount) {
                yieldAll(getChildAt(index).descendants())
            }
        }
    }

    @Test
    fun fileListItemKeepsItsForegrounds() {
        val root = inflate(R.layout.file_item_list)
        assertTrue(root is CheckableForegroundLinearLayout)
        assertTrue(root is LinearLayout)
        assertNotNull(root.foreground)
        val menuButton = root.findViewById<View>(R.id.menuButton)
        assertTrue(menuButton is AppCompatImageButton)
        assertNotNull(menuButton.foreground)
    }

    @Test
    fun everyForegroundInTheChangedLayoutsIsInflated() {
        val layouts = listOf(
            R.layout.bookmark_directory_item, R.layout.breadcrumb_item,
            R.layout.file_item_grid, R.layout.file_item_list,
            R.layout.file_job_conflict_dialog_view, R.layout.lan_smb_server_add_item,
            R.layout.lan_smb_server_item, R.layout.lan_smb_server_loading_item,
            R.layout.permission_item, R.layout.storage_item
        )
        for (layout in layouts) {
            val withForeground = inflate(layout).descendants().count { it.foreground != null }
            assertTrue("layout $layout has no foreground", withForeground > 0)
        }
    }

    @Test
    fun checkableForegroundLayoutStillReportsChecked() {
        val layout = CheckableForegroundLinearLayout(context)
        layout.isChecked = true
        assertTrue(layout.isChecked)
        assertTrue(layout.drawableState.contains(android.R.attr.state_checked))
    }
}
