/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import android.util.Log
import android.view.View
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.textfield.TextInputLayout
import kotlinx.coroutines.flow.MutableStateFlow
import me.zhanghai.android.files.R
import me.zhanghai.android.files.provider.nfs.client.ClientException
import me.zhanghai.android.files.provider.sftp.client.HostKeys
import me.zhanghai.android.files.util.ActionState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.io.IOException
import me.zhanghai.android.files.provider.ftp.client.Authority as FtpAuthority
import me.zhanghai.android.files.provider.ftp.client.Mode as FtpMode
import me.zhanghai.android.files.provider.ftp.client.Protocol as FtpProtocol
import me.zhanghai.android.files.provider.nfs.client.Authority as NfsAuthority
import me.zhanghai.android.files.provider.sftp.client.Authority as SftpAuthority
import me.zhanghai.android.files.provider.sftp.client.PasswordAuthentication as SftpPassword
import me.zhanghai.android.files.provider.smb.client.Authority as SmbAuthority
import me.zhanghai.android.files.provider.webdav.client.Authority as WebDavAuthority
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication as WebDavPassword
import me.zhanghai.android.files.provider.webdav.client.Protocol as WebDavProtocol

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
        HostKeys.replaceText(null)
        ShadowLog.clear()
    }

    @After
    fun tearDown() {
        HostKeys.replaceText(null)
        tearDownEditServerTest()
    }

    private val connectionRefused = IOException("connection refused")

    private fun ftpServer(host: String) = FtpServer(
        13L, null, FtpAuthority(FtpProtocol.FTP, host, 21, "carol", FtpMode.PASSIVE, "UTF-8"),
        "secret", ""
    )

    private fun webDavServer(host: String) = WebDavServer(
        14L, null, WebDavAuthority(WebDavProtocol.DAVS, host, 443, "dave"),
        WebDavPassword("secret"), ""
    )

    private fun smbServer(host: String) =
        SmbServer(11L, null, SmbAuthority(host, SmbAuthority.DEFAULT_PORT, "alice", null), "secret", "")

    private fun sftpServer(host: String) = SftpServer(
        12L, null, SftpAuthority(host, SftpAuthority.DEFAULT_PORT, "bob"), SftpPassword("secret"), ""
    )

    private fun nfsServer(host: String) =
        NfsServer(15L, null, NfsAuthority(host, 2049, "/export", 1000, 100), "")

    private inline fun <reified A : Activity, reified Args : me.zhanghai.android.files.util.ParcelableArgs>
        launch(args: Args): Activity = launchEditServer<A, Args>(args).get()

    private fun launchFtp(): Activity = launch<EditFtpServerActivity, _>(EditFtpServerFragment.Args())

    private fun <VM : BaseEditServerViewModel<*>> viewModel(activity: Activity, type: Class<VM>): VM {
        val fragment = (activity as FragmentActivity).supportFragmentManager.fragments.single()
        return ViewModelProvider(fragment)[type]
    }

    /** Sets the connect state the way the view model does, which only the view model can. */
    private fun <VM : BaseEditServerViewModel<*>> setConnectState(
        activity: Activity,
        type: Class<VM>,
        state: ActionState<out Storage, Unit>
    ) {
        val field = BaseEditServerViewModel::class.java.getDeclaredField("_connectState")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        (field.get(viewModel(activity, type)) as MutableStateFlow<ActionState<out Storage, Unit>>)
            .value = state
        idleMainLooper()
    }

    private fun isEnabled(activity: Activity, id: Int) = activity.findViewById<View>(id).isEnabled

    private fun visibility(activity: Activity, id: Int) = activity.findViewById<View>(id).visibility

    @Test
    fun runningShowsTheProgressHidesTheFieldsAndLocksTheButtons() {
        val activity = launchFtp()

        setConnectState(
            activity, EditFtpServerViewModel::class.java, ActionState.Running(ftpServer("ftp.example.test"))
        )

        assertEquals(View.VISIBLE, visibility(activity, R.id.progress))
        assertEquals(View.INVISIBLE, visibility(activity, R.id.scrollView))
        assertFalse(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertFalse(isEnabled(activity, R.id.removeOrAddButton))
    }

    @Test
    fun readyAfterRunningReversesIt() {
        val activity = launchFtp()
        setConnectState(
            activity, EditFtpServerViewModel::class.java, ActionState.Running(ftpServer("ftp.example.test"))
        )

        setConnectState(activity, EditFtpServerViewModel::class.java, ActionState.Ready())

        assertEquals(View.INVISIBLE, visibility(activity, R.id.progress))
        assertEquals(View.VISIBLE, visibility(activity, R.id.scrollView))
        assertTrue(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertTrue(isEnabled(activity, R.id.removeOrAddButton))
    }

    @Test
    fun successStoresTheServerAndFinishesWithResultOk() {
        val activity = launchFtp()

        setConnectState(
            activity, EditFtpServerViewModel::class.java,
            ActionState.Success(ftpServer("ftp.example.test"), Unit)
        )

        val servers = storedStorages().filterIsInstance<FtpServer>()
        assertEquals(1, servers.size)
        assertEquals("ftp.example.test", servers[0].authority.host)
        assertEquals(Activity.RESULT_OK, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun successOnTheSftpScreenStoresTheServerAndFinishesWithoutAResult() {
        val activity = launch<EditSftpServerActivity, _>(EditSftpServerFragment.Args())

        setConnectState(
            activity, EditSftpServerViewModel::class.java,
            ActionState.Success(sftpServer("sftp.example.test"), Unit)
        )

        assertEquals("sftp.example.test", storedStorages().filterIsInstance<SftpServer>().single().authority.host)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun successOnTheNfsScreenStoresTheServerAndFinishesWithoutAResult() {
        val activity = launch<EditNfsServerActivity, _>(EditNfsServerFragment.Args())

        setConnectState(
            activity, EditNfsServerViewModel::class.java,
            ActionState.Success(nfsServer("nfs.example.test"), Unit)
        )

        assertEquals("nfs.example.test", storedStorages().filterIsInstance<NfsServer>().single().authority.host)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun errorLeavesTheScreenOperableAndOpenAndStoresNothing() {
        val activity = launchFtp()
        val server = ftpServer("ftp.example.test")
        setConnectState(activity, EditFtpServerViewModel::class.java, ActionState.Running(server))

        setConnectState(
            activity, EditFtpServerViewModel::class.java, ActionState.Error(server, connectionRefused)
        )

        assertTrue(
            viewModel(activity, EditFtpServerViewModel::class.java).connectState.value
                is ActionState.Ready
        )
        assertEquals(View.VISIBLE, visibility(activity, R.id.scrollView))
        assertTrue(isEnabled(activity, R.id.saveOrConnectAndAddButton))
        assertTrue(isEnabled(activity, R.id.removeOrAddButton))
        assertFalse(activity.isFinishing)
        assertTrue(storedStorages().isEmpty())
    }

    private fun <VM : BaseEditServerViewModel<*>> assertErrorIsLoggedUnderAndToasted(
        tag: String,
        activity: Activity,
        type: Class<VM>,
        server: Storage
    ) {
        setConnectState(activity, type, ActionState.Error(server, connectionRefused))

        val logs = ShadowLog.getLogsForTag(tag)
        assertEquals(logs.toString(), 1, logs.size)
        assertEquals(Log.WARN, logs[0].type)
        assertEquals("Failure in onConnectStateChanged", logs[0].msg)
        assertEquals(connectionRefused.toString(), ShadowToast.getTextOfLatestToast())
    }

    @Test
    fun anFtpErrorIsLoggedUnderItsTagAndToasted() {
        assertErrorIsLoggedUnderAndToasted(
            "EditFtpServerFragment", launchFtp(), EditFtpServerViewModel::class.java,
            ftpServer("ftp.example.test")
        )
    }

    @Test
    fun aWebDavErrorIsLoggedUnderItsTagWithTheTypoOfTheOriginalAndToasted() {
        assertErrorIsLoggedUnderAndToasted(
            "EditWebDavServerFragmen",
            launch<EditWebDavServerActivity, _>(EditWebDavServerFragment.Args()),
            EditWebDavServerViewModel::class.java, webDavServer("dav.example.test")
        )
    }

    @Test
    fun anSmbErrorIsLoggedUnderItsTagAndToasted() {
        assertErrorIsLoggedUnderAndToasted(
            "EditSmbServerFragment",
            launch<EditSmbServerActivity, _>(EditSmbServerFragment.Args()),
            EditSmbServerViewModel::class.java, smbServer("smb.example.test")
        )
    }

    @Test
    fun anSftpErrorIsLoggedUnderItsTagAndToasted() {
        assertErrorIsLoggedUnderAndToasted(
            "EditSftpServerFragment",
            launch<EditSftpServerActivity, _>(EditSftpServerFragment.Args()),
            EditSftpServerViewModel::class.java, sftpServer("sftp.example.test")
        )
    }

    private fun failNfsConnect(throwable: Throwable): Activity {
        val activity = launch<EditNfsServerActivity, _>(EditNfsServerFragment.Args())
        setConnectState(
            activity, EditNfsServerViewModel::class.java,
            ActionState.Error(nfsServer("nfs.example.test"), throwable)
        )
        return activity
    }

    private fun errorOf(activity: Activity, id: Int) =
        activity.findViewById<TextInputLayout>(id).error?.toString()

    @Test
    fun anNfsExportErrorIsShownAtTheExportFieldAndLoggedWithoutAToast() {
        val activity = failNfsConnect(ClientException(0, "MNT3ERR_NOENT"))

        assertEquals(
            activity.getString(R.string.nfs_error_export_not_found), errorOf(activity, R.id.exportLayout)
        )
        assertNull(errorOf(activity, R.id.hostLayout))
        val logs = ShadowLog.getLogsForTag("EditNfsServerFragment")
        assertEquals(logs.toString(), 1, logs.size)
        assertEquals(Log.WARN, logs[0].type)
        assertEquals("Connecting to the NFS server failed", logs[0].msg)
        assertNull(ShadowToast.getLatestToast())
        assertFalse(activity.isFinishing)
    }

    @Test
    fun anNfsErrorWithoutAnExportProblemIsShownAtTheHostField() {
        val activity = failNfsConnect(connectionRefused)

        assertEquals(connectionRefused.toString(), errorOf(activity, R.id.hostLayout))
        assertNull(errorOf(activity, R.id.exportLayout))
        assertEquals(1, ShadowLog.getLogsForTag("EditNfsServerFragment").size)
        assertNull(ShadowToast.getLatestToast())
    }
}
