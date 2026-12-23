/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.media3.common.Player
import me.zhanghai.android.files.R
import org.junit.Assert.assertEquals
import org.junit.Test

/** The texts that a screen reader says for the state of the shuffle and repeat buttons. */
class AudioModeStatesTest {
    @Test
    fun shuffleIsOnOrOff() {
        assertEquals(R.string.audio_player_state_on, AudioModeStates.shuffle(true))
        assertEquals(R.string.audio_player_state_off, AudioModeStates.shuffle(false))
    }

    @Test
    fun repeatIsOffAllOrOne() {
        assertEquals(R.string.audio_player_repeat_off, AudioModeStates.repeat(Player.REPEAT_MODE_OFF))
        assertEquals(R.string.audio_player_repeat_all, AudioModeStates.repeat(Player.REPEAT_MODE_ALL))
        assertEquals(R.string.audio_player_repeat_one, AudioModeStates.repeat(Player.REPEAT_MODE_ONE))
    }
}
