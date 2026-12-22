/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.R
import android.content.Context
import android.text.SpannableString
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Review R-1 (#464): the dropdown selection helpers replace the per-fragment getter/setter pairs. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DropdownSelectionTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    private fun newView(): AutoCompleteTextView =
        AutoCompleteTextView(context).apply {
            setAdapter(
                ArrayAdapter(
                    context, R.layout.simple_dropdown_item_1line, listOf("A", "B", "C")
                )
            )
        }

    @Test
    fun selectIndexSetsTextAndSelectedIndexReadsItBack() {
        val view = newView()
        view.selectIndex(1)
        assertEquals("B", view.text.toString())
        assertEquals(1, view.selectedIndex)
    }

    @Test
    fun unknownTextHasNoSelectedIndex() {
        val view = newView()
        view.setText("Z", false)
        assertEquals(-1, view.selectedIndex)
    }

    @Test
    fun styledTextWithSameCharactersMatches() {
        val view = newView()
        view.setText(SpannableString("C"), false)
        assertEquals(2, view.selectedIndex)
    }

    @Test
    fun selectIndexDoesNotFilter() {
        val view = newView()
        view.selectIndex(0)
        assertEquals(3, view.adapter.count)
    }

    @Test
    fun selectIndexOutOfBoundsThrows() {
        val view = newView()
        assertThrows(IndexOutOfBoundsException::class.java) { view.selectIndex(5) }
    }
}
