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
import me.zhanghai.android.files.provider.nfs.client.Authority

/**
 * Pins what the NFS edit screen does today, ahead of the refactoring of the edit screens. Unlike
 * the other screens it never calls setResult(), so the result stays RESULT_CANCELED while the screen
 * still closes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EditNfsServerFragmentTest {
    @Before
    fun setUp() {
        setUpEditServerTest()
    }

    @After
    fun tearDown() {
        tearDownEditServerTest()
    }

    private fun nfsServer(host: String) =
        NfsServer(15L, null, Authority(host, 2049, "/export", 1000, 100), "")

    private fun storedNfsServers(): List<NfsServer> = storedStorages().filterIsInstance<NfsServer>()

    @Test
    fun addingAServerStoresItAndFinishesWithoutSettingAResult() {
        val activity = launchEditServer<EditNfsServerActivity, _>(EditNfsServerFragment.Args())
            .get()

        setText(activity, R.id.hostEdit, "nfs.example.test")
        setText(activity, R.id.exportEdit, "/export")
        click(activity, R.id.removeOrAddButton)

        val servers = storedNfsServers()
        assertEquals(1, servers.size)
        assertEquals("nfs.example.test", servers[0].authority.host)
        assertEquals("/export", servers[0].authority.export)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun anEmptyHostIsRejectedAndNothingIsStored() {
        val activity = launchEditServer<EditNfsServerActivity, _>(EditNfsServerFragment.Args())
            .get()

        click(activity, R.id.removeOrAddButton)

        assertEquals(
            activity.getString(R.string.storage_edit_nfs_server_host_error_empty),
            activity.findViewById<TextInputLayout>(R.id.hostLayout).error
        )
        assertTrue(storedNfsServers().isEmpty())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun savingAnEditedServerReplacesItKeepingTheIdWithoutSettingAResult() {
        Storages.addOrReplace(nfsServer("old.example.test"))
        val activity = launchEditServer<EditNfsServerActivity, _>(
            EditNfsServerFragment.Args(nfsServer("old.example.test"))
        ).get()

        setText(activity, R.id.hostEdit, "new.example.test")
        click(activity, R.id.saveOrConnectAndAddButton)

        val servers = storedNfsServers()
        assertEquals(1, servers.size)
        assertEquals(15L, servers[0].id)
        assertEquals("new.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun removingAServerDeletesItAndFinishesWithoutSettingAResult() {
        Storages.addOrReplace(nfsServer("old.example.test"))
        val activity = launchEditServer<EditNfsServerActivity, _>(
            EditNfsServerFragment.Args(nfsServer("old.example.test"))
        ).get()

        click(activity, R.id.removeOrAddButton)

        assertTrue(storedNfsServers().isEmpty())
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }
}
