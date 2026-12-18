/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import java8.nio.file.Paths
import me.zhanghai.android.files.util.BackgroundExecutor
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.logFailure
import java.util.concurrent.Executor

/**
 * Adds the token of [ShortcutToken] to pinned shortcuts of files that were pinned before the
 * token existed, so that they keep opening. Shortcuts made with the legacy broadcast before
 * Android 8 are not known to the shortcut manager and cannot be updated; opening one shows that
 * it is outdated.
 */
object PinnedShortcutMigration {
    /**
     * Runs the migration in the background, so that the binder calls to the shortcut manager do
     * not block the main thread while the app starts. A shortcut that is opened before the
     * migration has finished is outdated only until then.
     */
    fun updatePinnedShortcuts(context: Context) {
        val appContext = context.applicationContext
        backgroundExecutor.execute { updatePinnedShortcutsNow(appContext) }
    }

    internal fun updatePinnedShortcutsNow(context: Context) {
        try {
            val outdated = ShortcutManagerCompat.getShortcuts(
                context, ShortcutManagerCompat.FLAG_MATCH_PINNED
            ).mapNotNull { shortcut -> updated(context, shortcut) }
            if (outdated.isNotEmpty()) {
                ShortcutManagerCompat.updateShortcuts(context, outdated)
            }
        } catch (e: RuntimeException) {
            e.logFailure(TAG, "Failure in updatePinnedShortcuts")
        }
    }

    /** The shortcut with its token, or null if it needs none or cannot get one. */
    // ShortcutInfoCompat.getIcon() is marked restricted, but it is the only way to read the icon.
    @SuppressLint("RestrictedApi")
    internal fun updated(context: Context, shortcut: ShortcutInfoCompat): ShortcutInfoCompat? {
        val intent = shortcut.intent
        if (intent.action != OpenFileActivity.ACTION_OPEN_FILE) {
            return null
        }
        val path = try {
            intent.extraPath
        } catch (e: RuntimeException) {
            null
        } ?: return null
        if (ShortcutToken.verify(intent, path)) {
            return null
        }
        val newIntent = ShortcutToken.attach(Intent(intent), path)
        return ShortcutInfoCompat.Builder(context, shortcut.id)
            .setShortLabel(shortcut.shortLabel)
            .apply { shortcut.longLabel?.let { setLongLabel(it) } }
            // Keep the icon, which the shortcut would otherwise lose.
            .apply { shortcut.icon?.let { setIcon(it) } }
            .setIntent(newIntent)
            .build()
    }

    internal var backgroundExecutor: Executor = BackgroundExecutor.service

    private const val TAG = "PinnedShortcutMigration"
}
