/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filejob

import android.content.Context
import android.content.Intent
import me.zhanghai.android.files.app.BackgroundActivityStarter
import me.zhanghai.android.files.util.getArgs
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/**
 * Stands in for a dialog that cannot be shown: the job asks for a conflict or error dialog, and
 * instead of waiting for an answer that never comes, the request fails right away.
 */
@Implements(BackgroundActivityStarter::class)
class ShadowBackgroundActivityStarter {
    @Implementation
    fun startActivity(intent: Intent, title: CharSequence, text: CharSequence?, context: Context) {
        beforeFailure?.invoke()
        val conflictReply = conflictAnswer
        if (conflictReply != null
            && intent.component?.className == FileJobConflictDialogActivity::class.java.name) {
            val args = intent.extras!!.getArgs<FileJobConflictDialogFragment.Args>()
            args.listener(conflictReply(args), conflictName, answerIsAll(args))
            return
        }
        if (answer != null || errorReply != null) {
            // Answers an error dialog like a tap on one of its buttons would.
            val args = intent.extras!!.getArgs<FileJobErrorDialogFragment.Args>()
            args.listener(errorReply?.invoke(args) ?: answer!!, errorAnswerIsAll)
            return
        }
        throw IllegalStateException(FAILURE_MESSAGE)
    }

    companion object {
        const val FAILURE_MESSAGE = "dialog unavailable"

        /** Runs before the request fails, e.g. to make the folder read-only. */
        var beforeFailure: (() -> Unit)? = null

        /** When set, an error dialog is answered with this button instead of failing. */
        var answer: FileJobErrorAction? = null

        /** When set, an error dialog is answered with the button this returns. */
        var errorReply: ((FileJobErrorDialogFragment.Args) -> FileJobErrorAction)? = null

        /** Whether [answer] applies to all further errors. */
        var errorAnswerIsAll = false

        /** When set, a conflict dialog is answered with the action this returns. */
        var conflictAnswer: ((FileJobConflictDialogFragment.Args) -> FileJobConflictAction)? = null

        /** The new name given with a rename answer to a conflict dialog. */
        var conflictName: String? = null

        /** Whether the answer to a conflict dialog applies to all further conflicts. */
        var answerIsAll: (FileJobConflictDialogFragment.Args) -> Boolean = { false }

        fun reset() {
            beforeFailure = null
            answer = null
            errorReply = null
            errorAnswerIsAll = false
            conflictAnswer = null
            conflictName = null
            answerIsAll = { false }
        }
    }
}
