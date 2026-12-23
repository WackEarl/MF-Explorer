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
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol

/** Pins what the WebDAV edit screen does today, ahead of the refactoring of the edit screens. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditWebDavServerFragmentTest {
    @Before
    fun setUp() {
        setUpEditServerTest()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    private fun webDavServer(host: String) = WebDavServer(
        13L, null, Authority(Protocol.DAVS, host, 443, "dave"), PasswordAuthentication("secret"), ""
    )

    private fun storedWebDavServers(): List<WebDavServer> = storedStorages().filterIsInstance<WebDavServer>()

    @Test
    fun addingAServerStoresItAndFinishesWithResultOk() {
        val activity = launchEditServer<EditWebDavServerActivity, _>(EditWebDavServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "dav.example.test")
        setText(activity, R.id.usernameEdit, "dave")
        click(activity, R.id.removeOrAddButton)

        val servers = storedWebDavServers()
        assertEquals(1, servers.size)
        assertEquals("dav.example.test", servers[0].authority.host)
        assertEquals("dave", servers[0].authority.username)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anEmptyHostIsRejectedAndNothingIsStored() {
        val activity = launchEditServer<EditWebDavServerActivity, _>(EditWebDavServerFragment.Args())
            .get()

        click(activity, R.id.removeOrAddButton)

        assertEquals(
            activity.getString(R.string.storage_edit_webdav_server_host_error_empty),
            activity.findViewById<TextInputLayout>(R.id.hostLayout).error
        )
        assertTrue(storedWebDavServers().isEmpty())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun savingAnEditedServerReplacesItKeepingTheId() {
        Storages.addOrReplace(webDavServer("old.example.test"))
        val activity = launchEditServer<EditWebDavServerActivity, _>(
            EditWebDavServerFragment.Args(webDavServer("old.example.test"))
        ).get()

        setText(activity, R.id.hostEdit, "new.example.test")
        click(activity, R.id.saveOrConnectAndAddButton)

        val servers = storedWebDavServers()
        assertEquals(1, servers.size)
        assertEquals(13L, servers[0].id)
        assertEquals("new.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun removingAServerDeletesItAndFinishesWithResultOk() {
        Storages.addOrReplace(webDavServer("old.example.test"))
        val activity = launchEditServer<EditWebDavServerActivity, _>(
            EditWebDavServerFragment.Args(webDavServer("old.example.test"))
        ).get()

        click(activity, R.id.removeOrAddButton)

        assertTrue(storedWebDavServers().isEmpty())
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }
}
