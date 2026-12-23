/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import com.google.android.material.textfield.TextInputEditText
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
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.provider.ftp.client.Mode
import me.zhanghai.android.files.provider.ftp.client.Protocol

/** Pins what the FTP edit screen does today, ahead of the refactoring of the edit screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditFtpServerFragmentTest {
    @Before
    fun setUp() {
        setUpEditServerTest()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    private fun ftpServer(host: String) = FtpServer(
        13L, null, Authority(Protocol.FTP, host, 21, "carol", Mode.PASSIVE, "UTF-8"), "secret", ""
    )

    private fun storedFtpServers(): List<FtpServer> = storedStorages().filterIsInstance<FtpServer>()

    @Test
    fun addingAServerStoresItAndFinishesWithResultOk() {
        val activity = launchEditServer<EditFtpServerActivity, _>(EditFtpServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "ftp.example.test")
        setText(activity, R.id.usernameEdit, "carol")
        click(activity, R.id.removeOrAddButton)

        val servers = storedFtpServers()
        assertEquals(1, servers.size)
        assertEquals("ftp.example.test", servers[0].authority.host)
        assertEquals("carol", servers[0].authority.username)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anEmptyHostIsRejectedAndNothingIsStored() {
        val activity = launchEditServer<EditFtpServerActivity, _>(EditFtpServerFragment.Args())
            .get()

        click(activity, R.id.removeOrAddButton)

        assertEquals(
            activity.getString(R.string.storage_edit_ftp_server_host_error_empty),
            activity.findViewById<TextInputLayout>(R.id.hostLayout).error
        )
        assertTrue(storedFtpServers().isEmpty())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun savingAnEditedServerReplacesItKeepingTheId() {
        Storages.addOrReplace(ftpServer("old.example.test"))
        val activity = launchEditServer<EditFtpServerActivity, _>(
            EditFtpServerFragment.Args(ftpServer("old.example.test"))
        ).get()

        setText(activity, R.id.hostEdit, "new.example.test")
        click(activity, R.id.saveOrConnectAndAddButton)

        val servers = storedFtpServers()
        assertEquals(1, servers.size)
        assertEquals(13L, servers[0].id)
        assertEquals("new.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun aChangedPasswordAloneIsStoredAndShownWhenTheServerIsOpenedAgain() {
        Storages.addOrReplace(ftpServer("ftp.example.test"))
        val first = launchEditServer<EditFtpServerActivity, _>(
            EditFtpServerFragment.Args(storedFtpServers().single())
        ).get()
        setText(first, R.id.passwordEdit, "changed")
        click(first, R.id.saveOrConnectAndAddButton)

        val second = launchEditServer<EditFtpServerActivity, _>(
            EditFtpServerFragment.Args(storedFtpServers().single())
        ).get()

        assertEquals("changed", second.findViewById<TextInputEditText>(R.id.passwordEdit).text.toString())
        assertEquals("changed", storedFtpServers().single().password)
    }

    @Test
    fun removingAServerDeletesItAndFinishesWithResultOk() {
        Storages.addOrReplace(ftpServer("old.example.test"))
        val activity = launchEditServer<EditFtpServerActivity, _>(
            EditFtpServerFragment.Args(ftpServer("old.example.test"))
        ).get()

        click(activity, R.id.removeOrAddButton)

        assertTrue(storedFtpServers().isEmpty())
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }
}
