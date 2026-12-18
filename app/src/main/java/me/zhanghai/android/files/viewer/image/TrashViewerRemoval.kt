/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.LinkOption
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.exists

/**
 * Whether an image that was moved to the trash may be dropped from the viewer: only once the job
 * has ended and the file is really gone. If the user chose Skip on the fallback question, or the
 * delete failed, the file is still there and stays in the viewer.
 */
internal fun shouldRemoveAfterTrashMove(jobFinished: Boolean, fileStillExists: Boolean): Boolean =
    jobFinished && !fileStillExists

internal fun Path.existsForViewer(): Boolean =
    try {
        exists(LinkOption.NOFOLLOW_LINKS)
    } catch (e: Exception) {
        true
    }

/**
 * Whether a viewer that is destroyed stops waiting for its trash moves: only when it is closed.
 * A viewer that is recreated, or whose activity the system ends in the background, keeps waiting.
 */
internal fun shouldForgetTrashMovesOnDestroy(
    activityFinishing: Boolean,
    changingConfigurations: Boolean
): Boolean = activityFinishing && !changingConfigurations
