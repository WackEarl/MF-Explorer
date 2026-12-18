/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.os.Looper
import kotlinx.coroutines.Dispatchers
import me.zhanghai.android.files.util.ActionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BaseEditServerViewModelTest {
    private class FakeEditServerViewModel(
        private val shouldFail: Boolean = false
    ) : BaseEditServerViewModel<FileSystemRoot>(Dispatchers.Unconfined) {
        val events = mutableListOf<String>()

        override fun onBeforeConnect(server: FileSystemRoot) {
            events += "before"
        }

        override fun addTransientServer(server: FileSystemRoot) {
            events += "add"
        }

        override fun probeServer(server: FileSystemRoot) {
            events += "probe"
            if (shouldFail) {
                throw IOException("connection refused")
            }
        }

        override fun removeTransientServer(server: FileSystemRoot) {
            events += "remove"
        }
    }

    @Test
    fun connectSuccessTransitionsToSuccessAndCleansUpTransientServer() {
        val viewModel = FakeEditServerViewModel(shouldFail = false)
        val server = FileSystemRoot("Test", true)
        assertTrue(viewModel.connectState.value is ActionState.Ready)

        viewModel.connect(server)
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue(viewModel.connectState.value is ActionState.Success)
        assertEquals(listOf("before", "add", "probe", "remove"), viewModel.events)

        viewModel.finishConnecting()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.connectState.value is ActionState.Ready)
    }

    @Test
    fun connectFailureTransitionsToErrorAndStillRemovesTransientServer() {
        val viewModel = FakeEditServerViewModel(shouldFail = true)
        val server = FileSystemRoot("Test", true)

        viewModel.connect(server)
        shadowOf(Looper.getMainLooper()).idle()

        val state = viewModel.connectState.value
        assertTrue(state is ActionState.Error)
        assertEquals("connection refused", (state as ActionState.Error).throwable.message)
        assertEquals(listOf("before", "add", "probe", "remove"), viewModel.events)

        viewModel.finishConnecting()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(viewModel.connectState.value is ActionState.Ready)
    }
}
