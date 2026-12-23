/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.appcompat.widget.Toolbar
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.textfield.TextInputEditText
import com.hierynomus.smbj.auth.AuthenticationContext
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditSmbServerFragmentBinding
import me.zhanghai.android.files.provider.smb.client.Authority
import me.zhanghai.android.files.ui.UnfilteredArrayAdapter
import me.zhanghai.android.files.ui.selectIndex
import me.zhanghai.android.files.ui.selectedIndex
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.getTextArray
import me.zhanghai.android.files.util.hideTextInputLayoutErrorOnTextChange
import me.zhanghai.android.files.util.takeIfNotEmpty
import me.zhanghai.android.files.util.viewModels
import java.net.URI

class EditSmbServerFragment : BaseEditServerFragment<SmbServer>() {
    private val args by args<Args>()

    override val viewModel by viewModels { { EditSmbServerViewModel() } }

    private lateinit var binding: EditSmbServerFragmentBinding

    override val existingServer: SmbServer?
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
    override val titleEditRes: Int = R.string.storage_edit_smb_server_title_edit
    override val titleAddRes: Int = R.string.storage_edit_smb_server_title_add
    override val connectAndAddRes: Int = R.string.storage_edit_smb_server_connect_and_add
    override val addRes: Int = R.string.storage_edit_smb_server_add
    override val failureLogTag: String = "EditSmbServerFragment"

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditSmbServerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.hostEdit.hideTextInputLayoutErrorOnTextChange(binding.hostLayout)
        binding.hostEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.portEdit.hideTextInputLayoutErrorOnTextChange(binding.portLayout)
        binding.portEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.pathEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.authenticationTypeEdit.setAdapter(
            UnfilteredArrayAdapter(
                binding.authenticationTypeEdit.context, R.layout.dropdown_item,
                objects = getTextArray(R.array.storage_edit_smb_server_authentication_type_entries)
            )
        )
        authenticationType = AuthenticationType.PASSWORD
        binding.authenticationTypeEdit.doAfterTextChanged {
            onAuthenticationTypeChanged(authenticationType)
            updateNamePlaceholder()
        }
        binding.usernameEdit.hideTextInputLayoutErrorOnTextChange(binding.usernameLayout)
        binding.usernameEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.domainEdit.doAfterTextChanged { updateNamePlaceholder() }

        if (savedInstanceState == null) {
            val server = args.server
            if (server != null) {
                val authority = server.authority
                binding.hostEdit.setText(authority.host)
                if (authority.port != Authority.DEFAULT_PORT) {
                    binding.portEdit.setText(authority.port.toString())
                }
                when {
                    AuthenticationContext.guest().let {
                        authority.username == it.username && authority.domain == it.domain
                                && server.password == it.password.concatToString()
                    } -> authenticationType = AuthenticationType.GUEST
                    AuthenticationContext.anonymous().let {
                        authority.username == it.username && authority.domain == it.domain
                                && server.password == it.password.concatToString()
                    } -> authenticationType = AuthenticationType.ANONYMOUS
                    else -> {
                        authenticationType = AuthenticationType.PASSWORD
                        binding.usernameEdit.setText(authority.username)
                        binding.domainEdit.setText(authority.domain)
                        binding.passwordEdit.setText(server.password)
                    }
                }
                binding.pathEdit.setText(server.relativePath)
                binding.nameEdit.setText(server.customName)
            } else {
                val host = args.host
                if (host != null) {
                    binding.hostEdit.setText(host)
                }
            }
        }
    }

    private fun updateNamePlaceholder() {
        val host = binding.hostEdit.text.toString().takeIfNotEmpty()
        val port = binding.portEdit.text.toString().takeIfNotEmpty()?.toIntOrNull()
            ?: Authority.DEFAULT_PORT
        val path = binding.pathEdit.text.toString().trim()
        val username: String
        val domain: String?
        when (authenticationType) {
            AuthenticationType.PASSWORD -> {
                username = binding.usernameEdit.text.toString()
                domain = binding.domainEdit.text.toString().takeIfNotEmpty()
            }
            AuthenticationType.GUEST -> {
                AuthenticationContext.guest().let {
                    username = it.username
                    domain = it.domain
                }
            }
            AuthenticationType.ANONYMOUS -> {
                AuthenticationContext.anonymous().let {
                    username = it.username
                    domain = it.domain
                }
            }
        }
        binding.nameLayout.placeholderText = if (host != null) {
            val authority = Authority(host, port, username, domain)
            if (path.isNotEmpty()) "$authority/$path" else authority.toString()
        } else {
            getString(R.string.storage_edit_smb_server_name_placeholder)
        }
    }

    private var authenticationType: AuthenticationType
        get() {
            return AuthenticationType.entries[binding.authenticationTypeEdit.selectedIndex]
        }
        set(value) {
            binding.authenticationTypeEdit.selectIndex(value.ordinal)
            onAuthenticationTypeChanged(value)
        }

    private fun onAuthenticationTypeChanged(authenticationType: AuthenticationType) {
        binding.passwordAuthenticationLayout.isVisible =
            authenticationType == AuthenticationType.PASSWORD
    }

    override fun getServerOrSetError(): SmbServer? {
        var errorEdit: TextInputEditText? = null
        val host = binding.hostEdit.text.toString().takeIfNotEmpty()
            ?.let { URI::class.canonicalizeHost(it) }
        if (host == null) {
            binding.hostLayout.error = getString(R.string.storage_edit_smb_server_host_error_empty)
            if (errorEdit == null) {
                errorEdit = binding.hostEdit
            }
        } else if (!URI::class.isValidHost(host)) {
            binding.hostLayout.error =
                getString(R.string.storage_edit_smb_server_host_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.hostEdit
            }
        }
        val port = binding.portEdit.text.toString().takeIfNotEmpty()
            .let { if (it != null) it.toIntOrNull() else Authority.DEFAULT_PORT }
        if (port == null) {
            binding.portLayout.error =
                getString(R.string.storage_edit_smb_server_port_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.portEdit
            }
        }
        val path = binding.pathEdit.text.toString().trim()
        val name = binding.nameEdit.text.toString().takeIfNotEmpty()
        val username: String?
        val domain: String?
        val password: String
        when (authenticationType) {
            AuthenticationType.PASSWORD -> {
                username = binding.usernameEdit.text.toString().takeIfNotEmpty()
                if (username == null) {
                    binding.usernameLayout.error =
                        getString(R.string.storage_edit_smb_server_username_error_empty)
                    if (errorEdit == null) {
                        errorEdit = binding.usernameEdit
                    }
                }
                domain = binding.domainEdit.text.toString().takeIfNotEmpty()
                password = binding.passwordEdit.text.toString()
            }
            AuthenticationType.GUEST -> {
                AuthenticationContext.guest().let {
                    username = it.username
                    domain = it.domain
                    password = it.password.concatToString()
                }
            }
            AuthenticationType.ANONYMOUS -> {
                AuthenticationContext.anonymous().let {
                    username = it.username
                    domain = it.domain
                    password = it.password.concatToString()
                }
            }
        }
        if (errorEdit != null) {
            errorEdit.requestFocus()
            return null
        }
        val authority = Authority(host!!, port!!, username!!, domain)
        return SmbServer(args.server?.id, name, authority, password, path)
    }

    @Parcelize
    class Args(
        val server: SmbServer? = null,
        val host: String? = null
    ) : ParcelableArgs

    private enum class AuthenticationType {
        PASSWORD,
        GUEST,
        ANONYMOUS
    }
}
