/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.util.TypedValue
import android.view.ContextThemeWrapper
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The views of androidx.pdf use Material 3 theme attributes. The default theme of this app is a
 * Material Components theme that lacks them, so inflating the viewer there would fail. The overlay
 * of [PdfViewerActivity] fills in the missing ones and leaves a Material 3 theme alone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PdfViewerThemeTest {
    private val attrs = intArrayOf(
        com.google.android.material.R.attr.colorOnSurfaceVariant,
        com.google.android.material.R.attr.colorOutlineVariant,
        com.google.android.material.R.attr.colorPrimaryContainer,
        com.google.android.material.R.attr.colorOnPrimaryContainer,
        com.google.android.material.R.attr.colorPrimaryFixedDim,
        com.google.android.material.R.attr.colorSecondaryContainer,
        com.google.android.material.R.attr.colorSurfaceBright,
        com.google.android.material.R.attr.colorSurfaceContainerLowest,
        com.google.android.material.R.attr.colorSurfaceContainerLow,
        com.google.android.material.R.attr.colorSurfaceContainer,
        com.google.android.material.R.attr.colorSurfaceContainerHigh,
        com.google.android.material.R.attr.textAppearanceBodyMedium,
        com.google.android.material.R.attr.textAppearanceLabelMedium,
        com.google.android.material.R.attr.textAppearanceTitleMedium,
        com.google.android.material.R.attr.textAppearanceTitleSmall
    )

    private fun themed(themeRes: Int) =
        ContextThemeWrapper(RuntimeEnvironment.getApplication(), themeRes)

    private fun ContextThemeWrapper.resolve(attr: Int): TypedValue? =
        TypedValue().takeIf { theme.resolveAttribute(attr, it, true) }

    @Test
    fun materialComponentsThemeLacksTheAttributesUntilTheOverlayIsApplied() {
        val context = themed(R.style.Theme_MaterialFiles)
        for (attr in attrs) {
            assertFalse(
                "${context.resources.getResourceName(attr)} should be missing",
                context.theme.resolveAttribute(attr, TypedValue(), true)
            )
        }

        context.theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_PdfViewer, false)

        for (attr in attrs) {
            assertTrue(
                "${context.resources.getResourceName(attr)} should resolve",
                context.theme.resolveAttribute(attr, TypedValue(), true)
            )
        }
    }

    @Test
    fun material3ThemeKeepsItsOwnValues() {
        val context = themed(R.style.Theme_MaterialFiles_Material3)
        val before = attrs.map { context.resolve(it) }
        assertTrue("Material 3 defines all of them", before.all { it != null })

        context.theme.applyStyle(R.style.ThemeOverlay_MaterialFiles_PdfViewer, false)

        val after = attrs.map { context.resolve(it) }
        for ((index, attr) in attrs.withIndex()) {
            val name = context.resources.getResourceName(attr)
            assertEquals(name, before[index]!!.type, after[index]!!.type)
            assertEquals(name, before[index]!!.data, after[index]!!.data)
            assertEquals(name, before[index]!!.resourceId, after[index]!!.resourceId)
        }
    }
}
