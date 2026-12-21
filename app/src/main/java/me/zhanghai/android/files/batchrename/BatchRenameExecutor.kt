/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.io.IOException

/** One item to rename inside the folder [parent]. */
class BatchRenameEntry(val parent: String, val from: String, val newName: String)

/** The file operations the batch rename needs, abstracted so it can be unit tested. */
interface BatchRenameFileSystem {
    /** Whether [parent]/[name] exists (without following links). */
    @Throws(IOException::class)
    fun exists(parent: String, name: String): Boolean

    /** Renames [parent]/[from] to [parent]/[to]; fails if the target exists. */
    @Throws(IOException::class)
    fun move(parent: String, from: String, to: String)

    /** Whether [parent]/[name] is a folder (without following links). */
    @Throws(IOException::class)
    fun isDirectory(parent: String, name: String): Boolean

    /** Whether [parent]/[name] is a folder even when it is a symbolic link to one. */
    @Throws(IOException::class)
    fun isDirectoryFollowingLinks(parent: String, name: String): Boolean =
        isDirectory(parent, name)

    /** Deletes [parent]/[name]; folders with their content. */
    @Throws(IOException::class)
    fun delete(parent: String, name: String)
}

/** What the user decided for a name that is already taken. */
sealed class BatchRenameConflictDecision {
    /**
     * Replace the existing file: it is moved aside first and only deleted once the item is in
     * place. [all]: also for later conflicts.
     */
    class Replace(val all: Boolean = false) : BatchRenameConflictDecision()
    /** Rename to [name] instead. */
    class Rename(val name: String) : BatchRenameConflictDecision()
    /** Keep the item's current name. [all]: also for later conflicts. */
    class Skip(val all: Boolean = false) : BatchRenameConflictDecision()
    /** Stop the batch; items not renamed yet keep their current names. */
    object Cancel : BatchRenameConflictDecision()
}

interface BatchRenameConflictHandler {
    /**
     * Asks about [parent]/[target] being taken by something outside this batch.
     * [current] is the name the item has now (its temporary name).
     */
    @Throws(IOException::class)
    fun onConflict(
        parent: String,
        source: String,
        current: String,
        target: String,
        allowReplace: Boolean,
        suggestedName: String
    ): BatchRenameConflictDecision

    /** Reports a failed rename; returns true to retry. */
    @Throws(IOException::class)
    fun onError(parent: String, source: String, target: String, exception: IOException): Boolean
}

enum class BatchRenameOutcome {
    RENAMED,
    UNCHANGED,
    SKIPPED,
    FAILED,
    NOT_RUN
}

class BatchRenameResult(
    val outcomes: List<BatchRenameOutcome>,
    val finalNames: List<String>,
    val canceled: Boolean,
    /** Temporary names of items that could not be put back, e.g. after an error. */
    val leftoverTemporaryNames: List<String> = emptyList(),
    /** An unexpected error that stopped the batch; the parked items were put back first. */
    val error: Exception? = null
) {
    val renamedCount: Int
        get() = outcomes.count { it == BatchRenameOutcome.RENAMED }
}

/**
 * Renames a batch safely:
 * 1. Every item that changes is first moved to a unique temporary name. Afterwards none of the
 *    original names of changing items is occupied by the batch, so swaps (a -> b, b -> a) and
 *    chains (1 -> 2, 2 -> 3) cannot overwrite each other.
 * 2. The temporary names are moved to the final names in an order where an item goes first once no
 *    item of the batch still waits for its target or sits there.
 * A final name taken by something outside the batch asks the conflict handler. A replaced file is
 * moved aside, deleted after the item took its name, and moved back if that does not happen.
 * An item that is skipped or
 * fails goes back to its original name, or gets a numbered variant if another item of
 * the batch took that name in the meantime.
 */
class BatchRenameExecutor(
    private val fileSystem: BatchRenameFileSystem,
    private val conflicts: BatchRenameConflictHandler,
    private val temporaryName: ((Int) -> String)? = null,
    private val checkInterrupted: () -> Unit = {}
) {
    private class Item(val index: Int, val entry: BatchRenameEntry) {
        val parent = entry.parent
        val from = entry.from
        var current = entry.from
        var target = entry.newName
        var temporary: String? = null
        /** Temporary name of a replaced file that was moved aside and not deleted yet. */
        var backup: String? = null
        /** The name [backup] goes back to if the item cannot take it. */
        var backupTarget: String? = null
        var outcome = BatchRenameOutcome.NOT_RUN
        val changed: Boolean
            get() = from != entry.newName
    }

    private var replaceAll = false
    private var skipAll = false
    private var canceled = false

    /**
     * Runs the batch. Never throws for errors of the file system or the conflict handler: an
     * unexpected error is returned in [BatchRenameResult.error] after every parked item was put
     * back, so that the caller can report both the error and any item left under a temporary name.
     */
    fun execute(entries: List<BatchRenameEntry>): BatchRenameResult {
        val items = entries.mapIndexed { index, entry -> Item(index, entry) }
        for (item in items) {
            if (!item.changed) {
                item.outcome = BatchRenameOutcome.UNCHANGED
            }
        }
        var error: Exception? = null
        try {
            // Phase 1: park every changing item under a temporary name.
            for (item in items.filter { it.changed }) {
                checkInterrupted()
                val temporary = freeTemporaryName(item.parent, item.from)
                if (moveWithRetry(item, item.from, temporary)) {
                    item.temporary = temporary
                    item.current = temporary
                } else {
                    item.outcome = BatchRenameOutcome.FAILED
                }
            }
            // Phase 2: move to the final names, folder by folder.
            for ((_, folderItems) in items.filter { it.temporary != null }.groupBy { it.parent }) {
                placeFolder(folderItems, items)
            }
        } catch (e: Exception) {
            if (!canceled && e !is java.io.InterruptedIOException) {
                error = e
            } else {
                canceled = true
            }
        } finally {
            // A replaced file whose item never arrived gets its name back first.
            for (item in items.filter { it.backup != null && it.temporary != null }) {
                rollbackBackup(item)
            }
            // Whatever is still parked goes back to its original name, also after an error.
            for (item in items.filter { it.temporary != null }) {
                restore(item, items)
            }
        }
        return BatchRenameResult(
            items.map { it.outcome }, items.map { it.current }, canceled,
            items.filter { it.temporary != null }.map { leftoverName(it.parent, it.current) } +
                items.mapNotNull { item -> item.backup?.let { leftoverName(item.parent, it) } },
            error
        )
    }

    private fun placeFolder(folderItems: List<Item>, all: List<Item>) {
        val byIndex = folderItems.associateBy { it.index }
        val requests = folderItems.map { RenameRequest(it.index, it.from, it.target) }
        // Names kept by items of the batch in this folder that are not moving.
        val kept = all.filter { it.parent == folderItems.first().parent && it.temporary == null }
            .map { it.current }.toSet()
        for (step in BatchRenameOrder.order(requests, kept)) {
            checkInterrupted()
            if (canceled) {
                return
            }
            val (index, to) = when (step) {
                is RenameStep.Rename -> step.index to step.to
                is RenameStep.FromTemporary -> step.index to step.to
                is RenameStep.ToTemporary -> continue
            }
            val item = byIndex.getValue(index)
            if (item.temporary == null) {
                continue
            }
            item.target = to
            place(item, all)
        }
    }

    private fun place(item: Item, all: List<Item>) {
        var target = item.target
        while (true) {
            checkInterrupted()
            val occupiedByOther = all.any {
                it !== item && it.parent == item.parent && it.current == target
            }
            val exists = try {
                fileSystem.exists(item.parent, target)
            } catch (e: java.io.InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                // Unknown is not free: retry or give up on this item.
                if (conflicts.onError(item.parent, item.current, target, e)) {
                    continue
                }
                item.outcome = BatchRenameOutcome.FAILED
                return
            }
            if (exists || occupiedByOther) {
                // Replace is only offered when the item and the existing file are both files.
                val allowReplace = isFile(item.parent, item.current) && isFile(item.parent, target)
                val decision = if (replaceAll && allowReplace) {
                    BatchRenameConflictDecision.Replace(true)
                } else if (skipAll) {
                    BatchRenameConflictDecision.Skip(true)
                } else {
                    conflicts.onConflict(
                        item.parent, item.from, item.current, target, allowReplace,
                        suggestedName(item, target, all)
                    )
                }
                when (decision) {
                    is BatchRenameConflictDecision.Replace -> {
                        if (!allowReplace) {
                            // Never merge folders or replace across types.
                            continue
                        }
                        if (decision.all) {
                            replaceAll = true
                        }
                        // Moved aside, not deleted: it comes back if the item cannot take its name.
                        val backup = freeTemporaryName(item.parent, target)
                        if (!moveWithRetry(item, target, backup)) {
                            item.outcome = BatchRenameOutcome.FAILED
                            return
                        }
                        item.backup = backup
                        item.backupTarget = target
                    }
                    is BatchRenameConflictDecision.Rename -> {
                        if (BatchRenamePlanner.problemOf(decision.name) != null) {
                            continue
                        }
                        target = decision.name
                        continue
                    }
                    is BatchRenameConflictDecision.Skip -> {
                        if (decision.all) {
                            skipAll = true
                        }
                        item.outcome = BatchRenameOutcome.SKIPPED
                        return
                    }
                    BatchRenameConflictDecision.Cancel -> {
                        canceled = true
                        return
                    }
                }
            }
            if (moveWithRetry(item, item.current, target)) {
                item.current = target
                item.temporary = null
                item.outcome = BatchRenameOutcome.RENAMED
                discardBackup(item)
            } else {
                item.outcome = BatchRenameOutcome.FAILED
                rollbackBackup(item)
            }
            return
        }
    }

    /** Deletes the replaced file once the item has its name; a kept one is reported. */
    private fun discardBackup(item: Item) {
        val backup = item.backup ?: return
        while (true) {
            try {
                fileSystem.delete(item.parent, backup)
                item.backup = null
                return
            } catch (e: java.io.InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                if (!conflicts.onError(item.parent, backup, backup, e)) {
                    return
                }
            }
        }
    }

    /** Gives the replaced file its name back. Never asks: nothing may stop a rollback. */
    private fun rollbackBackup(item: Item) {
        val backup = item.backup ?: return
        val target = item.backupTarget ?: return
        try {
            fileSystem.move(item.parent, backup, target)
            item.backup = null
        } catch (e: IOException) {
            // Stays under the temporary name and is reported, like in restore().
        }
    }

    /** Moves a parked item back to its original name, or to a numbered variant if that is taken. */
    private fun restore(item: Item, all: List<Item>) {
        val temporary = item.temporary ?: return
        var name = item.from
        var counter = 1
        while (true) {
            val taken = all.any { it !== item && it.parent == item.parent && it.current == name } ||
                try {
                    fileSystem.exists(item.parent, name)
                } catch (e: IOException) {
                    false
                }
            if (!taken) {
                break
            }
            name = numberedName(item, item.from, counter++)
        }
        try {
            fileSystem.move(item.parent, temporary, name)
            item.current = name
            item.temporary = null
        } catch (e: IOException) {
            // Leave it under the temporary name rather than lose it; it stays visible.
        }
        if (item.outcome == BatchRenameOutcome.NOT_RUN) {
            item.outcome = if (canceled) BatchRenameOutcome.NOT_RUN else BatchRenameOutcome.SKIPPED
        }
    }

    private fun isFile(parent: String, name: String): Boolean =
        try {
            fileSystem.exists(parent, name) && !fileSystem.isDirectoryFollowingLinks(parent, name)
        } catch (e: IOException) {
            false
        }

    /** A free numbered variant of [target], e.g. "a (1).txt", for the conflict dialog. */
    private fun suggestedName(item: Item, target: String, all: List<Item>): String {
        var counter = 1
        while (true) {
            val name = numberedName(item, target, counter++)
            val taken = all.any { it !== item && it.parent == item.parent && it.current == name } ||
                try {
                    fileSystem.exists(item.parent, name)
                } catch (e: IOException) {
                    false
                }
            if (!taken) {
                return name
            }
        }
    }

    private fun numberedName(item: Item, name: String, counter: Int): String {
        // Folders have no extension: "Fotos.2024" becomes "Fotos.2024 (1)".
        val isDirectory = try {
            fileSystem.isDirectory(item.parent, item.current)
        } catch (e: IOException) {
            false
        }
        val (base, extension) = BatchRenamePlanner.splitName(
            BatchRenameItem(name, isDirectory, 0)
        )
        return if (extension.isEmpty()) "$base ($counter)" else "$base ($counter).$extension"
    }

    private fun freeTemporaryName(parent: String, original: String): String {
        var counter = 0
        while (true) {
            val name = temporaryName?.invoke(counter) ?: defaultTemporaryName(original, counter)
            counter++
            val exists = try {
                fileSystem.exists(parent, name)
            } catch (e: IOException) {
                false
            }
            if (!exists) {
                return name
            }
        }
    }

    /**
     * "mf-rename-<number>-<original name>", so that an item left behind when the process dies can
     * still be recognised by its original name. Shortened if it would exceed 255 bytes.
     */
    private fun defaultTemporaryName(original: String, counter: Int): String {
        val prefix = "mf-rename-$counter-${System.nanoTime()}-"
        var shortened = original
        while (shortened.isNotEmpty() &&
            (prefix + shortened).toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES
        ) {
            shortened = shortened.dropLast(1)
        }
        return prefix + shortened
    }

    /** A leftover temporary name with its folder, so that it can be found among several folders. */
    private fun leftoverName(parent: String, name: String): String =
        if (parent.endsWith("/")) parent + name else "$parent/$name"

    /** Returns false if the user gave up on this rename. */
    private fun moveWithRetry(item: Item, from: String, to: String): Boolean {
        while (true) {
            checkInterrupted()
            try {
                fileSystem.move(item.parent, from, to)
                return true
            } catch (e: java.io.InterruptedIOException) {
                throw e
            } catch (e: IOException) {
                if (!conflicts.onError(item.parent, from, to, e)) {
                    return false
                }
            }
        }
    }
}

private const val MAX_NAME_BYTES = 255
