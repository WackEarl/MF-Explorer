/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import com.google.android.material.textfield.TextInputLayout
import me.zhanghai.android.files.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import me.zhanghai.android.files.provider.smb.client.Authority

/** Pins what the SMB edit screen does today, ahead of the refactoring of the edit screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditSmbServerFragmentTest {
    @Before
    fun setUp() {
        setUpEditServerTest()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    private fun smbServer(host: String) = SmbServer(
        11L, null, Authority(host, Authority.DEFAULT_PORT, "alice", null), "secret", ""
    )

    private fun storedSmbServers(): List<SmbServer> = storedStorages().filterIsInstance<SmbServer>()

    @Test
    fun addingAServerStoresItAndFinishesWithResultOk() {
        val activity = launchEditServer<EditSmbServerActivity, _>(EditSmbServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "smb.example.test")
        setText(activity, R.id.usernameEdit, "alice")
        click(activity, R.id.removeOrAddButton)

        val servers = storedSmbServers()
        assertEquals(1, servers.size)
        assertEquals("smb.example.test", servers[0].authority.host)
        assertEquals("alice", servers[0].authority.username)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anEmptyHostIsRejectedAndNothingIsStored() {
        val activity = launchEditServer<EditSmbServerActivity, _>(EditSmbServerFragment.Args())
            .get()

        click(activity, R.id.removeOrAddButton)

        assertEquals(
            activity.getString(R.string.storage_edit_smb_server_host_error_empty),
            activity.findViewById<TextInputLayout>(R.id.hostLayout).error
        )
        assertTrue(storedSmbServers().isEmpty())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun savingAnEditedServerReplacesItKeepingTheId() {
        Storages.addOrReplace(smbServer("old.example.test"))
        val activity = launchEditServer<EditSmbServerActivity, _>(
            EditSmbServerFragment.Args(smbServer("old.example.test"))
        ).get()

        setText(activity, R.id.hostEdit, "new.example.test")
        click(activity, R.id.saveOrConnectAndAddButton)

        val servers = storedSmbServers()
        assertEquals(1, servers.size)
        assertEquals(11L, servers[0].id)
        assertEquals("new.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun removingAServerDeletesItAndFinishesWithResultOk() {
        Storages.addOrReplace(smbServer("old.example.test"))
        val activity = launchEditServer<EditSmbServerActivity, _>(
            EditSmbServerFragment.Args(smbServer("old.example.test"))
        ).get()

        click(activity, R.id.removeOrAddButton)

        assertTrue(storedSmbServers().isEmpty())
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun contractParsesOkAsTrueAndCanceledAsFalse() {
        val contract = EditSmbServerActivity.Contract()

        assertTrue(contract.parseResult(Activity.RESULT_OK, null))
        assertFalse(contract.parseResult(Activity.RESULT_CANCELED, null))
    }
}
