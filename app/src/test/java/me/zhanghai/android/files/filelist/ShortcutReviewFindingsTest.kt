/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.ComponentName
import android.content.Intent
import android.os.Looper
import androidx.core.graphics.drawable.IconCompat
import androidx.core.content.pm.ShortcutInfoCompat
import java8.nio.file.Paths
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.MimeType
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.provider.FileSystemProviders
import me.zhanghai.android.files.util.EXTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.INTERNAL_VIDEO_PLAYER_CLASS_NAME
import me.zhanghai.android.files.util.EXTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.INTERNAL_PDF_VIEWER_CLASS_NAME
import me.zhanghai.android.files.util.putArgs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/** Review findings N-4 to N-9 of the shortcut token and the internal video player and PDF viewer. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShortcutReviewFindingsTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var path: java8.nio.file.Path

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
    }

    // N-4

    private fun chooserOfOpenAs(item: Int): Intent {
        val activity = Robolectric.buildActivity(
            OpenFileAsDialogActivity::class.java,
            Intent().putArgs(OpenFileAsDialogFragment.Args(path))
        ).setup().get()
        val dialog = ShadowDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        dialog.listView.performItemClick(null, item, item.toLong())
        shadowOf(Looper.getMainLooper()).idle()
        val chooser = shadowOf(activity).nextStartedActivity
        assertNotNull(chooser)
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        return chooser
    }

    private fun initialIntents(chooser: Intent): List<Intent> =
        chooser.getParcelableArrayExtra(Intent.EXTRA_INITIAL_INTENTS)
            ?.map { it as Intent }.orEmpty()

    private fun excludedComponents(chooser: Intent): List<ComponentName> =
        chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)
            ?.map { it as ComponentName }.orEmpty()

    @Test
    fun openAsAnyFileOffersTheInternalVideoPlayerAndPdfViewerInsteadOfTheirAliases() {
        val chooser = chooserOfOpenAs(ANY_FILE)

        val own = initialIntents(chooser).map { it.component?.className }
        assertEquals(
            "own entries: $own",
            listOf(INTERNAL_VIDEO_PLAYER_CLASS_NAME, INTERNAL_PDF_VIEWER_CLASS_NAME),
            own
        )
        val excluded = excludedComponents(chooser).map { it.className }
        assertTrue("video alias not excluded: $excluded", EXTERNAL_VIDEO_PLAYER_CLASS_NAME in excluded)
        assertTrue("PDF alias not excluded: $excluded", EXTERNAL_PDF_VIEWER_CLASS_NAME in excluded)
    }

    @Test
    fun openAsAnyFileOffersTheInternalPdfViewerInsteadOfItsAlias() {
        val chooser = chooserOfOpenAs(ANY_FILE)

        val own = initialIntents(chooser).map { it.component?.className }
        assertTrue("own viewer missing: $own", INTERNAL_PDF_VIEWER_CLASS_NAME in own)
        val excluded = excludedComponents(chooser).map { it.className }
        assertTrue("alias not excluded: $excluded", EXTERNAL_PDF_VIEWER_CLASS_NAME in excluded)
    }

    @Test
    fun openAsVideoOffersTheInternalVideoPlayerInsteadOfItsAlias() {
        val chooser = chooserOfOpenAs(VIDEO)

        val own = initialIntents(chooser).map { it.component?.className }
        assertTrue("own player missing: $own", INTERNAL_VIDEO_PLAYER_CLASS_NAME in own)
        val excluded = excludedComponents(chooser).map { it.className }
        assertTrue("alias not excluded: $excluded", EXTERNAL_VIDEO_PLAYER_CLASS_NAME in excluded)
    }

    @Test
    fun openAsTextKeepsThePlainChooser() {
        val chooser = chooserOfOpenAs(TEXT)

        assertTrue(initialIntents(chooser).isEmpty())
        assertTrue(excludedComponents(chooser).isEmpty())
    }

    // N-5

    @Test
    fun theMigrationKeepsTheShortcutIcon() {
        val icon = IconCompat.createWithResource(context, R.mipmap.file_shortcut_icon)
        val old = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel("a.pdf")
            .setLongLabel("Document a.pdf")
            .setIcon(icon)
            .setIntent(OpenFileActivity.createIntent(path, "video/mp4".asMimeType()))
            .build()

        val updated = PinnedShortcutMigration.updated(context, old)

        assertNotNull(updated)
        assertTrue(ShortcutToken.verify(updated!!.intent, path))
        assertNotNull("icon lost", updated.icon)
        assertEquals(icon.resId, updated.icon!!.resId)
        assertEquals("a.pdf", updated.shortLabel)
        assertEquals("Document a.pdf", updated.longLabel)
        assertEquals(old.id, updated.id)
    }

    @Test
    fun theMigrationKeepsTheShortcutIconOfAPdfShortcut() {
        val icon = IconCompat.createWithResource(context, R.mipmap.file_shortcut_icon)
        val old = ShortcutInfoCompat.Builder(context, path.toString())
            .setShortLabel("a.pdf")
            .setLongLabel("Document a.pdf")
            .setIcon(icon)
            .setIntent(OpenFileActivity.createIntent(path, MimeType.PDF))
            .build()

        val updated = PinnedShortcutMigration.updated(context, old)

        assertNotNull(updated)
        assertTrue(ShortcutToken.verify(updated!!.intent, path))
        assertNotNull("icon lost", updated.icon)
        assertEquals(icon.resId, updated.icon!!.resId)
        assertEquals("a.pdf", updated.shortLabel)
        assertEquals("Document a.pdf", updated.longLabel)
        assertEquals(old.id, updated.id)
    }

    // N-6: background

    // The executor exists only once the migration runs in the background; without it the
    // migration runs inline, which the assertions below catch.
    private fun replaceBackgroundExecutor(executor: java.util.concurrent.Executor): () -> Unit {
        val field = runCatching {
            PinnedShortcutMigration::class.java.getDeclaredField("backgroundExecutor")
                .apply { isAccessible = true }
        }.getOrNull() ?: return {}
        val old = field.get(PinnedShortcutMigration) as java.util.concurrent.Executor
        field.set(PinnedShortcutMigration, executor)
        return { field.set(PinnedShortcutMigration, old) }
    }

    @Test
    fun theMigrationDoesNotRunOnTheCallingThread() {
        val caller = Thread.currentThread()
        var worker: Thread? = null
        val ran = java.util.concurrent.CountDownLatch(1)
        val restore = replaceBackgroundExecutor(java.util.concurrent.Executor { runnable ->
            Thread {
                worker = Thread.currentThread()
                runnable.run()
                ran.countDown()
            }.start()
        })
        try {
            PinnedShortcutMigration.updatePinnedShortcuts(context)
            assertTrue(ran.await(10, java.util.concurrent.TimeUnit.SECONDS))
        } finally {
            restore()
        }
        assertNotNull(worker)
        assertNotEquals(caller, worker)
    }

    @Test
    fun theMigrationReturnsBeforeItHasRun() {
        val queued = mutableListOf<Runnable>()
        val restore = replaceBackgroundExecutor(java.util.concurrent.Executor { queued += it })
        try {
            PinnedShortcutMigration.updatePinnedShortcuts(context)
        } finally {
            restore()
        }
        assertEquals(1, queued.size)
    }

    // N-6: key

    private fun preferences() = context.getSharedPreferences("shortcut_token", 0)

    private fun clearKeyCache() {
        runCatching {
            ShortcutToken::class.java.getDeclaredField("cachedKey")
                .apply { isAccessible = true }
                .set(ShortcutToken, null)
        }
    }

    @Test
    fun aWrappedKeyIsNotReplacedByASecondKeyWhenTheKeystoreIsUnavailable() {
        // Robolectric has no Android Keystore, so the wrapped key cannot be unwrapped here.
        preferences().edit().clear()
            .putString("wrapped_key", "AAAA")
            .putString("wrapped_key_iv", "AAAAAAAAAAAAAAAA")
            .commit()
        clearKeyCache()

        val token = runCatching { ShortcutToken.sign(path) }

        assertTrue("expected the key to be refused, got $token", token.isFailure)
        assertFalse("a second key was stored", preferences().contains("key"))
    }

    @Test
    fun anExistingPlainKeyStaysInUse() {
        val key = ByteArray(32) { it.toByte() }
        preferences().edit().clear()
            .putString("key", android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP))
            .commit()
        clearKeyCache()
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key, "HmacSHA256"))
        val expected = android.util.Base64.encodeToString(
            mac.doFinal(path.toUri().toString().toByteArray()), android.util.Base64.NO_WRAP
        )

        assertEquals(expected, ShortcutToken.sign(path))
    }

    @Test
    fun theKeyIsCreatedOnlyOnce() {
        preferences().edit().clear().commit()
        clearKeyCache()
        val first = ShortcutToken.sign(path)
        clearKeyCache()

        assertEquals(first, ShortcutToken.sign(path))
    }

    // N-7

    /**
     * On current Android versions getStringExtra() returns null for an extra of another type, but
     * it threw ClassCastException on older versions and for extras that cannot be unmarshalled.
     * The intent simulates that by throwing when the path extra is read.
     */
    private class IntentThrowingOnPathExtra : Intent(OpenFileActivity.ACTION_OPEN_FILE) {
        override fun getStringExtra(name: String?): String? {
            if (name?.endsWith(".extra.PATH_URI") == true) {
                throw ClassCastException("extra is not a String")
            }
            return super.getStringExtra(name)
        }
    }

    @Test
    fun aPathExtraThatCannotBeReadDoesNotCrashTheShortcutActivity() {
        val intent = IntentThrowingOnPathExtra().setType("video/mp4".asMimeType().value)
        // The simulation itself must fail the way the old platform did.
        assertTrue(runCatching { intent.extraPath }.exceptionOrNull() is ClassCastException)

        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aPathExtraThatCannotBeReadDoesNotCrashTheShortcutActivityOfAPdfShortcut() {
        val intent = IntentThrowingOnPathExtra().setType(MimeType.PDF.value)
        // The simulation itself must fail the way the old platform did.
        assertTrue(runCatching { intent.extraPath }.exceptionOrNull() is ClassCastException)

        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aPathExtraOfAnotherTypeDoesNotCrashTheShortcutActivity() {
        val intent = Intent(OpenFileActivity.ACTION_OPEN_FILE)
            .setType("video/mp4".asMimeType().value)
            .putExtra("${context.packageName}.extra.PATH_URI", 42)

        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test
    fun aPathExtraOfAnotherTypeDoesNotCrashTheShortcutActivityOfAPdfShortcut() {
        val intent = Intent(OpenFileActivity.ACTION_OPEN_FILE)
            .setType(MimeType.PDF.value)
            .putExtra("${context.packageName}.extra.PATH_URI", 42)

        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    // N-8

    @Test
    fun anOldShortcutWithoutATokenAsksToTapItAgainAfterTheUpdate() {
        val intent = Intent(OpenFileActivity.ACTION_OPEN_FILE)
            .setType("video/mp4".asMimeType().value)
            .putExtra("${context.packageName}.extra.PATH_URI", path.toUri().toString())
        assertFalse(ShortcutToken.hasToken(intent))

        val activity = Robolectric.buildActivity(OpenFileActivity::class.java, intent).create().get()

        assertTrue(activity.isFinishing)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(
            "Shortcut updated, please tap it again",
            org.robolectric.shadows.ShadowToast.getTextOfLatestToast()
        )
    }

    @Test
    @Config(sdk = [35], qualifiers = "de")
    fun theGermanTextOfAnOldShortcutAsksToTapItAgain() {
        assertEquals(
            "Verknüpfung aktualisiert, bitte nochmal antippen",
            context.getString(R.string.shortcut_outdated)
        )
    }

    companion object {
        private const val TEXT = 0
        private const val VIDEO = 3
        private const val ANY_FILE = 5
    }
}
