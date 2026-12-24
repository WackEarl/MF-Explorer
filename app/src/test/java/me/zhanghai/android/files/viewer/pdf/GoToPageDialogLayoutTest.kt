/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.view.View
import android.view.View.MeasureSpec
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDialog
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import me.zhanghai.android.files.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The go-to-page field must stay visible in a phone held in landscape with the numeric keyboard
 * open. The emulator showed 768 px of height, a keyboard of 420 px and the field squeezed to 7 px
 * between the title and the buttons. Robolectric has no keyboard, so the window is measured with
 * the height that is left above it (768 - 420 - 48 px of status bar = 300 px at 2x density).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en-w640dp-h384dp-land-xhdpi")
class GoToPageDialogLayoutTest {
    private val context = RuntimeEnvironment.getApplication()

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!me.zhanghai.android.files.provider.FileSystemProviders.isInstalled) {
            me.zhanghai.android.files.provider.FileSystemProviders.install()
        }
    }

    private val hosts = mutableListOf<org.robolectric.android.controller.ActivityController<DialogHost>>()

    /** Every scenario of a sweep opens a dialog: give the memory back, the suite shares a heap. */
    @After
    fun releaseHosts() {
        hosts.forEach { it.pause().stop().destroy() }
        hosts.clear()
    }

    private fun showDialog(): AppCompatDialog {
        val controller = Robolectric.buildActivity(DialogHost::class.java).setup()
        hosts.add(controller)
        val activity = controller.get()
        GoToPageDialogFragment.newInstance(14, 6).showNow(activity.supportFragmentManager, "go")
        shadowOf(android.os.Looper.getMainLooper()).idle()
        val fragment = activity.supportFragmentManager.findFragmentByTag("go")
            as GoToPageDialogFragment
        return fragment.dialog as AppCompatDialog
    }

    @Test
    fun aShortWindowDropsTheTitleAndKeepsTheFieldInView() {
        assertFalse(GoToPageDialogFragment.hasRoomForTitle(context.resources))
        val dialog = showDialog()
        val decor = dialog.window!!.decorView
        decor.measure(
            MeasureSpec.makeMeasureSpec(768, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(300, MeasureSpec.AT_MOST)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)

        val titlePanel = dialog.findViewById<View>(androidx.appcompat.R.id.topPanel)
        assertTrue(titlePanel == null || titlePanel.visibility == View.GONE)
        val scroll = dialog.findViewById<View>(R.id.pageLayout)!!.parent as ScrollView
        val edit = dialog.findViewById<TextInputEditText>(R.id.pageEdit)!!
        assertTrue("the field is cut off: scroll ${scroll.height} px, field ${edit.height} px",
            edit.height > 0 && scroll.height >= edit.bottomInScroll(scroll))
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun aTallWindowKeepsTheTitle() {
        assertTrue(GoToPageDialogFragment.hasRoomForTitle(context.resources))
        val titlePanel = showDialog().findViewById<View>(androidx.appcompat.R.id.topPanel)
        assertTrue(titlePanel != null && titlePanel.visibility == View.VISIBLE)
    }

    /**
     * Label, box and error line of the field must lie inside what the user sees of the dialog.
     * [availablePx] is the window height that is left above the keyboard.
     */
    private fun assertFieldFullyVisible(availablePx: Int, withError: Boolean) {
        val dialog = showDialog()
        val layout = dialog.findViewById<TextInputLayout>(R.id.pageLayout)!!
        if (withError) layout.error = "Enter a number from 1 to 14"
        val decor = dialog.window!!.decorView
        decor.measure(
            MeasureSpec.makeMeasureSpec(768, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(availablePx, MeasureSpec.AT_MOST)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
        val scroll = layout.parent as ScrollView
        val visibleTop = scroll.scrollY
        val visibleBottom = scroll.scrollY + scroll.height
        val parts = mutableMapOf<String, View>("field (label and box)" to layout)
        if (withError) {
            parts["error line"] =
                dialog.findViewById(com.google.android.material.R.id.textinput_error)!!
        }
        for ((name, view) in parts) {
            val top = view.topInScroll(scroll)
            val bottom = top + view.height
            assertTrue(
                "$name is cut off: $top..$bottom px, visible $visibleTop..$visibleBottom px",
                view.height > 0 && top >= visibleTop && bottom <= visibleBottom
            )
        }
    }

    /**
     * The window is sized once, before an error shows up, and an open keyboard keeps it that way:
     * the error line must already be part of the height that is asked for.
     */
    private fun assertErrorLineIsReserved() {
        val dialog = showDialog()
        val layout = dialog.findViewById<TextInputLayout>(R.id.pageLayout)!!
        val heightWithoutError = layout.also { measureDialog(dialog, 2000) }.height
        layout.error = "Enter a number from 1 to 14"
        measureDialog(dialog, 2000)
        assertTrue(
            "the error line adds height: $heightWithoutError px before, ${layout.height} px after",
            layout.height == heightWithoutError
        )
    }

    private fun measureDialog(dialog: AppCompatDialog, availablePx: Int) {
        val decor = dialog.window!!.decorView
        decor.measure(
            MeasureSpec.makeMeasureSpec(768, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(availablePx, MeasureSpec.AT_MOST)
        )
        decor.layout(0, 0, decor.measuredWidth, decor.measuredHeight)
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitReservesTheErrorLine() = assertErrorLineIsReserved()

    @Test
    fun landscapeReservesTheErrorLine() = assertErrorLineIsReserved()

    private val portraitPx = 722
    private val landscapePx = 300

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitShowsLabelBoxAndErrorLine() {
        assertFieldFullyVisible(portraitPx, withError = false)
        assertFieldFullyVisible(portraitPx, withError = true)
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-night-xhdpi")
    fun portraitDarkShowsLabelBoxAndErrorLine() {
        assertFieldFullyVisible(portraitPx, withError = true)
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitWithLargeFontShowsLabelBoxAndErrorLine() {
        for (scale in floatArrayOf(1.3f, 2.0f)) {
            RuntimeEnvironment.setFontScale(scale)
            assertFieldFullyVisible(portraitPx, withError = false)
            assertFieldFullyVisible(portraitPx, withError = true)
        }
    }

    @Test
    fun landscapeShowsLabelBoxAndErrorLine() {
        assertFieldFullyVisible(landscapePx, withError = false)
        assertFieldFullyVisible(landscapePx, withError = true)
    }

    @Test
    @Config(qualifiers = "en-w640dp-h384dp-land-night-xhdpi")
    fun landscapeDarkShowsLabelBoxAndErrorLine() {
        assertFieldFullyVisible(landscapePx, withError = true)
    }

    /**
     * The emulator showed that the keyboard resizes the window AFTER the dialog was shown and the
     * field focused: the scroll view got shorter and Android scrolled it to the focused field,
     * which cut the label off at the top. [heights] are the window heights that are laid out one
     * after the other (first the full screen, then what the keyboard leaves); [errorAt] is the
     * step before which the error line shows. Whatever the order is, the end state must show the
     * label (no error) or the box and the error line (error), and everything if it fits at all.
     */
    private fun assertAfterWindowResizes(heights: List<Int>, errorAt: Int?, scale: Float = 1f) {
        RuntimeEnvironment.setFontScale(scale)
        releaseHosts()
        val dialog = showDialog()
        val layout = dialog.findViewById<TextInputLayout>(R.id.pageLayout)!!
        val edit = dialog.findViewById<TextInputEditText>(R.id.pageEdit)!!
        val scroll = layout.parent as ScrollView
        assertTrue("the field has the focus", edit.hasFocus())
        heights.forEachIndexed { step, px ->
            if (errorAt == step) layout.error = "Enter a number from 1 to 14"
            measureDialog(dialog, px)
            shadowOf(android.os.Looper.getMainLooper()).idle()
        }
        val error = dialog.findViewById<View>(com.google.android.material.R.id.textinput_error)!!
        val content = scroll.getChildAt(0)
        val contentHeight = content.height + scroll.paddingTop + scroll.paddingBottom
        val state = "scale $scale, heights $heights, error at $errorAt: viewport ${scroll.height} px," +
            " content $contentHeight px, scrollY ${scroll.scrollY}"
        val visibleTop = scroll.scrollY
        val visibleBottom = scroll.scrollY + scroll.height
        val fits = contentHeight <= scroll.height
        // A window that leaves less than the box has no room for any layout.
        if (scroll.height < edit.height) return
        val boxTop = edit.topInScroll(scroll)
        // Box and error line may not both fit into a window this short: the error line wins.
        val boxAndErrorFit = errorAt == null ||
            error.topInScroll(scroll) + error.height - boxTop <= scroll.height
        if (boxAndErrorFit) {
            assertTrue("box is cut off ($state)", boxTop >= visibleTop && boxTop + edit.height <= visibleBottom)
        }
        if (errorAt != null) {
            val errorBottom = error.topInScroll(scroll) + error.height
            assertTrue("error line is cut off ($state)", errorBottom <= visibleBottom)
        }
        if (errorAt == null || fits) {
            assertTrue("label is cut off ($state)", layout.topInScroll(scroll) >= visibleTop)
        }
    }

    /**
     * The window the keyboard leaves is not known: every height from "a field and nothing else"
     * up to "everything fits" is a possible end of the resize.
     */
    private val imeSteps = (320..722 step 18).flatMap { end ->
        listOf(listOf(2000, end), listOf(2000, 722, end))
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitKeyboardResizeAfterShowKeepsLabelAndBox() {
        for (steps in imeSteps) assertAfterWindowResizes(steps, errorAt = null)
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitKeyboardResizeAfterShowKeepsBoxAndErrorLine() {
        for (steps in imeSteps) {
            assertAfterWindowResizes(steps, errorAt = 0)
            assertAfterWindowResizes(steps, errorAt = steps.size - 1)
        }
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-night-xhdpi")
    fun portraitDarkKeyboardResizeAfterShow() {
        for (steps in imeSteps) assertAfterWindowResizes(steps, errorAt = steps.size - 1)
    }

    @Test
    @Config(qualifiers = "en-w384dp-h640dp-port-xhdpi")
    fun portraitLargeFontKeyboardResizeAfterShow() {
        for (scale in floatArrayOf(1.35f, 2.0f)) {
            for (steps in imeSteps) {
                assertAfterWindowResizes(steps, errorAt = null, scale = scale)
                assertAfterWindowResizes(steps, errorAt = steps.size - 1, scale = scale)
            }
        }
    }

    private fun View.topInScroll(scroll: ScrollView): Int {
        var top = 0
        var view: View = this
        while (view !== scroll) {
            top += view.top
            view = view.parent as View
        }
        return top
    }

    private fun View.bottomInScroll(scroll: ScrollView): Int {
        var bottom = this.height
        var view: View = this
        while (view !== scroll) {
            bottom += view.top
            view = view.parent as View
        }
        return bottom
    }
}

/** A plain host: the real viewer binds the PDF service as soon as it is created. */
class DialogHost : AppCompatActivity()
