/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import android.app.Activity
import android.os.Build
import android.os.Process

/**
 * Whether this activity was started by this app itself, and not by another app.
 *
 * The system tells the uid of the app that started an activity only to an activity of the same
 * uid, so [Activity.getLaunchedFromUid] is this app's uid exactly when this app started it, and
 * [Process.INVALID_UID] or another uid otherwise. An unknown caller therefore counts as another
 * app. Before Android 14 the method is hidden, but it has been in the platform since Android 12.
 */
fun Activity.isLaunchedByThisApp(): Boolean = launchedFromUidCompat() == Process.myUid()

/**
 * The uid of the app that started this activity, or [Process.INVALID_UID] if the system does not
 * tell it, which it does not for another app that did not share its identity.
 */
fun Activity.launchedFromUidCompat(): Int =
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            launchedFromUid
        } else {
            Activity::class.java.getMethod("getLaunchedFromUid").invoke(this) as Int
        }
    } catch (e: ReflectiveOperationException) {
        Process.INVALID_UID
    } catch (e: RuntimeException) {
        Process.INVALID_UID
    }
