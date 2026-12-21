/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.app.Activity
import android.content.Context
import android.view.LayoutInflater
import android.widget.FrameLayout
import com.google.android.material.floatingactionbutton.FloatingActionButton
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Review #217 K-1: the buttons that add a storage or a bookmark, and the main button of the quick
 * create menu, have no label, so a screen reader announces them as "unlabeled".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FabContentDescriptionTest {
    // The app bar of the lists reaches for the window of the activity.
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = Robolectric.buildActivity(Activity::class.java).create().get().apply {
            setTheme(R.style.Theme_MaterialFiles_Material3)
        }
    }

    private fun fabOf(layout: Int): FloatingActionButton {
        val root = LayoutInflater.from(context).inflate(layout, null)
        return root.findViewById(R.id.fab)
    }

    @Test
    fun storageListAddButtonHasADescription() {
        val fab = fabOf(R.layout.storage_list_fragment)

        assertEquals(
            context.getString(R.string.storage_add_storage_title), fab.contentDescription?.toString()
        )
    }

    @Test
    fun bookmarkListAddButtonHasADescription() {
        val fab = fabOf(R.layout.bookmark_directory_list_fragment)

        assertEquals(
            context.getString(R.string.bookmark_directory_list_add), fab.contentDescription?.toString()
        )
    }

    private fun inflateSpeedDial(): ThemedSpeedDialView {
        val parent = FrameLayout(context)
        LayoutInflater.from(context)
            .inflate(R.layout.file_list_fragment_speed_dial_include, parent, true)
        return parent.findViewById(R.id.speedDialView)
    }

    @Test
    fun speedDialMainFabHasADescription() {
        val speedDial = inflateSpeedDial()

        assertEquals(
            context.getString(R.string.file_list_create_description),
            speedDial.mainFab.contentDescription?.toString()
        )
    }

    @Test
    fun speedDialMainFabKeepsItsDescriptionAfterOpeningAndClosing() {
        val speedDial = inflateSpeedDial()

        speedDial.open()
        speedDial.close()

        assertEquals(
            context.getString(R.string.file_list_create_description),
            speedDial.mainFab.contentDescription?.toString()
        )
    }
}
