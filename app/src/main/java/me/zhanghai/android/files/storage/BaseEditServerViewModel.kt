/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady

abstract class BaseEditServerViewModel<T : Storage>(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val _connectState = MutableStateFlow<ActionState<T, Unit>>(ActionState.Ready())
    val connectState: StateFlow<ActionState<T, Unit>> = _connectState.asStateFlow()

    protected open fun onBeforeConnect(server: T) {}

    protected open fun addTransientServer(server: T) {}

    protected open fun removeTransientServer(server: T) {}

    protected open fun probeServer(server: T) {
        val path = checkNotNull(server.path)
        path.fileSystem.use {
            path.newDirectoryStream().toList()
        }
    }

    fun connect(server: T) {
        viewModelScope.launch {
            check(_connectState.value.isReady)
            _connectState.value = ActionState.Running(server)
            _connectState.value = try {
                runInterruptible(ioDispatcher) {
                    onBeforeConnect(server)
                    addTransientServer(server)
                    try {
                        probeServer(server)
                    } finally {
                        removeTransientServer(server)
                    }
                }
                ActionState.Success(server, Unit)
            } catch (e: Exception) {
                ActionState.Error(server, e)
            }
        }
    }

    fun finishConnecting() {
        viewModelScope.launch {
            check(_connectState.value.isFinished)
            _connectState.value = ActionState.Ready()
        }
    }
}
