/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Architecture review O-3: SimpleAdapter.replace() called notifyDataSetChanged(). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SimpleAdapterReplaceTest {
    private data class Item(val id: Long, val text: String)

    private class TestAdapter(private val stableIds: Boolean, private val header: Int = 0) :
        SimpleAdapter<Item, RecyclerView.ViewHolder>() {
        override val hasStableIds: Boolean
            get() = stableIds

        override val headerCount: Int
            get() = header

        override fun getItemId(position: Int): Long =
            if (stableIds) getItem(position).id else RecyclerView.NO_ID

        override fun getItemId(item: Item): Long = item.id

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {}
    }

    private class RecordingObserver : RecyclerView.AdapterDataObserver() {
        val events = mutableListOf<String>()

        override fun onChanged() {
            events += "changed"
        }

        override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
            events += "changed $positionStart $itemCount"
        }

        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
            events += "inserted $positionStart $itemCount"
        }

        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) {
            events += "removed $positionStart $itemCount"
        }

        override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) {
            events += "moved $fromPosition $toPosition"
        }
    }

    private fun eventsOf(
        stableIds: Boolean,
        old: List<Item>,
        new: List<Item>,
        header: Int = 0
    ): Pair<List<String>, List<Item>> {
        val adapter = TestAdapter(stableIds, header).apply { replace(old) }
        val observer = RecordingObserver()
        adapter.registerAdapterDataObserver(observer)
        adapter.replace(new)
        return observer.events to adapter.list
    }

    private val a = Item(1, "a")
    private val b = Item(2, "b")
    private val c = Item(3, "c")

    @Test
    fun replacingWithTheSameListNotifiesNothing() {
        val (events, list) = eventsOf(true, listOf(a, b, c), listOf(a.copy(), b.copy(), c.copy()))

        assertEquals(emptyList<String>(), events)
        assertEquals(listOf(a, b, c), list)
    }

    @Test
    fun anInsertedItemIsReportedAsAnInsertion() {
        val (events, list) = eventsOf(true, listOf(a, c), listOf(a, b, c))

        assertEquals(listOf("inserted 1 1"), events)
        assertEquals(listOf(a, b, c), list)
    }

    @Test
    fun aRemovedItemIsReportedAsARemoval() {
        val (events, _) = eventsOf(true, listOf(a, b, c), listOf(a, c))

        assertEquals(listOf("removed 1 1"), events)
    }

    @Test
    fun aChangedItemIsReportedAsAChangeOfThatItem() {
        val changedB = b.copy(text = "b2")
        val (events, list) = eventsOf(true, listOf(a, b, c), listOf(a, changedB, c))

        assertEquals(listOf("changed 1 1"), events)
        assertEquals(listOf(a, changedB, c), list)
    }

    @Test
    fun aMovedItemIsReportedAsAMove() {
        val (events, list) = eventsOf(true, listOf(a, b, c), listOf(c, a, b))

        assertEquals(listOf("moved 2 0"), events)
        assertEquals(listOf(c, a, b), list)
    }

    @Test
    fun withoutStableIdsEqualItemsAreMatched() {
        val (events, _) = eventsOf(false, listOf(a, b), listOf(a, c, b))

        assertEquals(listOf("inserted 1 1"), events)
    }

    @Test
    fun rowsBeforeTheListShiftEveryNotification() {
        val changedB = b.copy(text = "b2")

        assertEquals(listOf("inserted 3 1"), eventsOf(true, listOf(a, c), listOf(a, b, c), 2).first)
        assertEquals(listOf("removed 3 1"), eventsOf(true, listOf(a, b, c), listOf(a, c), 2).first)
        assertEquals(
            listOf("changed 3 1"), eventsOf(true, listOf(a, b, c), listOf(a, changedB, c), 2).first
        )
        assertEquals(
            listOf("moved 4 2"), eventsOf(true, listOf(a, b, c), listOf(c, a, b), 2).first
        )
    }
}
