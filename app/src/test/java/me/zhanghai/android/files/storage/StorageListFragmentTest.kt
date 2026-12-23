/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.content.DialogInterface
import android.view.View
import androidx.appcompat.app.AlertDialog
import me.zhanghai.android.files.R
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.app.defaultSharedPreferences
import me.zhanghai.android.files.provider.smb.client.Authority
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.settings.StoragesSettingLiveData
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
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowToast

/**
 * The notice on the storage list for stored credentials that cannot be read, and the confirmation
 * before they are reset (#537).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class StorageListFragmentTest {
    private val smb = SmbServer(
        11L, "Files", Authority("smb.example.test", 445, "alice", "WORK"), "smb-secret", "share"
    )

    private lateinit var secretsKey: String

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
