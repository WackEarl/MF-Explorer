/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

/** Counts of a finished batch rename, for the message shown to the user afterwards. */
class BatchRenameSummary(
    val renamed: Int,
    val skipped: Int,
    val failed: Int,
    val notRun: Int,
    val canceled: Boolean,
    val leftovers: List<String>
) {
    /** Everything that should have changed was renamed, nothing else to report. */
    val isPlainSuccess: Boolean
        get() = renamed > 0 && skipped == 0 && failed == 0 && notRun == 0 && !canceled &&
            leftovers.isEmpty()

    /** Nothing happened and nothing needs to be reported. */
    val isEmpty: Boolean
        get() = renamed == 0 && skipped == 0 && failed == 0 && notRun == 0 && !canceled &&
            leftovers.isEmpty()

    companion object {
        fun of(
            result: BatchRenameResult,
            leftovers: List<String> = result.leftoverTemporaryNames
        ): BatchRenameSummary {
            fun count(outcome: BatchRenameOutcome) = result.outcomes.count { it == outcome }
            return BatchRenameSummary(
                count(BatchRenameOutcome.RENAMED),
                count(BatchRenameOutcome.SKIPPED),
                count(BatchRenameOutcome.FAILED),
                count(BatchRenameOutcome.NOT_RUN),
                result.canceled,
                leftovers
            )
        }
    }
}
