/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.util.Log
import me.zhanghai.android.files.debuglog.DebugLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logcat lines about saving and restoring the open tabs, for finding out why the tabs are gone
 * after the process was killed. Counts, indexes and reasons only: never a path, host or share
 * name.
 */
internal object OpenTabsLog {
    const val TAG = "OpenTabs"

    /** Replaced in tests, so that they see the lines without logcat. */
    internal var sink: (String) -> Unit = { line ->
        Log.i(TAG, line)
        DebugLog.writeAlways(fileLine(line))
    }

    fun log(line: String) {
        sink(line)
    }

    /**
     * The line as it is in the exported debug log: a timestamp like the other lines there, and
     * the tag, so the OpenTabs lines can be found among the viewer lines.
     */
    internal fun fileLine(line: String, wallClock: Long = System.currentTimeMillis()): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(wallClock)) +
            " " + TAG + " " + line
}

/** The result of reading the saved tabs, with the reason when there is nothing to restore. */
internal sealed class SavedTabs {
    data class Found(val tabs: OpenTabs) : SavedTabs()

    data class None(val reason: String) : SavedTabs()
}

internal const val REASON_DISABLED = "setting_off"
internal const val REASON_NOTHING_SAVED = "nothing_saved"
internal const val REASON_EMPTY = "saved_empty"
internal const val REASON_UNREADABLE = "saved_unreadable"

/** What a save did. */
internal enum class SaveResult(val logName: String) {
    WRITTEN("written"),
    REMEMBERED_ONLY("remembered_setting_off"),
    SKIPPED_NOT_RESTORED("skipped_restore_not_done"),
    SKIPPED_KEEPS_SAVED("skipped_keeps_saved_tabs"),
    SKIPPED_PICKER("skipped_picker"),
    SKIPPED_NO_TABS("skipped_no_tabs")
}
