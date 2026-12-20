/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import kotlin.random.Random

/** One entry of a folder listing, as [AudioQueueBuilder] sees it. */
class AudioQueueCandidate<T>(
    val name: String,
    val isDirectory: Boolean,
    val isAudio: Boolean,
    val payload: T
)

/** The files of a queue in playing order and the index to start at. */
class AudioQueue<T>(val items: List<T>, val startIndex: Int)

/**
 * Turns a folder listing into a play queue, without anything of Android, so that it can be tested
 * on its own.
 *
 * The listing is the one the user sees: its order is the sort order of the file list (name, date,
 * size, ascending or descending), and it has the files that the search filter and the setting for
 * hidden files let through. The queue never has folders or sub folders.
 */
object AudioQueueBuilder {
    /**
     * The most files of one queue. The queue travels in an intent, which may not get too big, so
     * a longer listing is cut to a window around the start.
     */
    const val MAX_ITEMS = 500

    /**
     * The queue of a tap on [tapped]: every audio file of the [listing] in the order of the
     * listing, starting at [tapped]. [tapped] is in the queue even if it is hidden or the listing
     * does not mark it as audio, because the user asked for exactly that file.
     */
    fun <T> forTap(
        listing: List<AudioQueueCandidate<T>>,
        tapped: T,
        includeHidden: Boolean
    ): AudioQueue<T> {
        val items = listing
            .filter { it.payload == tapped || it.isPlayable(includeHidden) }
            .map { it.payload }
        val index = items.indexOf(tapped)
        if (index == -1) {
            return AudioQueue(listOf(tapped), 0)
        }
        return window(items, index)
    }

    /**
     * The queue of a selection: the selected audio files in the order of the listing, not in the
     * order in which they were selected. Hidden files are played if the user selected them. Null
     * if the selection has nothing to play.
     */
    fun <T> forSelection(
        listing: List<AudioQueueCandidate<T>>,
        selected: Set<T>
    ): AudioQueue<T>? {
        val items = listing
            .filter { it.payload in selected && !it.isDirectory && it.isAudio }
            .map { it.payload }
        return if (items.isEmpty()) null else window(items, 0)
    }

    private fun <T> AudioQueueCandidate<T>.isPlayable(includeHidden: Boolean): Boolean =
        !isDirectory && isAudio && (includeHidden || !name.startsWith('.'))

    private fun <T> window(items: List<T>, index: Int): AudioQueue<T> {
        if (items.size <= MAX_ITEMS) {
            return AudioQueue(items, index)
        }
        val start = (index - MAX_ITEMS / 2).coerceIn(0, items.size - MAX_ITEMS)
        return AudioQueue(items.subList(start, start + MAX_ITEMS), index - start)
    }
}

/** The order in which shuffled playback visits a queue. */
object AudioShuffle {
    /**
     * A random order of the indices `0 until size`, with [first] at the front: the file the user
     * tapped plays first, the rest follows in random order.
     */
    fun order(size: Int, first: Int, random: Random = Random.Default): IntArray {
        require(size >= 0) { "size must not be negative: $size" }
        if (size == 0) {
            return IntArray(0)
        }
        val start = first.coerceIn(0, size - 1)
        val rest = (0 until size).filter { it != start }.toMutableList()
        rest.shuffle(random)
        return (listOf(start) + rest).toIntArray()
    }
}
