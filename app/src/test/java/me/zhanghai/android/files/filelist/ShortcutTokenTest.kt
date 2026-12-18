/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import java8.nio.file.Paths
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.extraPath
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Home screen shortcuts open a path through the exported OpenFileActivity, only with a token. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutTokenTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var path: java8.nio.file.Path
    private lateinit var otherPath: java8.nio.file.Path

    @Before
    fun setUp() {
        Class.forName("me.zhanghai.android.files.app.AppProviderKt")
            .getDeclaredField("application")
            .apply { isAccessible = true }
            .set(null, context)
        if (!FileSystemProviders.isInstalled) {
            FileSystemProviders.install()
        }
        path = Paths.get("/storage/emulated/0/docs/a.pdf")
        otherPath = Paths.get("/storage/emulated/0/docs/b.pdf")
    }

    private fun shortcutIntent(path: java8.nio.file.Path) =
        OpenFileActivity.createIntent(path, MimeType.PDF)

    @Test
    fun aValidTokenIsAccepted() {
        val intent = ShortcutToken.attach(shortcutIntent(path), path)

        assertTrue(ShortcutToken.verify(intent, path))
    }

    @Test
    fun aMissingOrWrongTokenIsRefused() {
        assertFalse(ShortcutToken.verify(shortcutIntent(path), path))
        val wrong = shortcutIntent(path).putExtra(
            "${context.packageName}.extra.SHORTCUT_TOKEN", "not-the-token"
        )
        assertFalse(ShortcutToken.verify(wrong, path))
    }

    @Test
    fun aPathChangedUnderTheSameTokenIsRefused() {
        val intent = ShortcutToken.attach(shortcutIntent(path), path)
        intent.extraPath = otherPath

        assertFalse(ShortcutToken.verify(intent, intent.extraPath!!))
    }

    @Test
    fun aShortcutWithoutAValidTokenOpensNothing() {
        val activity = Robolectric.buildActivity(
            OpenFileActivity::class.java, shortcutIntent(path).setType(MimeType.PDF.value)
        ).create().get()

        assertTrue(activity.isFinishing)
        assertNull(org.robolectric.Shadows.shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aShortcutWithAValidTokenIsOpened() {
        val intent = ShortcutToken.attach(shortcutIntent(path), path).setType(MimeType.PDF.value)
        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertNotNull(org.robolectric.Shadows.shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aPinnedShortcutWithoutATokenGetsOne() {
        val old = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel("a.pdf")
            .setIntent(shortcutIntent(path))
            .build()

        val updated = PinnedShortcutMigration.updated(context, old)

        assertNotNull(updated)
        assertTrue(ShortcutToken.verify(updated!!.intent, path))
        assertNull(PinnedShortcutMigration.updated(context, updated))
    }

    @Test
    fun aPinnedDirectoryShortcutIsLeftAlone() {
        val directory = ShortcutInfoCompat.Builder(context, "dir")
            .setShortLabel("dir")
            .setIntent(Intent(Intent.ACTION_VIEW))
            .build()

        assertNull(PinnedShortcutMigration.updated(context, directory))
    }
}
