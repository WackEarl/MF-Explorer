/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.provider.ftp.client.Mode
import me.zhanghai.android.files.provider.ftp.client.Protocol
import me.zhanghai.android.files.util.ActionState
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
import java.io.IOException

/**
 * Pins how [BaseEditServerFragment] reacts to the states of the connect action of its view model,
 * the part all five edit screens share. The state is set on the view model of a real screen: the
 * connect itself is covered by [BaseEditServerViewModelTest], and the real probe needs a server.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BaseEditServerFragmentTest {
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

    private fun launchFtp(): Activity =
        launchEditServer<EditFtpServerActivity, _>(EditFtpServerFragment.Args()).get()

    private fun viewModel(activity: Activity): EditFtpServerViewModel {
        val fragment = (activity as FragmentActivity).supportFragmentManager.fragments.single()
        return ViewModelProvider(fragment)[EditFtpServerViewModel::class.java]
    }

    /** Sets the connect state the way the view model does, which only the view model can. */
    private fun setConnectState(activity: Activity, state: ActionState<out Storage, Unit>) {
        val field = BaseEditServerViewModel::class.java.getDeclaredField("_connectState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(viewModel(activity)) as MutableStateFlow<ActionState<out Storage, Unit>>).value =
            state
        idleMainLooper()
    }

    private fun isEnabled(activity: Activity, id: Int) = activity.findViewById<View>(id).isEnabled

    private fun visibility(activity: Activity, id: Int) = activity.findViewById<View>(id).visibility

    @Test
    fun runningShowsTheProgressHidesTheFieldsAndLocksTheButtons() {
        val activity = launchFtp()

        setConnectState(activity, ActionState.Running(ftpServer("ftp.example.test")))

        assertEquals(View.VISIBLE, visibility(activity, R.id.progress))
        assertEquals(View.INVISIBLE, visibility(activity, R.id.scrollView))
        assertFalse(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertFalse(isEnabled(activity, R.id.removeOrAddButton))
    }

    @Test
    fun readyAfterRunningReversesIt() {
        val activity = launchFtp()
        setConnectState(activity, ActionState.Running(ftpServer("ftp.example.test")))

        setConnectState(activity, ActionState.Ready())

        assertEquals(View.INVISIBLE, visibility(activity, R.id.progress))
        assertEquals(View.VISIBLE, visibility(activity, R.id.scrollView))
        assertTrue(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertTrue(isEnabled(activity, R.id.removeOrAddButton))
    }

    @Test
    fun successStoresTheServerAndFinishesWithResultOk() {
        val activity = launchFtp()

        setConnectState(activity, ActionState.Success(ftpServer("ftp.example.test"), Unit))

        val servers = storedStorages().filterIsInstance<FtpServer>()
        assertEquals(1, servers.size)
        assertEquals("ftp.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun errorLeavesTheScreenOperableAndOpenAndStoresNothing() {
        val activity = launchFtp()
        val server = ftpServer("ftp.example.test")
        setConnectState(activity, ActionState.Running(server))

        setConnectState(activity, ActionState.Error(server, IOException("connection refused")))

        assertTrue(viewModel(activity).connectState.value is ActionState.Ready)
        assertEquals(View.VISIBLE, visibility(activity, R.id.scrollView))
        assertTrue(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertTrue(isEnabled(activity, R.id.removeOrAddButton))
        assertFalse(activity.isFinishing)
        assertTrue(storedStorages().isEmpty())
    }
}
