/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.os.Build
import androidx.annotation.RequiresApi
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.debuglog.DebugLog
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Logs why the previous process of the app ended, e.g. low memory or a crash, once at startup
 * under the OpenTabs tag. Only the reason and the time: the system's description can name
 * processes and is left out. Needs Android 11; older versions log nothing. Part of the debug log:
 * with the debug log setting off, nothing is asked and nothing is logged.
 */
internal object PreviousProcessExit {
    fun logAtStartup(enabled: Boolean = DebugLog.isEnabled) {
        if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return
        }
        try {
            OpenTabsLog.log(lineForLastExit())
        } catch (e: Exception) {
            // Diagnostics must never keep the app from starting.
            OpenTabsLog.log("previous exit unavailable")
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun lineForLastExit(): String {
        val manager = application.getSystemService(ActivityManager::class.java)
        val last = manager?.getHistoricalProcessExitReasons(application.packageName, 0, 1)
            ?.firstOrNull()
            ?: return "previous exit none"
        val time = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US)
            .format(Date(last.timestamp))
        return "previous exit reason=${reasonName(last.reason)} at=$time"
    }

    fun reasonName(reason: Int): String = when (reason) {
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_FREEZER -> "freezer"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization_failure"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_OTHER -> "other"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package_state_change"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "package_updated"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        else -> "unknown"
    }
}
