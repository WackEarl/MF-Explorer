/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRenameOrderTest {
    /** Simulates the steps on a map and checks that nothing is overwritten. */
    private fun simulate(
        initial: Map<String, String>,
        requests: List<RenameRequest>,
        occupied: Set<String> = emptySet()
    ): Map<String, String> {
        val names = initial.toMutableMap() // name -> content
        val temporary = mutableMapOf<Int, String>()
        val steps = BatchRenameOrder.order(requests, occupied)
        for (step in steps) {
            when (step) {
                is RenameStep.Rename -> {
                    assertFalse("target ${step.to} occupied", step.to in names)
                    names[step.to] = names.remove(step.from)!!
                }
                is RenameStep.ToTemporary -> {
                    val temp = "#tmp${step.index}"
                    temporary[step.index] = temp
                    names[temp] = names.remove(step.from)!!
                }
                is RenameStep.FromTemporary -> {
                    assertFalse("target ${step.to} occupied", step.to in names)
                    names[step.to] = names.remove(temporary.getValue(step.index))!!
                }
            }
        }
        assertTrue(temporary.values.none { it in names })
        return names
    }

    private fun requests(vararg pairs: Pair<String, String>) =
        pairs.mapIndexed { i, (from, to) -> RenameRequest(i, from, to) }

    @Test
    fun independentRenamesNeedNoTemporaryNames() {
        val steps = BatchRenameOrder.order(requests("a" to "x", "b" to "y"))
        assertEquals(2, steps.size)
        assertTrue(steps.all { it is RenameStep.Rename })
    }

    @Test
    fun swapUsesOneTemporaryName() {
        val steps = BatchRenameOrder.order(requests("a" to "b", "b" to "a"))
        assertEquals(1, steps.count { it is RenameStep.ToTemporary })
        assertEquals(
            mapOf("b" to "A", "a" to "B"),
            simulate(mapOf("a" to "A", "b" to "B"), requests("a" to "b", "b" to "a"))
        )
    }

    @Test
    fun chainIsOrderedFromTheEnd() {
        val r = requests("1" to "2", "2" to "3", "3" to "4")
        val steps = BatchRenameOrder.order(r)
        assertTrue(steps.all { it is RenameStep.Rename })
        assertEquals(listOf(2, 1, 0), steps.map { (it as RenameStep.Rename).index })
        assertEquals(mapOf("2" to "A", "3" to "B", "4" to "C"), simulate(mapOf("1" to "A", "2" to "B", "3" to "C"), r))
    }

    @Test
    fun cycleOfThree() {
        val r = requests("a" to "b", "b" to "c", "c" to "a")
        assertEquals(
            mapOf("b" to "A", "c" to "B", "a" to "C"),
            simulate(mapOf("a" to "A", "b" to "B", "c" to "C"), r)
        )
    }

    @Test
    fun cyclePlusChainWaitingOnIt() {
        // A swap a <-> b, and a chain 2 -> 3 -> 4 whose first target is free.
        val r = requests("a" to "b", "b" to "a", "2" to "3", "3" to "4")
        assertEquals(
            mapOf("b" to "A", "a" to "B", "3" to "C", "4" to "D"),
            simulate(mapOf("a" to "A", "b" to "B", "2" to "C", "3" to "D"), r)
        )
    }

    @Test
    fun unchangedItemsAreNotMoved() {
        val steps = BatchRenameOrder.order(requests("a" to "a", "b" to "c"))
        assertEquals(1, steps.size)
    }
}
