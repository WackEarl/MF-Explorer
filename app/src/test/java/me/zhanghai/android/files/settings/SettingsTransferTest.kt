/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.settings

import android.content.SharedPreferences
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.PreferenceManagerCompat
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Importing a settings file replaces all settings, but a file exported by an older version has
 * no value for a setting added since. That setting must keep what the user has chosen: "Restore
 * open tabs" turned off must not turn back on, and bring old tabs back, with an old export (#270).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SettingsTransferTest {
    private lateinit var restoreTabsKey: String
    private lateinit var hiddenFilesKey: String

    // Not defaultSharedPreferences: that is a lazy that keeps the first test's application.
    // The instance the settings transfer uses.
    private val defaultSharedPreferences: SharedPreferences
        get() = me.zhanghai.android.files.app.defaultSharedPreferences

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, RuntimeEnvironment.getApplication())
        restoreTabsKey = application.getString(R.string.pref_key_file_list_restore_tabs)
        hiddenFilesKey = application.getString(R.string.pref_key_file_list_show_hidden_files)
        defaultSharedPreferences.edit().clear().commit()
    }

    @After
    fun tearDown() {
        // Removing a key (unlike clear) tells the live settings of the app, which outlive the test.
        defaultSharedPreferences.edit().remove(hiddenFilesKey).commit()
    }

    private fun entry(type: String, value: Any): JSONObject =
        JSONObject().put("t", type).put("v", value)

    private fun settingsFile(preferences: Map<String, JSONObject>): String =
        JSONObject()
            .put("format", 1)
            .put("preferences", JSONObject(preferences))
            .put("pathPreferences", JSONObject())
            .put("sftpHostKeys", JSONObject.NULL)
            .toString()

    /** What 2.1.12 exported: it did not know the key for restoring tabs. */
    private val oldExport
        get() = settingsFile(mapOf(hiddenFilesKey to entry("boolean", true)))

    @Test
    fun importOfAnOldExportKeepsRestoreTabsOff() {
        defaultSharedPreferences.edit().putBoolean(restoreTabsKey, false).commit()

        SettingsTransfer.importFrom(oldExport)

        assertFalse(defaultSharedPreferences.getBoolean(restoreTabsKey, true))
        // The file's own settings are still imported, everything else is replaced.
        assertTrue(defaultSharedPreferences.getBoolean(hiddenFilesKey, false))
    }

    @Test
    fun importOfAnOldExportKeepsRestoreTabsOn() {
        defaultSharedPreferences.edit().putBoolean(restoreTabsKey, true).commit()

        SettingsTransfer.importFrom(oldExport)

        assertTrue(defaultSharedPreferences.getBoolean(restoreTabsKey, false))
    }

    @Test
    fun importTakesRestoreTabsFromTheFileWhenItHasOne() {
        defaultSharedPreferences.edit().putBoolean(restoreTabsKey, false).commit()

        SettingsTransfer.importFrom(
            settingsFile(mapOf(restoreTabsKey to entry("boolean", true)))
        )

        assertTrue(defaultSharedPreferences.getBoolean(restoreTabsKey, false))
    }

    @Test
    fun importKeepsEverySettingTheFileDoesNotHave() {
        defaultSharedPreferences.edit()
            .putBoolean(restoreTabsKey, false)
            .putString("key_other_setting_test", "current")
            .commit()

        SettingsTransfer.importFrom(oldExport)

        assertEquals("current", defaultSharedPreferences.getString("key_other_setting_test", null))
    }

    private fun keyOf(name: String) = application.getString(
        application.resources.getIdentifier(name, "string", application.packageName)
    )

    @Test
    fun importOfAnOldExportKeepsTheDebugLogAndTheDiskCacheSettings() {
        val debugLogKey = keyOf("pref_key_debug_log")
        val diskCacheKey = keyOf("pref_key_cache_remote_files_on_disk")
        defaultSharedPreferences.edit()
            .putBoolean(debugLogKey, true)
            .putBoolean(diskCacheKey, false)
            .commit()

        SettingsTransfer.importFrom(oldExport)

        assertTrue(defaultSharedPreferences.getBoolean(debugLogKey, false))
        assertFalse(defaultSharedPreferences.getBoolean(diskCacheKey, true))
    }

    @Test
    fun importTakesTheDebugLogSettingFromTheFileWhenItHasOne() {
        val debugLogKey = keyOf("pref_key_debug_log")
        defaultSharedPreferences.edit().putBoolean(debugLogKey, true).commit()

        SettingsTransfer.importFrom(
            settingsFile(mapOf(debugLogKey to entry("boolean", false)))
        )

        assertFalse(defaultSharedPreferences.getBoolean(debugLogKey, true))
    }

    @Test
    fun putAllKeepsOnlyTheMissingKeysItIsGiven() {
        val preferences = defaultSharedPreferences
        preferences.edit().putBoolean("kept", false).putBoolean("dropped", false).commit()

        SettingsTransfer.putAll(preferences, mapOf("new" to true), keepIfMissing = setOf("kept"))

        assertEquals(setOf("kept", "new"), preferences.all.keys)
        assertFalse(preferences.getBoolean("kept", true))
    }

    @Test
    fun putAllTakesTheFilesValueOverAKeptKey() {
        val preferences = defaultSharedPreferences
        preferences.edit().putBoolean("kept", false).commit()

        SettingsTransfer.putAll(preferences, mapOf("kept" to true), keepIfMissing = setOf("kept"))

        assertTrue(preferences.getBoolean("kept", false))
    }

    @Test
    fun putAllDoesNotInventAKeyThatWasNeverStored() {
        val preferences = defaultSharedPreferences

        SettingsTransfer.putAll(preferences, emptyMap(), keepIfMissing = setOf("never_stored"))

        assertFalse(preferences.contains("never_stored"))
    }
}
