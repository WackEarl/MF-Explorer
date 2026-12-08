/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Decides when the open tabs are written or read. While [isEnabled] is false nothing is saved or
 * restored, and anything already saved is deleted by [onEnabledChanged] and [purgeIfDisabled].
 *
 * The latest tabs are also remembered in memory while the setting is off, and never written. The
 * file list stops observing while the settings screen is in front of it, so it cannot react to
 * the switch being turned on; [onEnabledChanged] writes the remembered tabs instead.
 */
internal class OpenTabsPersistence(
    private val isEnabled: () -> Boolean,
    private val read: () -> OpenTabs?,
    private val write: (OpenTabs?) -> Unit,
    /** Whether a value is stored, also one that [read] cannot read. */
    private val hasStored: () -> Boolean = { read() != null }
) {
    private var current: OpenTabs? = null

    /**
     * Set once the file list has restored its tabs or fallen back to the default directory.
     * Before that, a tab change is not a user decision about which tabs are open, and writing
     * it could replace the saved tabs with a single fallback tab.
     */
    private var restoreDone = false

    /**
     * The saved tabs could not be read when the file list started, so they may still be there.
     * While this is set, a single open tab does not replace them. Adding a tab or selecting
     * another one is a user decision and ends it.
     */
    private var keepSavedAfterFailedRead = false

    fun markRestoreDone() {
        restoreDone = true
    }

    /** The user opened or selected a tab, so the open tabs are what the user wants. */
    fun onUserTabChange() {
        keepSavedAfterFailedRead = false
    }

    /**
     * Remembers the tabs and saves them if the setting is on. A picker and no tabs are ignored.
     * Returns whether something was written.
     */
    fun save(paths: List<Path>, selectedIndex: Int, picking: Boolean): Boolean {
        if (picking || paths.isEmpty()) {
            val result = if (picking) SaveResult.SKIPPED_PICKER else SaveResult.SKIPPED_NO_TABS
            logSave(result, paths, selectedIndex)
            return false
        }
        if (!restoreDone) {
            logSave(SaveResult.SKIPPED_NOT_RESTORED, paths, selectedIndex)
            return false
        }
        if (keepSavedAfterFailedRead && paths.size == 1) {
            logSave(SaveResult.SKIPPED_KEEPS_SAVED, paths, selectedIndex)
            return false
        }
        val tabs = OpenTabs(paths, selectedIndex)
        current = tabs
        if (!isEnabled()) {
            logSave(SaveResult.REMEMBERED_ONLY, paths, selectedIndex)
            return false
        }
        write(tabs)
        logSave(SaveResult.WRITTEN, paths, selectedIndex)
        return true
    }

    private fun logSave(result: SaveResult, paths: List<Path>, selectedIndex: Int) {
        OpenTabsLog.log("save tabs=${paths.size} selected=$selectedIndex result=${result.logName}")
    }

    /** Forgets the remembered tabs, once the file list they belong to is gone. */
    fun forget() {
        current = null
    }

    /**
     * Call when the setting changed, from anywhere in the app. Off deletes the saved tabs, on
     * saves the remembered ones. Returns whether something was written.
     */
    fun onEnabledChanged(): Boolean {
        if (!isEnabled()) {
            val purged = purgeIfDisabled()
            if (purged) {
                OpenTabsLog.log("setting off, saved tabs deleted")
            }
            return purged
        }
        val tabs = current ?: return false
        write(tabs)
        OpenTabsLog.log("setting on, saved remembered tabs=${tabs.paths.size}")
        return true
    }

    /** The tabs to restore, or null if the setting is off or nothing usable was saved. */
    fun restorable(): OpenTabs? = (readSaved() as? SavedTabs.Found)?.tabs

    /** Like [restorable], but says why there is nothing to restore, and what to do about it. */
    fun readSaved(): SavedTabs {
        if (!isEnabled()) {
            return SavedTabs.None(REASON_DISABLED)
        }
        val tabs = read()
        return when {
            tabs == null && hasStored() -> SavedTabs.None(REASON_UNREADABLE)
            tabs == null -> SavedTabs.None(REASON_NOTHING_SAVED)
            tabs.paths.isEmpty() -> SavedTabs.None(REASON_EMPTY)
            else -> SavedTabs.Found(tabs)
        }
    }

    /**
     * Call when the file list starts without saved tabs and shows the default directory instead.
     * If the saved tabs could not be read, they are kept until the user changes the tabs.
     */
    fun onFallback(saved: SavedTabs.None) {
        keepSavedAfterFailedRead = saved.reason == REASON_UNREADABLE
        OpenTabsLog.log(
            "restore source=fallback reason=${saved.reason} keepSaved=$keepSavedAfterFailedRead"
        )
    }

    /** Deletes the saved tabs if the setting is off, and writes nothing if there are none. */
    fun purgeIfDisabled(): Boolean {
        if (isEnabled() || (read() == null && !hasStored())) {
            return false
        }
        write(null)
        return true
    }

    companion object {
        val app = OpenTabsPersistence(
            { Settings.FILE_LIST_RESTORE_TABS.valueCompat },
            { Settings.FILE_LIST_OPEN_TABS.value },
            { Settings.FILE_LIST_OPEN_TABS.putValue(it) },
            { storedOpenTabsExist() }
        )
    }
}

/**
 * Whether the saved tabs are stored, also when they cannot be read: the setting then returns
 * null, like when nothing is stored.
 */
private fun storedOpenTabsExist(): Boolean =
    defaultSharedPreferences.contains(
        application.getString(R.string.pref_key_file_list_open_tabs)
    )

/** Settings touch the file-system provider, so this must run after it is installed. */
fun observeOpenTabsPersistence() {
    // The observer is called right away, so this also deletes tabs left behind by an older
    // version or an imported settings file while the setting is off.
    Settings.FILE_LIST_RESTORE_TABS.observeForever { OpenTabsPersistence.app.onEnabledChanged() }
}
