/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.TimeUnit

/**
 * What the controllers of the session see of the metadata: the player here is a stand-in that
 * reports what ExoPlayer would report (the tags, with the metadata of the item over them) and
 * tells its listeners when that changes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioMetadataPlayerTest {
    private val context = RuntimeEnvironment.getApplication()
    private val folderCover = Uri.parse("content://x/cover.png")
    private val coverBytes = byteArrayOf(9, 8, 7)
    private val item = AudioMediaItems.create(
        Uri.parse("content://x/short-4min.mp3"), "short-4min.mp3", folderCover, false
    )
    private val secondCover = Uri.parse("content://x/other/cover.png")
    private val secondItem = AudioMediaItems.create(
        Uri.parse("content://x/second.mp3"), "second.mp3", secondCover, false
    )
    private lateinit var tagPlayer: TagPlayer
    private lateinit var wrapper: AudioMetadataPlayer
    private lateinit var session: MediaSession
    private var controller: MediaController? = null

    private class TagPlayer(private val items: List<MediaItem>) :
        SimpleBasePlayer(Looper.getMainLooper()) {
        private val reported = items.map { it.mediaMetadata }.toMutableList()
        private var index = 0

        override fun getState(): State =
            State.Builder()
                .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
                .setPlaylist(
                    ImmutableList.copyOf(
                        items.mapIndexed { i, item ->
                            MediaItemData.Builder("uid$i")
                                .setMediaItem(item)
                                .setMediaMetadata(reported[i])
                                .build()
                        }
                    )
                )
                .setCurrentMediaItemIndex(index)
                .build()

        override fun handleSeek(
            mediaItemIndex: Int,
            positionMs: Long,
            seekCommand: Int
        ): ListenableFuture<*> {
            index = mediaItemIndex
            return Futures.immediateVoidFuture()
        }

        override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()

        /**
         * The tags of the current item are read: the player reports them with the metadata of the
         * item over them.
         */
        fun reportTags(tags: MediaMetadata) {
            reported[index] = tags.buildUpon().populate(items[index].mediaMetadata).build()
            invalidateState()
        }
    }

    @Before
    fun setUp() {
        tagPlayer = TagPlayer(listOf(item, secondItem))
        // A stand-in player takes its first state when it is first asked, and tells nothing of
        // what changed before that.
        tagPlayer.playbackState
        wrapper = AudioMetadataPlayer(tagPlayer)
        session = MediaSession.Builder(context, wrapper).build()
    }

    @After
    fun tearDown() {
        controller?.release()
        session.release()
        tagPlayer.release()
    }

    private fun idleUntil(condition: () -> Boolean) {
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        looper.idle()
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Condition not met on the main looper" }
            Thread.sleep(2)
            looper.idleFor(Duration.ofMillis(10))
        }
    }

    private fun connect(): MediaController {
        val future = MediaController.Builder(context, session.token).buildAsync()
        idleUntil { future.isDone }
        return future.get().also { controller = it }
    }

    @Test
    fun aControllerConnectingBeforeTheTagsSeesTheFallbackThenTheTags() {
        val controller = connect()
        assertEquals("short-4min", controller.mediaMetadata.title.toString())
        assertEquals(folderCover, controller.mediaMetadata.artworkUri)

        tagPlayer.reportTags(
            MediaMetadata.Builder()
                .setTitle("Tag Title")
                .setArtworkData(coverBytes, MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                .build()
        )
        idleUntil { controller.mediaMetadata.title.toString() == "Tag Title" }

        assertArrayEquals(coverBytes, controller.mediaMetadata.artworkData)
        assertNull(controller.mediaMetadata.artworkUri)
    }

    @Test
    fun tagsWithoutTitleAndCoverKeepTheFallbackInWhatTheControllerHears() {
        val controller = connect()

        tagPlayer.reportTags(MediaMetadata.Builder().setArtist("Tag Artist").build())
        idleUntil { controller.mediaMetadata.artist?.toString() == "Tag Artist" }

        assertEquals("short-4min", controller.mediaMetadata.title.toString())
        assertEquals(folderCover, controller.mediaMetadata.artworkUri)
        assertNull(controller.mediaMetadata.artworkData)
    }

    @Test
    fun aListenerHearsTheMergedMetadataAndTheWrapperAsThePlayerOfOnEvents() {
        val metadata = mutableListOf<MediaMetadata>()
        val players = mutableListOf<Player>()
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                metadata += mediaMetadata
            }

            override fun onEvents(player: Player, events: Player.Events) {
                players += player
            }
        }
        wrapper.addListener(listener)

        tagPlayer.reportTags(MediaMetadata.Builder().setArtist("A").build())
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("short-4min", metadata.last().title.toString())
        assertSame(wrapper, players.last())
    }

    @Test
    fun aListenerAddedTwiceHearsOnceAndNothingAfterItIsRemoved() {
        var calls = 0
        val listener = object : Player.Listener {
            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                calls++
            }
        }
        wrapper.addListener(listener)
        wrapper.addListener(listener)

        tagPlayer.reportTags(MediaMetadata.Builder().setArtist("A").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, calls)

        wrapper.removeListener(listener)
        tagPlayer.reportTags(MediaMetadata.Builder().setArtist("B").build())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, calls)
    }

    @Test
    fun aControllerSeesTheFileNameAndFolderCoverOfTheNextItemWhereBothHaveNoTags() {
        val controller = connect()
        assertEquals("short-4min", controller.mediaMetadata.title.toString())

        // The tags of both items are the same (none): the player reports no change of metadata,
        // since MediaMetadata.equals ignores the extras where the fallback is.
        tagPlayer.seekTo(1, 0)
        idleUntil { controller.currentMediaItemIndex == 1 }
        idleUntil { controller.mediaMetadata.title.toString() == "second" }

        assertEquals(secondCover, controller.mediaMetadata.artworkUri)
    }

    @Test
    fun aListenerHearsTheMetadataOfTheNextItemWhereBothHaveNoTags() {
        val titles = mutableListOf<String>()
        wrapper.addListener(
            object : Player.Listener {
                override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                    titles += mediaMetadata.title.toString()
                }
            }
        )

        tagPlayer.seekTo(1, 0)
        shadowOf(Looper.getMainLooper()).idle()

        assertEquals("second", titles.last())
    }
}
