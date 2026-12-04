/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files

import androidx.preference.Preference
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.settings.SettingsActivity
import me.zhanghai.android.files.settings.SettingsFragment
import me.zhanghai.android.files.settings.SettingsPreferenceFragment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * R7: "Clear log" in the settings also deletes the copy that "Share log" wrote to the cache, so
 * nothing of the log is left to share. Runs on a device: the settings screen needs the storage
 * volumes, which Robolectric does not provide.
 */
@RunWith(AndroidJUnit4::class)
class DebugLogClearTest {
    @Test
    fun clearingTheDebugLogAlsoDeletesTheSharedCopy() {
        ActivityScenario.launch(SettingsActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val log = DebugLog.logFile()
                log.append("line")
                val shared = File(activity.cacheDir, SHARED_DEBUG_LOG_NAME)
                shared.writeText("line\n")
                val fragment = activity.supportFragmentManager.fragments
                    .flatMap { listOf(it) + it.childFragmentManager.fragments }
                    .filterIsInstance<SettingsPreferenceFragment>()
                    .firstOrNull()
                    ?: (activity.supportFragmentManager.fragments
                        .filterIsInstance<SettingsFragment>()
                        .firstOrNull()
                        ?.childFragmentManager?.fragments
                        ?.filterIsInstance<SettingsPreferenceFragment>()
                        ?.firstOrNull())
                assertTrue("settings preference fragment not found", fragment != null)
                val clear = fragment!!.findPreference<Preference>(
                    activity.getString(R.string.pref_key_debug_log_clear)
                )!!

                clear.performClick()

                assertTrue(log.files().isEmpty())
                assertFalse(shared.exists())
            }
        }
    }

    private companion object {
        const val SHARED_DEBUG_LOG_NAME = "mf-explorer-debug-log.txt"
    }
}
