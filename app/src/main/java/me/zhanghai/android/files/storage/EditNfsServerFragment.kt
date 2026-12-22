/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.appcompat.widget.Toolbar
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditNfsServerFragmentBinding
import me.zhanghai.android.files.provider.nfs.client.Authority
import me.zhanghai.android.files.provider.nfs.client.NfsErrorKind
import me.zhanghai.android.files.provider.nfs.client.nfsErrorKindOf
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.hideTextInputLayoutErrorOnTextChange
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.toUserMessage
import me.zhanghai.android.files.util.viewModels
import java.net.URI
import me.zhanghai.android.files.util.LogRedaction

class EditNfsServerFragment : BaseEditServerFragment<NfsServer>() {
    companion object {
        private const val TAG = "EditNfsServerFragment"
    }

    private val args by args<Args>()

    override val viewModel by viewModels { { EditNfsServerViewModel() } }

    private lateinit var binding: EditNfsServerFragmentBinding

    override val existingServer: NfsServer?
        get() = args.server
    override val toolbar: Toolbar
        get() = binding.toolbar
    override val progress: View
        get() = binding.progress
    override val scrollView: View
        get() = binding.scrollView
    override val saveOrConnectAndAddButton: Button
        get() = binding.saveOrConnectAndAddButton
    override val removeOrAddButton: Button
        get() = binding.removeOrAddButton
    override val cancelButton: Button
        get() = binding.cancelButton
    override val titleEditRes: Int = R.string.storage_edit_nfs_server_title_edit
    override val titleAddRes: Int = R.string.storage_edit_nfs_server_title_add
    override val connectAndAddRes: Int = R.string.storage_edit_nfs_server_connect_and_add
    override val addRes: Int = R.string.storage_edit_nfs_server_add
    override val failureLogTag: String = TAG
    override val reportsResult: Boolean = false

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditNfsServerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.hostEdit.hideTextInputLayoutErrorOnTextChange(binding.hostLayout)
        binding.hostEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.portEdit.hideTextInputLayoutErrorOnTextChange(binding.portLayout)
        binding.portEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.exportEdit.hideTextInputLayoutErrorOnTextChange(binding.exportLayout)
        binding.exportEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.pathEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.uidEdit.hideTextInputLayoutErrorOnTextChange(binding.uidLayout)
        binding.gidEdit.hideTextInputLayoutErrorOnTextChange(binding.gidLayout)

        if (savedInstanceState == null) {
            val server = args.server
            if (server != null) {
                val authority = server.authority
                binding.hostEdit.setText(authority.host)
                if (authority.nfsPort != Authority.PORTMAPPER) {
                    binding.portEdit.setText(authority.nfsPort.toString())
                }
                binding.exportEdit.setText(authority.export)
                binding.pathEdit.setText(server.relativePath)
                if (authority.uid != Authority.DEFAULT_UID) {
                    binding.uidEdit.setText(authority.uid.toString())
                }
                if (authority.gid != Authority.DEFAULT_GID) {
                    binding.gidEdit.setText(authority.gid.toString())
                }
                binding.nameEdit.setText(server.customName)
            }
        }
    }

    private fun updateNamePlaceholder() {
        val host = binding.hostEdit.text.toString().takeIfNotEmpty()
        val port = binding.portEdit.text.toString().takeIfNotEmpty()?.toIntOrNull()
            ?: Authority.PORTMAPPER
        val export = binding.exportEdit.text.toString().trim().takeIfNotEmpty()
        val path = binding.pathEdit.text.toString().trim().trimStart('/')
        binding.nameLayout.placeholderText = if (host != null && export != null) {
            val authority = Authority(host, port, Authority.normalizeExport(export), 0, 0)
            if (path.isNotEmpty()) "$authority/$path" else authority.toString()
        } else {
            getString(R.string.storage_edit_nfs_server_name_placeholder)
        }
    }

    override fun onConnectError(throwable: Throwable) {
        Log.w(TAG, "Connecting to the NFS server failed", LogRedaction.copyForLog(throwable))
        showConnectError(throwable)
    }

    /**
     * Keeps the error at the field it is about until that field is edited. A toast was gone
     * after three seconds, often before a slow attempt even ended.
     */
    private fun showConnectError(throwable: Throwable) {
        val kind = nfsErrorKindOf(throwable)
        val message = kind?.userMessage() ?: throwable.toUserMessage()
        val (layout, edit) = when (nfsConnectErrorField(kind)) {
            NfsConnectErrorField.EXPORT -> binding.exportLayout to binding.exportEdit
            NfsConnectErrorField.HOST -> binding.hostLayout to binding.hostEdit
        }
        layout.error = message
        edit.requestFocus()
    }

    override fun getServerOrSetError(): NfsServer? {
        var errorEdit: TextInputEditText? = null
        val host = binding.hostEdit.text.toString().takeIfNotEmpty()
            ?.let { URI::class.canonicalizeHost(it) }
        if (host == null) {
            binding.hostLayout.error = getString(R.string.storage_edit_nfs_server_host_error_empty)
            errorEdit = binding.hostEdit
        } else if (!URI::class.isValidHost(host)) {
            binding.hostLayout.error =
                getString(R.string.storage_edit_nfs_server_host_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.hostEdit
            }
        }
        val portText = binding.portEdit.text.toString().takeIfNotEmpty()
        val port = if (portText == null) {
            Authority.PORTMAPPER
        } else {
            portText.toIntOrNull()?.takeIf { it in 1..65535 }
        }
        if (port == null) {
            binding.portLayout.error = getString(R.string.storage_edit_nfs_server_port_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.portEdit
            }
        }
        val exportText = binding.exportEdit.text.toString().trim()
        val export = if (exportText.isEmpty()) {
            null
        } else {
            Authority.normalizeExport(exportText)
        }
        if (export == null) {
            binding.exportLayout.error =
                getString(R.string.storage_edit_nfs_server_export_error_empty)
            if (errorEdit == null) {
                errorEdit = binding.exportEdit
            }
        }
        val path = binding.pathEdit.text.toString().trim().trimStart('/')
        val uid = parseId(binding.uidEdit.text.toString(), Authority.DEFAULT_UID)
        if (uid == null) {
            binding.uidLayout.error = getString(R.string.storage_edit_nfs_server_uid_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.uidEdit
            }
        }
        val gid = parseId(binding.gidEdit.text.toString(), Authority.DEFAULT_GID)
        if (gid == null) {
            binding.gidLayout.error = getString(R.string.storage_edit_nfs_server_gid_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.gidEdit
            }
        }
        val name = binding.nameEdit.text.toString().takeIfNotEmpty()
        if (errorEdit != null) {
            errorEdit.requestFocus()
            return null
        }
        val authority = Authority(host!!, port!!, export!!, uid!!, gid!!)
        return NfsServer(args.server?.id, name, authority, path)
    }

    private fun parseId(text: String, defaultValue: Int): Int? {
        val value = text.takeIfNotEmpty() ?: return defaultValue
        return value.toIntOrNull()?.takeIf { it >= 0 }
    }

    @Parcelize
    class Args(val server: NfsServer? = null) : ParcelableArgs
}

internal enum class NfsConnectErrorField { HOST, EXPORT }

/** Export and permission problems belong to the export field, everything else to the host. */
internal fun nfsConnectErrorField(kind: NfsErrorKind?): NfsConnectErrorField =
    if (kind != null && (kind.isExportProblem || kind == NfsErrorKind.ACCESS_DENIED)) {
        NfsConnectErrorField.EXPORT
    } else {
        NfsConnectErrorField.HOST
    }
