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
import me.zhanghai.android.files.provider.sftp.client.Authority
import me.zhanghai.android.files.provider.sftp.client.HostKeys
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication

/**
 * Pins what the SFTP edit screen does today, ahead of the refactoring of the edit screens. Unlike
 * the other screens it never calls setResult(), so the result stays RESULT_CANCELED while the screen
 * still closes, and saving forgets the stored host key of the server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditSftpServerFragmentTest {
    @Before
    fun setUp() {
        setUpEditServerTest()
        HostKeys.replaceText(null)
    }

    @After
    fun tearDown() {
        HostKeys.replaceText(null)
        tearDownEditServerTest()
    }

    private fun sftpServer(host: String) = SftpServer(
        12L, null, Authority(host, Authority.DEFAULT_PORT, "bob"), PasswordAuthentication("secret"),
        ""
    )

    private fun storedSftpServers(): List<SftpServer> =
        storedStorages().filterIsInstance<SftpServer>()

    @Test
    fun addingAServerStoresItAndFinishesWithoutSettingAResult() {
        val activity = launchEditServer<EditSftpServerActivity, _>(EditSftpServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "sftp.example.test")
        setText(activity, R.id.usernameEdit, "bob")
        click(activity, R.id.removeOrAddButton)

        val servers = storedSftpServers()
        assertEquals(1, servers.size)
        assertEquals("sftp.example.test", servers[0].authority.host)
        assertEquals("bob", servers[0].authority.username)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anEmptyHostIsRejectedAndNothingIsStored() {
        val activity = launchEditServer<EditSftpServerActivity, _>(EditSftpServerFragment.Args())
            .get()

        click(activity, R.id.removeOrAddButton)

        assertEquals(
            activity.getString(R.string.storage_edit_sftp_server_host_error_empty),
            activity.findViewById<TextInputLayout>(R.id.hostLayout).error
        )
        assertTrue(storedSftpServers().isEmpty())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun savingAnEditedServerReplacesItKeepingTheIdWithoutSettingAResult() {
        Storages.addOrReplace(sftpServer("old.example.test"))
        val activity = launchEditServer<EditSftpServerActivity, _>(
            EditSftpServerFragment.Args(sftpServer("old.example.test"))
        ).get()

        setText(activity, R.id.hostEdit, "new.example.test")
        click(activity, R.id.saveOrConnectAndAddButton)

        val servers = storedSftpServers()
        assertEquals(1, servers.size)
        assertEquals(12L, servers[0].id)
        assertEquals("new.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun removingAServerDeletesItAndFinishesWithoutSettingAResult() {
        Storages.addOrReplace(sftpServer("old.example.test"))
        val activity = launchEditServer<EditSftpServerActivity, _>(
            EditSftpServerFragment.Args(sftpServer("old.example.test"))
        ).get()

        click(activity, R.id.removeOrAddButton)

        assertTrue(storedSftpServers().isEmpty())
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun savingForgetsTheKnownHostKey() {
        // The colon is escaped because HostKeys reads and writes java.util.Properties.
        HostKeys.replaceText("sftp.example.test\\:22=AAAA\nother.example.test\\:22=BBBB\n")
        val activity = launchEditServer<EditSftpServerActivity, _>(EditSftpServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "sftp.example.test")
        setText(activity, R.id.usernameEdit, "bob")
        click(activity, R.id.removeOrAddButton)

        val keys = HostKeys.exportText().orEmpty()
        assertFalse(keys, keys.contains("sftp.example.test\\:22"))
        assertTrue(keys, keys.contains("other.example.test\\:22=BBBB"))
    }
}
