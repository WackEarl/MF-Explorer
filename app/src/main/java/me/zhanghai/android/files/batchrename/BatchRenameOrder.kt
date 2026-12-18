/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

/** A rename inside one folder, identified by the index of the batch item. */
class RenameRequest(val index: Int, val from: String, val to: String)

sealed class RenameStep {
    /** Rename the item [index] from [from] to [to]. */
    class Rename(val index: Int, val from: String, val to: String) : RenameStep()
    /** Move the item [index] from [from] to a temporary name, to break a cycle. */
    class ToTemporary(val index: Int, val from: String) : RenameStep()
    /** Move the item [index] from its temporary name to [to]. */
    class FromTemporary(val index: Int, val to: String) : RenameStep()
}

/**
 * Orders the renames of one folder so that no rename overwrites another item of the batch: an item
 * is renamed once no other item of the batch still sits at its target. Cycles such as a -> b,
 * b -> a are broken by moving one item to a temporary name first; it is moved to its final name
 * once that is free.
 *
 * [occupied] are names of items of the batch that keep their name; a request targeting one of them
 * is left as it is and fails at runtime like any conflict (the preview reports it as duplicate).
 */
object BatchRenameOrder {
    fun order(requests: List<RenameRequest>, occupied: Set<String> = emptySet()): List<RenameStep> {
        val steps = mutableListOf<RenameStep>()
        val pending = requests.filter { it.from != it.to }.toMutableList()
        // Names still held by pending items.
        val held = (pending.map { it.from } + occupied).toMutableSet()
        // Items parked under a temporary name, waiting for their final name.
        val temporary = mutableListOf<RenameRequest>()
        fun finishTemporary() {
            var progressed = true
            while (progressed) {
                progressed = false
                val iterator = temporary.iterator()
                while (iterator.hasNext()) {
                    val item = iterator.next()
                    if (item.to !in held) {
                        steps += RenameStep.FromTemporary(item.index, item.to)
                        iterator.remove()
                        progressed = true
                    }
                }
            }
        }
        while (pending.isNotEmpty()) {
            finishTemporary()
            val ready = pending.filter { it.to !in held }
            if (ready.isNotEmpty()) {
                for (request in ready) {
                    steps += RenameStep.Rename(request.index, request.from, request.to)
                    held.remove(request.from)
                    pending.remove(request)
                }
                continue
            }
            val request = pending.first()
            steps += RenameStep.ToTemporary(request.index, request.from)
            held.remove(request.from)
            pending.remove(request)
            temporary += request
        }
        finishTemporary()
        // Only possible if a target is kept by an unchanged item; try anyway so that it fails
        // visibly instead of leaving the item under its temporary name.
        for (item in temporary) {
            steps += RenameStep.FromTemporary(item.index, item.to)
        }
        return steps
    }
}
