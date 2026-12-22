/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.setResult
import me.zhanghai.android.files.util.showToast

/**
 * The shared frame of the edit screens of a server: toolbar and title, the save / connect and add /
 * remove / add / cancel buttons, and the connect state handling.
 *
 * A subclass supplies its bindings to the views of the frame, builds and fills its own fields, and
 * validates them in [getServerOrSetError]. The behaviour in which the screens differ is kept in the
 * hooks [reportsResult], [beforeSave] and [onConnectError].
 *
 * A subclass that overrides [onCreate] must call `super.onCreate(savedInstanceState)`, and one that
 * overrides [onViewCreated] must call `super.onViewCreated(view, savedInstanceState)` after its
 * binding is set.
 */
abstract class BaseEditServerFragment<S : Storage> : Fragment() {
    protected abstract val viewModel: BaseEditServerViewModel<S>

    /** The server being edited, or `null` if a server is being added. */
    protected abstract val existingServer: S?

    protected abstract val toolbar: Toolbar
    protected abstract val progress: View
    protected abstract val scrollView: View
    protected abstract val saveOrConnectAndAddButton: Button
    protected abstract val removeOrAddButton: Button
    protected abstract val cancelButton: Button

    @get:StringRes
    protected abstract val titleEditRes: Int

    @get:StringRes
    protected abstract val titleAddRes: Int

    @get:StringRes
    protected abstract val connectAndAddRes: Int

    @get:StringRes
    protected abstract val addRes: Int

    /** The tag under which a failure to connect is logged by the default [onConnectError]. */
    protected abstract val failureLogTag: String

    /** Whether saving, connecting and adding, and removing set [Activity.RESULT_OK]. */
    protected open val reportsResult: Boolean = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        lifecycleScope.launchWhenStarted {
            launch { viewModel.connectState.collect { onConnectStateChanged(it) } }
        }
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(toolbar)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
            activity.setTitle(if (existingServer != null) titleEditRes else titleAddRes)
        }

        saveOrConnectAndAddButton.setText(
            if (existingServer != null) R.string.save else connectAndAddRes
        )
        saveOrConnectAndAddButton.setOnClickListener {
            if (existingServer != null) {
                saveOrAdd()
            } else {
                connectAndAdd()
            }
        }
        cancelButton.setOnClickListener { finish() }
        removeOrAddButton.setText(if (existingServer != null) R.string.remove else addRes)
        removeOrAddButton.setOnClickListener {
            if (existingServer != null) {
                remove()
            } else {
                saveOrAdd()
            }
        }
    }

    /** Reads and validates the fields, or sets the errors on them and returns `null`. */
    protected abstract fun getServerOrSetError(): S?

    /** Called with the server to be stored by [saveOrAdd], but not when connecting. */
    protected open fun beforeSave(server: S) {}

    /** Called when connecting failed; the state is reset afterwards. */
    protected open fun onConnectError(throwable: Throwable) {
        throwable.logFailure(failureLogTag, "Failure in onConnectStateChanged")
        showToast(throwable.toString())
    }

    private fun saveOrAdd() {
        val server = getServerOrSetError() ?: return
        beforeSave(server)
        Storages.addOrReplace(server)
        finishWithResult()
    }

    private fun connectAndAdd() {
        if (!viewModel.connectState.value.isReady) {
            return
        }
        val server = getServerOrSetError() ?: return
        viewModel.connect(server)
    }

    private fun onConnectStateChanged(state: ActionState<S, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> {
                val isConnecting = state is ActionState.Running
                progress.fadeToVisibilityUnsafe(isConnecting)
                scrollView.fadeToVisibilityUnsafe(!isConnecting)
                saveOrConnectAndAddButton.isEnabled = !isConnecting
                removeOrAddButton.isEnabled = !isConnecting
            }
            is ActionState.Success -> {
                Storages.addOrReplace(state.argument)
                finishWithResult()
            }
            is ActionState.Error -> {
                onConnectError(state.throwable)
                viewModel.finishConnecting()
            }
        }
    }

    private fun remove() {
        Storages.remove(existingServer!!)
        finishWithResult()
    }

    private fun finishWithResult() {
        if (reportsResult) {
            setResult(Activity.RESULT_OK)
        }
        finish()
    }
}
