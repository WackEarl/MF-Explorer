/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.nio.charset.StandardCharsets.ISO_8859_1
import java.nio.charset.StandardCharsets.UTF_8
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextEncodingTest {
    @Test
    fun validUtf8IsReadCompletely() {
        val text = "Gr\u00fc\u00dfe"

        val decoded = decodeText(text.toByteArray(UTF_8), UTF_8)

        assertTrue(decoded.isValid)
        assertEquals(text, decoded.text)
    }

    @Test
    fun anEmptyFileIsValid() {
        val decoded = decodeText(ByteArray(0), UTF_8)

        assertTrue(decoded.isValid)
        assertEquals("", decoded.text)
    }

    @Test
    fun latin1ReadAsUtf8IsInvalidAndShownAsBefore() {
        val bytes = "Gr\u00fc\u00dfe".toByteArray(ISO_8859_1)

        val decoded = decodeText(bytes, UTF_8)

        assertFalse(decoded.isValid)
        assertEquals(String(bytes, UTF_8), decoded.text)
    }

    @Test
    fun latin1ReadAsLatin1IsValid() {
        val text = "Gr\u00fc\u00dfe"

        val decoded = decodeText(text.toByteArray(ISO_8859_1), ISO_8859_1)

        assertTrue(decoded.isValid)
        assertEquals(text, decoded.text)
    }

    @Test
    fun truncatedUtf8AtTheEndIsInvalid() {
        val bytes = "a\u00fc".toByteArray(UTF_8)

        assertFalse(decodeText(bytes.copyOf(bytes.size - 1), UTF_8).isValid)
    }

    @Test
    fun charactersOutsideTheEncodingCannotBeEncoded() {
        assertFalse(canEncodeText("\u20ac", ISO_8859_1))
        assertTrue(canEncodeText("\u00fc", ISO_8859_1))
    }
}
