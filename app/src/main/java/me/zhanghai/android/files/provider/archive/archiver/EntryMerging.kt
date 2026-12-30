/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

/**
 * Turns the entries of an archive, in their order there, into one entry per key.
 *
 * A hard link gets the content of the version of its target which precedes it, like when unpacking
 * in order, so links can't form a cycle.
 */
internal fun <K : Any> mergeEntries(
    entries: List<ReadArchive.Entry>,
    isLastWinning: Boolean,
    isRoot: (K) -> Boolean,
    keyOf: (String) -> K?
): Map<K, ReadArchive.Entry> {
    val merged = linkedMapOf<K, ReadArchive.Entry>()
    val latest = mutableMapOf<K, ReadArchive.Entry>()
    for (rawEntry in entries) {
        val hardLinkTarget = rawEntry.hardLinkTarget
        val entry = if (hardLinkTarget != null) {
            rawEntry.resolveHardLink(keyOf(hardLinkTarget)?.let { latest[it] })
        } else {
            rawEntry
        }
        val key = keyOf(entry.name)
        // Ignore a root that's not a directory.
        if (key != null && (entry.isDirectory || !isRoot(key))) {
            latest[key] = entry
            if (isLastWinning) {
                merged[key] = entry
            } else {
                merged.getOrPut(key) { entry }
            }
        }
    }
    return merged
}
