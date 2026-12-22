/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en")
class PdfPageAtViewCenterTest {
    // Go to page 7 (index 6): the page before leaves a strip at the top, the target fills the rest.
    @Test
    fun aJumpToAPageNamesThatPageNotTheStripAboveIt() {
        val page = pageAtViewCenter(
            pages = intArrayOf(5, 6, 7),
            tops = floatArrayOf(-1700f, 40f, 1800f),
            bottoms = floatArrayOf(30f, 1750f, 3500f),
            viewHeight = 1200f
        )
        assertEquals(6, page)
        assertEquals(
            "Page 7 of 14",
            RuntimeEnvironment.getApplication().pdfPageIndicator(page!!, 14)
        )
    }

    @Test
    fun withSmallPagesTheOneAtTheCentreIsMeantNotTheFirstOne() {
        assertEquals(
            2,
            pageAtViewCenter(
                pages = intArrayOf(1, 2, 3),
                tops = floatArrayOf(0f, 400f, 800f),
                bottoms = floatArrayOf(380f, 780f, 1180f),
                viewHeight = 1000f
            )
        )
    }

    @Test
    fun withoutAPageAtTheCentreTheNearestOneWinsAndATieTakesTheLowerPage() {
        assertEquals(
            4,
            pageAtViewCenter(
                intArrayOf(3, 4), floatArrayOf(0f, 600f), floatArrayOf(300f, 900f), 1000f
            )
        )
        assertEquals(
            3,
            pageAtViewCenter(
                intArrayOf(4, 3), floatArrayOf(600f, 0f), floatArrayOf(1000f, 400f), 1000f
            )
        )
        assertNull(pageAtViewCenter(intArrayOf(), floatArrayOf(), floatArrayOf(), 1000f))
    }
}
