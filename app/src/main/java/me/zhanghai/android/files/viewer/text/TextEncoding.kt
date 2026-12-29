/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

// Holds the decoding and encoding functions besides their result type.
@file:Suppress("MatchingDeclarationName")

package me.zhanghai.android.files.viewer.text

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** Text read from bytes. Not a data class, so that every reading is told apart. */
internal class DecodedText(val text: String, val isValid: Boolean)

/** Reads [bytes], and tells whether no character was lost or replaced on the way. */
internal fun decodeText(bytes: ByteArray, charset: Charset): DecodedText =
    try {
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        DecodedText(decoder.decode(ByteBuffer.wrap(bytes)).toString(), true)
    } catch (ignored: CharacterCodingException) {
        DecodedText(String(bytes, charset), false)
    }

internal fun canEncodeText(text: String, charset: Charset): Boolean =
    charset.newEncoder().canEncode(text)
