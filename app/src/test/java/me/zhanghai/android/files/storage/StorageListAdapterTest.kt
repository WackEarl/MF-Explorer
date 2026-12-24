/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.h6ah4i.android.widget.advrecyclerview.draggable.ItemDraggableRange
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.smb.client.Authority
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * The notice row of the storage list (#537) is part of the list, but it is no storage: it cannot be
 * dragged or dropped on, and the positions of the storages still count from 0.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageListAdapterTest {
    private val moves = mutableListOf<Pair<Int, Int>>()

    private val adapter = StorageListAdapter(object : StorageListAdapter.Listener {
        override fun editStorage(storage: Storage) {
            // Not under test.
        }

        override fun onResetStorageSecretsClicked() {
            // Not under test.
        }

        override fun moveStorage(fromPosition: Int, toPosition: Int) {
            moves += fromPosition to toPosition
        }
    })

    private val parent: RecyclerView
        get() = RecyclerView(
            ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.Theme_MaterialFiles)
        ).apply { layoutManager = LinearLayoutManager(context) }

    @Before
    fun setUp() {
        adapter.replace(
            (1..3).map {
                SmbServer(
                    it.toLong(), "Server $it", Authority("smb$it.example.test", 445, "a", "W"),
                    "secret", "share"
                )
            }
        )
    }

    @Test
    fun withoutTheNoticeThereAreOnlyStorages() {
        assertEquals(3, adapter.itemCount)
        assertEquals(1L, adapter.getItemId(0))
    }

    @Test
    fun theNoticeIsTheFirstRowAndAddsOne() {
        adapter.isNoticeVisible = true

        assertEquals(4, adapter.itemCount)
        assertTrue(adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
            is StorageListAdapter.NoticeViewHolder)
        for (position in 1..3) {
            assertTrue(adapter.onCreateViewHolder(parent, adapter.getItemViewType(position))
                is StorageListAdapter.StorageViewHolder)
            assertEquals(position.toLong(), adapter.getItemId(position))
        }
    }

    @Test
    fun theNoticeIdIsNoStorageId() {
        adapter.replace(
            listOf(0L, -1L, 1L).map {
                SmbServer(
                    it, "Server $it", Authority("smb.example.test", 445, "a", "W"), "secret", "share"
                )
            }
        )
        adapter.isNoticeVisible = true

        val ids = (0 until adapter.itemCount).map { adapter.getItemId(it) }

        assertEquals(4, ids.toSet().size)
    }

    @Test
    fun theNoticeCannotBeDragged() {
        adapter.isNoticeVisible = true
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))

        assertFalse(adapter.onCheckCanStartDrag(holder, 0, 1, 1))
    }

    @Test
    fun nothingCanBeDroppedOnTheNotice() {
        adapter.isNoticeVisible = true

        assertFalse(adapter.onCheckCanDrop(2, 0))
        assertFalse(adapter.onCheckCanDrop(0, 2))
        assertTrue(adapter.onCheckCanDrop(2, 1))
        assertTrue(adapter.onCheckCanDrop(1, 3))
    }

    @Test
    fun theDraggableRangeStartsAfterTheNotice() {
        adapter.isNoticeVisible = true
        val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(1))

        val range: ItemDraggableRange = adapter.onGetItemDraggableRange(holder, 1)

        assertEquals(1, range.start)
        assertEquals(3, range.end)
    }

    @Test
    fun movesCountFromTheFirstStorageNotFromTheNotice() {
        adapter.isNoticeVisible = true

        adapter.onMoveItem(3, 1)

        assertEquals(listOf(2 to 0), moves)
    }

    @Test
    fun noOffsetIsLeftWhenTheNoticeGoesAway() {
        adapter.isNoticeVisible = true
        adapter.isNoticeVisible = false

        adapter.onMoveItem(2, 0)

        assertEquals(listOf(2 to 0), moves)
        assertEquals(3, adapter.itemCount)
        assertEquals(0, adapter.onGetItemDraggableRange(
            adapter.onCreateViewHolder(parent, adapter.getItemViewType(0)), 0
        ).start)
        assertTrue(adapter.onCheckCanDrop(2, 0))
    }

    @Test
    fun movesAreUnchangedWithoutTheNotice() {
        adapter.onMoveItem(2, 0)

        assertEquals(listOf(2 to 0), moves)
        assertEquals(0, adapter.onGetItemDraggableRange(
            adapter.onCreateViewHolder(parent, adapter.getItemViewType(0)), 0
        ).start)
        assertTrue(adapter.onCheckCanDrop(2, 0))
    }
}
