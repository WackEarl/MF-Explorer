/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.content.DialogInterface
import android.graphics.Rect
import android.view.View
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.NestedScrollView
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.smb.client.Authority
import me.zhanghai.android.files.settings.EncryptedSecrets
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.settings.StoragesSettingLiveData
import me.zhanghai.android.files.util.valueCompat
import org.junit.After
import org.junit.Assert.assertEquals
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
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * The notice on the storage list for stored credentials that cannot be read, and the confirmation
 * before they are reset (#537).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorageListFragmentTest {
    private val smb = SmbServer(
        11L, "Files", Authority("smb.example.test", 445, "alice", "WORK"), "smb-secret", "share"
    )

    private lateinit var secretsKey: String
    private var blobBeforeReset: String? = null

    @Before
    fun setUp() {
        setUpEditServerTest()
        secretsKey = StoragesSettingLiveData.secretsKey(application.getString(R.string.pref_key_storages))
        ShadowToast.reset()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    private fun storedSecrets(): String? = defaultSharedPreferences.getString(secretsKey, null)

    /** Stores a server with a password, as the app does. */
    private fun storeServerWithPassword() {
        Settings.STORAGES.putValue(listOf(smb))
        assertNotNull(storedSecrets())
    }

    /** The stored credentials stay, but the key to read them is gone. */
    private fun makeSecretsUnreadable(): String {
        val unreadable = "mf-encrypted:" + android.util.Base64.encodeToString(
            ByteArray(40) { (it * 7).toByte() }, android.util.Base64.NO_WRAP
        )
        defaultSharedPreferences.edit().putString(secretsKey, unreadable).commit()
        idleMainLooper()
        return unreadable
    }

    private fun launchList(): StorageListActivity =
        Robolectric.buildActivity(StorageListActivity::class.java)
            .create().start().resume().visible()
            .also { idleMainLooper() }
            .get()

    private fun card(activity: StorageListActivity): View =
        activity.findViewById(R.id.secretsUnreadableCard)

    private fun clickReset(activity: StorageListActivity): AlertDialog {
        click(activity, R.id.resetSecretsButton)
        return ShadowDialog.getLatestDialog() as AlertDialog
    }

    private fun press(dialog: AlertDialog, button: Int) {
        dialog.getButton(button).performClick()
        idleMainLooper()
    }

    @Test
    fun theNoticeIsHiddenWhenTheStoredCredentialsCanBeRead() {
        storeServerWithPassword()

        val activity = launchList()

        assertEquals(View.GONE, card(activity).visibility)
    }

    @Test
    fun theNoticeIsHiddenWithoutStoredCredentials() {
        val activity = launchList()

        assertEquals(View.GONE, card(activity).visibility)
    }

    @Test
    fun theNoticeIsShownWhenTheStoredCredentialsCannotBeRead() {
        storeServerWithPassword()
        makeSecretsUnreadable()

        val activity = launchList()

        assertEquals(View.VISIBLE, card(activity).visibility)
    }

    @Test
    fun theResetButtonOpensTheDialogAndChangesNothing() {
        storeServerWithPassword()
        val unreadable = makeSecretsUnreadable()
        val activity = launchList()

        val dialog = clickReset(activity)

        assertTrue(dialog.isShowing)
        assertEquals(unreadable, storedSecrets())
        assertEquals(View.VISIBLE, card(activity).visibility)
    }

    @Test
    fun cancelKeepsTheStoredCredentials() {
        storeServerWithPassword()
        val unreadable = makeSecretsUnreadable()
        val activity = launchList()
        val dialog = clickReset(activity)

        press(dialog, DialogInterface.BUTTON_NEGATIVE)

        assertFalse(dialog.isShowing)
        assertEquals(unreadable, storedSecrets())
        assertEquals(View.VISIBLE, card(activity).visibility)
        assertNull(ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun resetRemovesTheStoredCredentialsKeepsTheServerAndHidesTheNotice() {
        storeServerWithPassword()
        makeSecretsUnreadable()
        val activity = launchList()
        val dialog = clickReset(activity)

        press(dialog, DialogInterface.BUTTON_POSITIVE)

        assertNull(storedSecrets())
        assertEquals(View.GONE, card(activity).visibility)
        assertEquals(
            activity.getString(R.string.storage_list_reset_secrets_done),
            ShadowToast.getTextOfLatestToast()
        )
        val server = storedStorages().filterIsInstance<SmbServer>().single()
        assertEquals(smb.id, server.id)
        assertTrue(server.isSecretMissing)
    }

    /**
     * The key of the stored credentials is gone when the list opens and back when the dialog is
     * confirmed. The stored value does not change, so no preference change reloads the list.
     */
    private fun confirmResetWhileTheKeyIsBackAgain(): StorageListActivity {
        storeServerWithPassword()
        EncryptedSecrets.replaceDefaultForTesting(FakeSecretCipher(seed = 1))
        Settings.STORAGES.reload()
        val activity = launchList()
        assertEquals(View.VISIBLE, card(activity).visibility)
        assertTrue(storedStorages().filterIsInstance<SmbServer>().single().isSecretMissing)
        val dialog = clickReset(activity)
        blobBeforeReset = storedSecrets()
        EncryptedSecrets.replaceDefaultForTesting(FakeSecretCipher())
        press(dialog, DialogInterface.BUTTON_POSITIVE)
        return activity
    }

    @Test
    fun resetKeepsTheCredentialsThatCanBeReadAgainAndSaysSo() {
        val activity = confirmResetWhileTheKeyIsBackAgain()

        assertNotNull(blobBeforeReset)
        assertEquals(blobBeforeReset, storedSecrets())
        assertEquals(
            activity.getString(R.string.storage_list_reset_secrets_readable),
            ShadowToast.getTextOfLatestToast()
        )
        assertEquals(1, ShadowToast.shownToastCount())
    }

    @Test
    fun resetThatFindsTheCredentialsReadableAgainReloadsTheListAndHidesTheNotice() {
        val activity = confirmResetWhileTheKeyIsBackAgain()

        assertEquals(View.GONE, card(activity).visibility)
        val server = storedStorages().filterIsInstance<SmbServer>().single()
        assertFalse(server.isSecretMissing)
        assertEquals(smb.password, server.password)
    }

    @Test
    fun resetRemovesOnlyTheCredentialsOfTheServers() {
        storeServerWithPassword()
        Settings.FTP_SERVER_PASSWORD.putValue("ftp-server-secret")
        makeSecretsUnreadable()
        val activity = launchList()
        val ftpKey = application.getString(R.string.pref_key_ftp_server_password)
        val before = defaultSharedPreferences.all.toMap()
        assertTrue(before.containsKey(secretsKey))
        assertTrue(before.containsKey(ftpKey))

        press(clickReset(activity), DialogInterface.BUTTON_POSITIVE)

        val after = defaultSharedPreferences.all
        assertNull(storedSecrets())
        assertEquals(before.keys - secretsKey, after.keys)
        for (key in after.keys) {
            assertEquals("preference $key", before[key], after[key])
        }
        assertEquals("ftp-server-secret", Settings.FTP_SERVER_PASSWORD.valueCompat)
    }

    private fun servers(count: Int): List<SmbServer> =
        (1..count).map {
            SmbServer(
                20L + it, "Server $it", Authority("smb$it.example.test", 445, "alice", "WORK"),
                "secret$it", "share"
            )
        }

    /**
     * The notice scrolls with the list: with a large font on a landscape phone it must not take
     * the screen from the servers (#537). Measured in dp, like the review did.
     *
     * @return the height of the notice and of the visible part of the screen in dp, and the
     * number of servers fully in view when scrolled to the end.
     */
    private fun measureNotice(
        qualifiers: String,
        fontScale: Float,
        serverCount: Int
    ): Triple<Float, Float, Int> {
        RuntimeEnvironment.setFontScale(fontScale)
        RuntimeEnvironment.setQualifiers(qualifiers)
        RuntimeEnvironment.setFontScale(fontScale)
        Settings.STORAGES.putValue(servers(serverCount))
        makeSecretsUnreadable()
        val activity = launchList()
        assertEquals(fontScale, activity.resources.configuration.fontScale, 0f)
        val density = activity.resources.displayMetrics.density
        val scrollView = activity.findViewById<NestedScrollView>(R.id.scrollView)
        val list = activity.findViewById<RecyclerView>(R.id.recyclerView)
        val card = card(activity)
        assertEquals(View.VISIBLE, card.visibility)
        // The notice is part of what scrolls, not fixed above it.
        var parent = card.parent
        while (parent != null && parent !== scrollView) parent = parent.parent
        assertTrue("the notice is inside the scrolling view", parent === scrollView)
        // Every server is laid out in full, nothing is cut by a fixed height.
        assertEquals(serverCount, list.childCount)
        assertEquals(serverCount * list.getChildAt(0).height, list.height)
        val content = scrollView.getChildAt(0)
        val viewport = scrollView.height - scrollView.paddingBottom
        assertTrue("the content scrolls", content.height > viewport)
        // Scrolled to the end, every server is reachable and the notice is out of the way.
        scrollView.scrollTo(0, content.height)
        val rowsInView = (0 until list.childCount).count {
            val row = list.getChildAt(it)
            val rect = Rect(0, 0, row.width, row.height)
            scrollView.offsetDescendantRectToMyCoords(row, rect)
            rect.top >= scrollView.scrollY && rect.bottom <= scrollView.scrollY + viewport
        }
        val last = list.getChildAt(serverCount - 1)
        val lastRect = Rect(0, 0, last.width, last.height)
        scrollView.offsetDescendantRectToMyCoords(last, lastRect)
        assertTrue("the last server is reachable", lastRect.bottom <= scrollView.scrollY + viewport)
        println(
            "MEASURE $qualifiers font=$fontScale: card=${card.height / density}dp " +
                "viewport=${viewport / density}dp rowHeight=${last.height / density}dp " +
                "rowsFullyInViewAtEnd=$rowsInView of $serverCount"
        )
        return Triple(card.height / density, viewport / density, rowsInView)
    }

    @Test
    fun theNoticeScrollsWithTheListInLandscapeWithTheLargestFont() {
        val (_, _, rowsInView) = measureNotice("+w891dp-h411dp-land", 2.0f, 12)

        assertTrue("several servers are in view after scrolling: $rowsInView", rowsInView >= 3)
    }

    @Test
    fun theNoticeScrollsWithTheListInPortraitWithTheLargestFont() {
        val (_, _, rowsInView) = measureNotice("+w411dp-h891dp-port", 2.0f, 12)

        assertTrue("several servers are in view after scrolling: $rowsInView", rowsInView >= 3)
    }

    @Test
    fun theNoticeScrollsWithTheListInLandscapeWithTheDefaultFont() {
        val (_, _, rowsInView) = measureNotice("+w891dp-h411dp-land", 1.0f, 12)

        assertTrue("several servers are in view after scrolling: $rowsInView", rowsInView >= 3)
    }

    @Test
    fun theDialogSurvivesARotation() {
        storeServerWithPassword()
        val unreadable = makeSecretsUnreadable()
        val controller = Robolectric.buildActivity(StorageListActivity::class.java)
            .create().start().resume().visible()
        idleMainLooper()
        click(controller.get(), R.id.resetSecretsButton)

        controller.recreate()
        idleMainLooper()

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        assertEquals(unreadable, storedSecrets())
        press(dialog, DialogInterface.BUTTON_POSITIVE)
        assertNull(storedSecrets())
    }
}
