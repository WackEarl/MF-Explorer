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
class PdfReadingAidsTest {
    private val context = RuntimeEnvironment.getApplication()

    @Test
    fun validPageNumbersAreAccepted() {
        assertEquals(1, parsePageNumber("1", 12))
        assertEquals(7, parsePageNumber("7", 12))
        assertEquals(12, parsePageNumber("12", 12))
        assertEquals(5, parsePageNumber(" 5 ", 12))
        assertEquals(3, parsePageNumber("003", 12))
    }

    @Test
    fun everythingElseIsRejected() {
        for (input in listOf(
            null, "", "  ", "0", "13", "-1", "-0", "abc", "1a", "1.5", "1,5", "1 2",
            "2147483648", "99999999999999999999", "-2147483649"
        )) {
            assertNull("input: $input", parsePageNumber(input, 12))
        }
    }

    @Test
    fun aDocumentWithoutPagesAcceptsNothing() {
        assertNull(parsePageNumber("1", 0))
    }

    @Test
    fun pageIndicatorIsOneBasedInEnglish() {
        assertEquals("Page 1 of 12", context.pdfPageIndicator(0, 12))
        assertEquals("Page 3 of 12", context.pdfPageIndicator(2, 12))
        assertEquals("Page 12 of 12", context.pdfPageIndicator(11, 12))
    }

    @Test
    fun pageIndicatorStaysWithinTheDocument() {
        assertEquals("Page 1 of 12", context.pdfPageIndicator(-1, 12))
        assertEquals("Page 12 of 12", context.pdfPageIndicator(40, 12))
    }

    @Test
    @Config(qualifiers = "de")
    fun pageIndicatorIsGermanInGerman() {
        assertEquals("Seite 3 von 12", context.pdfPageIndicator(2, 12))
    }
}
