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
import android.widget.ImageView
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Architecture review B-5: the tab close button was 32 dp instead of 48 dp, and image views and
 * image buttons had neither a content description nor importantForAccessibility="no".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AccessibilityLayoutTest {
    private val context: Context =
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_MaterialFiles)

    private fun inflate(layout: Int): View =
        LayoutInflater.from(context).inflate(layout, null, false)

    private fun descendants(view: View): List<View> =
        listOf(view) + if (view is ViewGroup) {
            (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) }
        } else {
            emptyList()
        }

    @Test
    fun theTabCloseButtonIsA48DpTouchTarget() {
        val closeButton = inflate(R.layout.file_list_tab).findViewById<View>(R.id.closeButton)
        val target = (48 * context.resources.displayMetrics.density).toInt()

        assertEquals(target, closeButton.layoutParams.width)
        assertEquals(target, closeButton.layoutParams.height)
    }

    @Test
    fun theFileMenuButtonsHaveAContentDescription() {
        for (layout in listOf(R.layout.file_item_list, R.layout.file_item_grid)) {
            val menuButton = inflate(layout).findViewById<View>(R.id.menuButton)
            assertEquals(
                context.getString(R.string.file_item_menu_description),
                menuButton.contentDescription?.toString()
            )
        }
    }

    @Test
    fun everyImageViewIsDescribedOrHiddenFromAccessibility() {
        val layouts = R.layout::class.java.fields
        val undescribed = mutableListOf<String>()
        for (field in layouts) {
            val root = try {
                inflate(field.getInt(null))
            } catch (e: Exception) {
                continue
            }
            for (view in descendants(root)) {
                if (view is ImageView && view.contentDescription.isNullOrEmpty() &&
                    view.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO &&
                    view.importantForAccessibility != View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                ) {
                    val id = if (view.id != View.NO_ID) {
                        runCatching { context.resources.getResourceEntryName(view.id) }.getOrNull()
                    } else {
                        null
                    }
                    undescribed += field.name + "/" + (id ?: view.javaClass.simpleName)
                }
            }
        }
        // The zoomable image of the image viewer is the content itself. The end icons of text
        // fields and the collapsing icon of the properties header are added by the libraries, and
        // so are the shutter and artwork image views that the Media3 PlayerView inflates.
        val libraryViews = setOf("text_input_end_icon", "CircleImageView", "exo_image", "exo_artwork")
        val unexpected = undescribed.filterNot {
            it.startsWith("image_viewer_item/") || it.substringAfter('/') in libraryViews
        }
        assertTrue("image views without description or accessibility exclusion: $unexpected", unexpected.isEmpty())
    }
}
