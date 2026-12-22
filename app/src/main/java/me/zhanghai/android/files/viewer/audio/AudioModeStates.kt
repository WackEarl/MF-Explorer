/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import androidx.annotation.StringRes
import androidx.media3.common.Player
import me.zhanghai.android.files.R

/**
 * What the shuffle and repeat buttons say of their state to a screen reader: the state is not part
 * of the name of the button, it is its state description.
 */
object AudioModeStates {
    @StringRes
    fun shuffle(enabled: Boolean): Int =
        if (enabled) R.string.audio_player_state_on else R.string.audio_player_state_off

    @StringRes
    fun repeat(mode: Int): Int =
        when (mode) {
            Player.REPEAT_MODE_ALL -> R.string.audio_player_repeat_all
            Player.REPEAT_MODE_ONE -> R.string.audio_player_repeat_one
            else -> R.string.audio_player_repeat_off
        }
}
