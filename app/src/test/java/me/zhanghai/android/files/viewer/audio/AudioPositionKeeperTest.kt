/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AudioPositionKeeperTest {
    private val uri = Uri.parse("content://me.example.provider/a.m4b")
    private val hour = 60 * 60 * 1000L
    private lateinit var store: PlaybackPositionStore
    private var storeEnabled = true
    private lateinit var keeper: AudioPositionKeeper

    @Before
    fun setUp() {
        PlaybackPositionStore.resetInstanceForTesting()
        store = PlaybackPositionStore.getInstance(RuntimeEnvironment.getApplication())
        store.clear()
        keeper = AudioPositionKeeper { if (storeEnabled) store else null }
    }

    @After
    fun tearDown() {
        store.clear()
    }

    @Test
    fun longFileIsContinuedWhereItWasLeft() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)

        keeper.onItemStarted(uri)
        assertEquals(40 * 60 * 1000L, keeper.positionToApply(hour))
        // Once only.
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun positionIsNotAppliedBeforeTheDurationIsKnown() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)
        keeper.onItemStarted(uri)

        assertNull(keeper.positionToApply(C.TIME_UNSET))
        assertEquals(40 * 60 * 1000L, keeper.positionToApply(hour))
    }

    @Test
    fun shortFilesAndTheFirstSecondsAreNotRemembered() {
        keeper.onItemStarted(uri)
        keeper.save(60_000L, PlaybackPositionStore.MIN_DURATION_MS - 1)
        keeper.save(PlaybackPositionStore.MIN_POSITION_MS - 1, hour)
        keeper.onItemStarted(uri)
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun lastFifthOfAPercentCountsAsFinishedAndIsForgotten() {
        keeper.onItemStarted(uri)
        keeper.save(hour - 60_000L, hour)
        keeper.onItemStarted(uri)
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun replacedShorterFileDropsTheOldPosition() {
        keeper.onItemStarted(uri)
        keeper.save(50 * 60 * 1000L, hour)
        keeper.onItemStarted(uri)
        // The file at this path is now only ten minutes long.
        assertNull(keeper.positionToApply(10 * 60 * 1000L))
        keeper.onItemStarted(uri)
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun playingOrSeekingDropsThePendingPosition() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)

        keeper.onItemStarted(uri)
        keeper.onPlaying()
        assertNull(keeper.positionToApply(hour))

        keeper.onItemStarted(uri)
        keeper.onUserSeek()
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun finishedFileIsForgotten() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)
        keeper.onFinished()
        keeper.onItemStarted(uri)
        assertNull(keeper.positionToApply(hour))
    }

    @Test
    fun settingOffRemembersAndAppliesNothing() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)
        storeEnabled = false
        keeper.onItemStarted(uri)
        assertNull(keeper.positionToApply(hour))
        keeper.save(45 * 60 * 1000L, hour)
        storeEnabled = true
        keeper.onItemStarted(uri)
        // The saved value is still the one from before the setting was switched off.
        assertEquals(40 * 60 * 1000L, keeper.positionToApply(hour))
    }

    @Test
    fun videoAndAudioShareTheKeyOfAFile() {
        keeper.onItemStarted(uri)
        keeper.save(40 * 60 * 1000L, hour)
        assertEquals(40 * 60 * 1000L, store.get(PlaybackPositionStore.keyFor(uri)))
    }
}
