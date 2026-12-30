/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import me.zhanghai.android.files.provider.common.PosixFileType
import org.junit.Assert.assertEquals
import org.junit.Test

class EntryMergingTest {
    private fun entry(
        name: String,
        position: Int,
        size: Long = 0,
        hardLinkTarget: String? = null,
        type: PosixFileType = PosixFileType.REGULAR_FILE
    ) = ReadArchive.Entry(
        name, false, null, null, null, type, size, null, null, emptySet(), null, position,
        hardLinkTarget
    )

    private fun merge(isLastWinning: Boolean, vararg entries: ReadArchive.Entry) =
        mergeEntries<String>(entries.toList(), isLastWinning, { it.isEmpty() }) {
            it.removePrefix("./")
        }.mapValues { it.value.dataPosition }

    @Test
    fun firstOrLastVersionWins() {
        val entries = arrayOf(entry("a", 0, 1), entry("./a", 1, 2))
        assertEquals(mapOf("a" to 0), merge(false, *entries))
        assertEquals(mapOf("a" to 1), merge(true, *entries))
    }

    @Test
    fun hardLinkGetsTheVersionBeforeIt() {
        assertEquals(
            mapOf("a" to 3, "b" to 0, "c" to 0),
            merge(
                true, entry("a", 0, 1), entry("b", 1, hardLinkTarget = "./a"),
                entry("c", 2, hardLinkTarget = "b"), entry("a", 3, 1)
            )
        )
    }

    @Test
    fun hardLinkWithoutTargetHasNoData() {
        assertEquals(
            mapOf("a" to -1, "b" to -1, "d" to 2, "c" to -1),
            merge(
                true, entry("a", 0, hardLinkTarget = "a"), entry("b", 1, hardLinkTarget = "x"),
                entry("d", 2, type = PosixFileType.DIRECTORY),
                entry("c", 3, hardLinkTarget = "d")
            )
        )
    }

    @Test
    fun hardLinkWithDataKeepsIt() {
        assertEquals(
            mapOf("a" to 0, "b" to 1),
            merge(true, entry("a", 0, 1), entry("b", 1, 5, "a"))
        )
    }
}
