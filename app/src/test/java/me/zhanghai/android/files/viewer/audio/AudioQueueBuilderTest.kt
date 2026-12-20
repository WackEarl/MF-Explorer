/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioQueueBuilderTest {
    private fun audio(name: String) = AudioQueueCandidate(name, false, true, name)
    private fun other(name: String) = AudioQueueCandidate(name, false, false, name)
    private fun folder(name: String) = AudioQueueCandidate(name, true, false, name)

    @Test
    fun tapQueuesTheAudioFilesInTheOrderOfTheListingFromTheTappedOne() {
        // The listing may be sorted any way, e.g. by size: its order is the queue's order.
        val listing = listOf(
            audio("c.mp3"), folder("Sub"), other("cover.jpg"), audio("a.flac"), audio("b.ogg")
        )
        val queue = AudioQueueBuilder.forTap(listing, "a.flac", includeHidden = false)
        assertEquals(listOf("c.mp3", "a.flac", "b.ogg"), queue.items)
        assertEquals(1, queue.startIndex)
    }

    @Test
    fun tapSkipsHiddenFilesUnlessTheyAreShown() {
        val listing = listOf(audio(".hidden.mp3"), audio("a.mp3"), audio("b.mp3"))
        assertEquals(
            listOf("a.mp3", "b.mp3"),
            AudioQueueBuilder.forTap(listing, "a.mp3", includeHidden = false).items
        )
        assertEquals(
            listOf(".hidden.mp3", "a.mp3", "b.mp3"),
            AudioQueueBuilder.forTap(listing, "a.mp3", includeHidden = true).items
        )
    }

    @Test
    fun tappedFileIsAlwaysInTheQueue() {
        // The user asked for this very file, hidden or not marked as audio by its extension.
        val listing = listOf(audio("a.mp3"), audio(".b.mp3"), other("c.bin"))
        val hidden = AudioQueueBuilder.forTap(listing, ".b.mp3", includeHidden = false)
        assertEquals(listOf("a.mp3", ".b.mp3"), hidden.items)
        assertEquals(1, hidden.startIndex)
        val unknown = AudioQueueBuilder.forTap(listing, "c.bin", includeHidden = false)
        assertEquals(listOf("a.mp3", "c.bin"), unknown.items)
        assertEquals(1, unknown.startIndex)
    }

    @Test
    fun tappedFileThatIsNotInTheListingPlaysAlone() {
        val queue = AudioQueueBuilder.forTap(listOf(audio("a.mp3")), "x.mp3", includeHidden = false)
        assertEquals(listOf("x.mp3"), queue.items)
        assertEquals(0, queue.startIndex)
    }

    @Test
    fun longListingIsCutToAWindowAroundTheTappedFile() {
        val listing = (0 until 1200).map { audio("%04d.mp3".format(it)) }
        val queue = AudioQueueBuilder.forTap(listing, "0600.mp3", includeHidden = false)
        assertEquals(AudioQueueBuilder.MAX_ITEMS, queue.items.size)
        assertEquals("0600.mp3", queue.items[queue.startIndex])
        // The window is made of neighbours in the listing.
        assertEquals("0350.mp3", queue.items.first())

        val atStart = AudioQueueBuilder.forTap(listing, "0003.mp3", includeHidden = false)
        assertEquals("0000.mp3", atStart.items.first())
        assertEquals(3, atStart.startIndex)
        val atEnd = AudioQueueBuilder.forTap(listing, "1199.mp3", includeHidden = false)
        assertEquals("1199.mp3", atEnd.items.last())
        assertEquals(AudioQueueBuilder.MAX_ITEMS - 1, atEnd.startIndex)
    }

    @Test
    fun selectionIsPlayedInTheOrderOfTheListingNotOfTheSelection() {
        val listing = listOf(audio("a.mp3"), other("b.txt"), audio("c.mp3"), audio("d.mp3"))
        val queue = AudioQueueBuilder.forSelection(listing, linkedSetOf("d.mp3", "b.txt", "a.mp3"))
        assertNotNull(queue)
        assertEquals(listOf("a.mp3", "d.mp3"), queue!!.items)
        assertEquals(0, queue.startIndex)
    }

    @Test
    fun selectionWithoutAudioHasNoQueue() {
        val listing = listOf(audio("a.mp3"), other("b.txt"), folder("Sub"))
        assertNull(AudioQueueBuilder.forSelection(listing, setOf("b.txt", "Sub")))
        assertNull(AudioQueueBuilder.forSelection(listing, emptySet()))
    }

    @Test
    fun selectedHiddenFilesArePlayed() {
        val listing = listOf(audio(".a.mp3"), audio("b.mp3"))
        val queue = AudioQueueBuilder.forSelection(listing, setOf(".a.mp3"))
        assertEquals(listOf(".a.mp3"), queue!!.items)
    }

    @Test
    fun shuffleOrderStartsWithTheTappedFileAndVisitsEveryFileOnce() {
        repeat(20) { seed ->
            val order = AudioShuffle.order(10, first = 4, random = Random(seed))
            assertEquals(4, order[0])
            assertEquals((0 until 10).toList(), order.sorted())
        }
    }

    @Test
    fun shuffleOrderCoversEdgeCases() {
        assertEquals(0, AudioShuffle.order(0, 0).size)
        assertEquals(listOf(0), AudioShuffle.order(1, 0).toList())
        // An index outside of the queue is clamped instead of crashing.
        val order = AudioShuffle.order(3, first = 9, random = Random(1))
        assertEquals(2, order[0])
        assertTrue(order.sorted() == listOf(0, 1, 2))
    }
}
