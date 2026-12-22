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
import me.zhanghai.android.files.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    private fun showDialog(): AppCompatDialog {
        val activity = Robolectric.buildActivity(DialogHost::class.java).setup().get()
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
