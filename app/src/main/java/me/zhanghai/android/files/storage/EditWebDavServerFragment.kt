/*
 * Copyright (c) 2024 Hai Zhang <dreaming.in.code.zh@gmail.com>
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
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.EditWebdavServerFragmentBinding
import me.zhanghai.android.files.provider.webdav.client.AccessTokenAuthentication
import me.zhanghai.android.files.provider.webdav.client.Authority
import me.zhanghai.android.files.provider.webdav.client.NoneAuthentication
import me.zhanghai.android.files.provider.webdav.client.PasswordAuthentication
import me.zhanghai.android.files.provider.webdav.client.Protocol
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

class EditWebDavServerFragment : BaseEditServerFragment<WebDavServer>() {
    private val args by args<Args>()

    override val viewModel by viewModels { { EditWebDavServerViewModel() } }

    private lateinit var binding: EditWebdavServerFragmentBinding

    override val existingServer: WebDavServer?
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
    override val titleEditRes: Int = R.string.storage_edit_webdav_server_title_edit
    override val titleAddRes: Int = R.string.storage_edit_webdav_server_title_add
    override val connectAndAddRes: Int = R.string.storage_edit_webdav_server_connect_and_add
    override val addRes: Int = R.string.storage_edit_webdav_server_add
    override val failureLogTag: String = "EditWebDavServerFragmen"

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        EditWebdavServerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        binding.hostEdit.hideTextInputLayoutErrorOnTextChange(binding.hostLayout)
        binding.hostEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.portEdit.hideTextInputLayoutErrorOnTextChange(binding.portLayout)
        binding.portEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.pathEdit.doAfterTextChanged { updateNamePlaceholder() }
        binding.protocolEdit.setAdapter(
            UnfilteredArrayAdapter(
                binding.protocolEdit.context, R.layout.dropdown_item,
                objects = getTextArray(R.array.storage_edit_webdav_server_protocol_entries)
            )
        )
        protocol = Protocol.DAVS
        binding.protocolEdit.doAfterTextChanged {
            updateNamePlaceholder()
            updatePortPlaceholder()
        }
        binding.authenticationTypeEdit.setAdapter(
            UnfilteredArrayAdapter(
                binding.authenticationTypeEdit.context, R.layout.dropdown_item,
                objects =
                    getTextArray(R.array.storage_edit_webdav_server_authentication_type_entries)
            )
        )
        authenticationType = AuthenticationType.PASSWORD
        binding.authenticationTypeEdit.doAfterTextChanged {
            onAuthenticationTypeChanged(authenticationType)
            updateNamePlaceholder()
        }
        binding.usernameEdit.hideTextInputLayoutErrorOnTextChange(binding.usernameLayout)
        binding.usernameEdit.doAfterTextChanged { updateNamePlaceholder() }

        if (savedInstanceState == null) {
            val server = args.server
            if (server != null) {
                val authority = server.authority
                binding.hostEdit.setText(authority.host)
                protocol = authority.protocol
                if (authority.port != protocol.defaultPort) {
                    binding.portEdit.setText(authority.port.toString())
                }
                when (val authentication = server.authentication) {
                    is PasswordAuthentication -> {
                        authenticationType = AuthenticationType.PASSWORD
                        binding.usernameEdit.setText(authority.username)
                        binding.passwordEdit.setText(authentication.password)
                    }
                    is AccessTokenAuthentication -> {
                        authenticationType = AuthenticationType.ACCESS_TOKEN
                        binding.accessTokenEdit.setText(authentication.accessToken)
                    }
                    is NoneAuthentication -> authenticationType = AuthenticationType.NONE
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
            ?: protocol.defaultPort
        val path = binding.pathEdit.text.toString().trim()
        val username = if (authenticationType == AuthenticationType.PASSWORD) {
            binding.usernameEdit.text.toString()
        } else {
            ""
        }
        binding.nameLayout.placeholderText = if (host != null) {
            val authority = Authority(protocol, host, port, username)
            if (path.isNotEmpty()) "$authority/$path" else authority.toString()
        } else {
            getString(R.string.storage_edit_webdav_server_name_placeholder)
        }
    }

    private fun updatePortPlaceholder() {
        binding.portLayout.placeholderText = protocol.defaultPort.toString()
    }

    private var protocol: Protocol
        get() {
            return Protocol.entries[binding.protocolEdit.selectedIndex]
        }
        set(value) {
            binding.protocolEdit.selectIndex(value.ordinal)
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
        binding.accessTokenLayout.isVisible = authenticationType == AuthenticationType.ACCESS_TOKEN
    }

    override fun getServerOrSetError(): WebDavServer? {
        var errorEdit: TextInputEditText? = null
        val host = binding.hostEdit.text.toString().takeIfNotEmpty()
            ?.let { URI::class.canonicalizeHost(it) }
        if (host == null) {
            binding.hostLayout.error = getString(R.string.storage_edit_webdav_server_host_error_empty)
            if (errorEdit == null) {
                errorEdit = binding.hostEdit
            }
        } else if (!URI::class.isValidHost(host)) {
            binding.hostLayout.error =
                getString(R.string.storage_edit_webdav_server_host_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.hostEdit
            }
        }
        val port = binding.portEdit.text.toString().takeIfNotEmpty()
            .let { if (it != null) it.toIntOrNull() else protocol.defaultPort }
        if (port == null) {
            binding.portLayout.error =
                getString(R.string.storage_edit_webdav_server_port_error_invalid)
            if (errorEdit == null) {
                errorEdit = binding.portEdit
            }
        }
        val path = binding.pathEdit.text.toString().trim()
        val name = binding.nameEdit.text.toString().takeIfNotEmpty()
        val (username, authentication) = when (authenticationType) {
            AuthenticationType.PASSWORD -> {
                val username = binding.usernameEdit.text.toString().takeIfNotEmpty()
                if (username == null) {
                    binding.usernameLayout.error =
                        getString(R.string.storage_edit_webdav_server_username_error_empty)
                    if (errorEdit == null) {
                        errorEdit = binding.usernameEdit
                    }
                }
                val password = binding.passwordEdit.text.toString()
                username to PasswordAuthentication(password)
            }
            AuthenticationType.ACCESS_TOKEN -> {
                val accessToken = binding.accessTokenEdit.text.toString().takeIfNotEmpty()
                if (accessToken == null) {
                    binding.accessTokenLayout.error =
                        getString(R.string.storage_edit_webdav_server_access_token_error_empty)
                    if (errorEdit == null) {
                        errorEdit = binding.accessTokenEdit
                    }
                }
                "" to accessToken?.let { AccessTokenAuthentication(it) }
            }
            AuthenticationType.NONE -> "" to NoneAuthentication
        }
        if (errorEdit != null) {
            errorEdit.requestFocus()
            return null
        }
        val authority = Authority(protocol, host!!, port!!, username!!)
        return WebDavServer(args.server?.id, name, authority, authentication!!, path)
    }

    @Parcelize
    class Args(
        val server: WebDavServer? = null,
        val host: String? = null
    ) : ParcelableArgs

    private enum class AuthenticationType {
        PASSWORD,
        ACCESS_TOKEN,
        NONE
    }
}
