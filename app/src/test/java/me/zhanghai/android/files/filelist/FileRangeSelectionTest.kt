/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FileRangeSelectionTest {
    @Test
    fun selectsOnlyTheTargetWhenThereIsNoAnchor() {
        assertEquals(
            3..3,
            FileRangeSelection.indices(
                itemCount = 10,
                anchorIndex = FileRangeSelection.NO_POSITION,
                targetIndex = 3
            )
        )
    }

    @Test
    fun selectsOnlyTheTargetWhenTheAnchorLeftTheList() {
        assertEquals(
            2..2,
            FileRangeSelection.indices(itemCount = 5, anchorIndex = 8, targetIndex = 2)
        )
        assertEquals(
            0..0,
            FileRangeSelection.indices(itemCount = 5, anchorIndex = -2, targetIndex = 0)
        )
    }

    @Test
    fun selectsFromAnchorToALaterTarget() {
        assertEquals(
            2..7,
            FileRangeSelection.indices(itemCount = 10, anchorIndex = 2, targetIndex = 7)
        )
    }

    @Test
    fun selectsFromALaterAnchorBackToTheTarget() {
        assertEquals(
            2..7,
            FileRangeSelection.indices(itemCount = 10, anchorIndex = 7, targetIndex = 2)
        )
    }

    @Test
    fun includesTheAnchorAndTheTargetWhenTheyAreTheSame() {
        assertEquals(
            4..4,
            FileRangeSelection.indices(itemCount = 10, anchorIndex = 4, targetIndex = 4)
        )
    }

    @Test
    fun coversTheWholeListFromTheFirstToTheLastItem() {
        assertEquals(
            0..9,
            FileRangeSelection.indices(itemCount = 10, anchorIndex = 0, targetIndex = 9)
        )
        assertEquals(
            0..9,
            FileRangeSelection.indices(itemCount = 10, anchorIndex = 9, targetIndex = 0)
        )
    }

    @Test
    fun returnsNullWhenTheListIsEmpty() {
        assertNull(FileRangeSelection.indices(itemCount = 0, anchorIndex = 0, targetIndex = 0))
    }

    @Test
    fun returnsNullWhenTheTargetIsOutOfBounds() {
        assertNull(FileRangeSelection.indices(itemCount = 5, anchorIndex = 0, targetIndex = -1))
        assertNull(FileRangeSelection.indices(itemCount = 5, anchorIndex = 0, targetIndex = 5))
    }

    @Test
    fun worksForASingleItemList() {
        assertEquals(
            0..0,
            FileRangeSelection.indices(
                itemCount = 1,
                anchorIndex = FileRangeSelection.NO_POSITION,
                targetIndex = 0
            )
        )
        assertEquals(
            0..0,
            FileRangeSelection.indices(itemCount = 1, anchorIndex = 0, targetIndex = 0)
        )
    }
}
