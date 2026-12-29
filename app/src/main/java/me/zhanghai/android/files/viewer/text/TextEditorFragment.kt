/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Intent
import android.os.Bundle
import android.text.InputFilter
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.SubMenu
import android.view.View
import android.view.ViewGroup
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.children
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import java8.nio.file.Path
import kotlinx.coroutines.launch
import kotlinx.parcelize.Parcelize
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TextEditorFragmentBinding
import me.zhanghai.android.files.ui.ThemedFastScroller
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.addOnBackPressedCallback
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.viewModels
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.UUID
import me.zhanghai.android.files.util.logFailure

class TextEditorFragment : Fragment(), ConfirmReloadDialogFragment.Listener,
    ConfirmCloseDialogFragment.Listener {
    private val args by args<Args>()
    private lateinit var argsFile: Path

    private lateinit var binding: TextEditorFragmentBinding

    private lateinit var menuBinding: MenuBinding

    private val viewModel by viewModels { { TextEditorViewModel(argsFile) } }

    private lateinit var onBackPressedCallback: OnBackPressedCallback

    private var isSettingText = false

    // Rejects every edit, while text can still be selected and copied.
    private val readOnlyFilter = InputFilter { _, _, _, dest, dstart, dend ->
        dest.subSequence(dstart, dend)
    }

    private val draftStore by lazy { TextEditorDraftStore(requireContext()) }
    private lateinit var draftId: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setHasOptionsMenu(true)

        draftId = savedInstanceState?.getString(STATE_DRAFT_ID) ?: UUID.randomUUID().toString()

        lifecycleScope.launchWhenStarted {
            onBackPressedCallback = object : OnBackPressedCallback(false) {
                override fun handleOnBackPressed() {
                    ConfirmCloseDialogFragment.show(this@TextEditorFragment)
                }
            }
            launch {
                viewModel.isTextChanged.collect {
                    onBackPressedCallback.isEnabled = viewModel.isTextChanged.value
                }
            }
            addOnBackPressedCallback(onBackPressedCallback)

            launch { viewModel.encoding.collect { onEncodingChanged(it) } }
            launch { viewModel.textState.collect { onTextStateChanged(it) } }
            launch { viewModel.isTextChanged.collect { onIsTextChangedChanged(it) } }
            launch { viewModel.writeFileState.collect { onWriteFileStateChanged(it) } }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TextEditorFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val argsFile = args.intent.extraPath
        if (argsFile == null) {
            // TODO: Show a toast.
            finish()
            return
        }
        this.argsFile = argsFile

        val activity = requireActivity() as AppCompatActivity
        activity.lifecycleScope.launchWhenCreated {
            activity.setSupportActionBar(binding.toolbar)
            activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        }

        // TODO: Move reload-prevent here so that we can also handle save-as, etc. Or maybe just get
        //  rid of the mPathLiveData in TextEditorViewModel.
        ThemedFastScroller.create(binding.scrollView)
        // Manually save and restore state in view model to avoid TransactionTooLargeException.
        binding.textEdit.isSaveEnabled = false
        val textEditSavedState = viewModel.removeEditTextSavedState()
        if (textEditSavedState != null) {
            binding.textEdit.onRestoreInstanceState(textEditSavedState)
        } else if (savedInstanceState != null) {
            // The view model is new, so the process was gone.
            restoreDraft(savedInstanceState)
        }
        binding.textEdit.doAfterTextChanged {
            if (isSettingText) {
                return@doAfterTextChanged
            }
            // A rejected deletion still notifies, with the text unchanged.
            if (isReadOnly) {
                return@doAfterTextChanged
            }
            // Might happen if the animation is running and user is quick enough.
            if (viewModel.textState.value !is DataState.Success) {
                return@doAfterTextChanged
            }
            viewModel.isTextChanged.value = true
        }

        // TODO: Request storage permission if not granted.
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        viewModel.setEditTextSavedState(binding.textEdit.onSaveInstanceState())
        // Never the text itself, the saved instance state has a size limit.
        outState.putString(STATE_DRAFT_ID, draftId)
        outState.putString(STATE_ENCODING, viewModel.encoding.value.name())
        outState.putString(STATE_READ_ENCODING, viewModel.readEncoding.name())
        outState.putInt(STATE_CURSOR, binding.textEdit.selectionStart)
    }

    override fun onStop() {
        super.onStop()

        val activity = requireActivity()
        if (!this::argsFile.isInitialized || activity.isChangingConfigurations) {
            return
        }
        if (activity.isFinishing || !viewModel.isTextChanged.value) {
            draftStore.delete(draftId)
        } else {
            draftStore.save(draftId, binding.textEdit.text.toString())
        }
    }

    private fun restoreDraft(savedInstanceState: Bundle) {
        val readEncoding = savedInstanceState.getCharset(STATE_READ_ENCODING)
        val text = draftStore.load(draftId)
        // Without a draft, nothing is left that was meant to be saved in another encoding.
        val encoding =
            if (text != null) savedInstanceState.getCharset(STATE_ENCODING) else readEncoding
        viewModel.setEncodings(encoding, readEncoding)
        if (text == null) {
            return
        }
        isSettingText = true
        binding.textEdit.setText(text)
        isSettingText = false
        viewModel.isTextChanged.value = true
        val cursor = savedInstanceState.getInt(STATE_CURSOR)
        // Restoring the view state afterwards gives the field focus, which moves the cursor to the
        // end, so wait until the field is attached.
        binding.textEdit.post {
            binding.textEdit.setSelection(cursor.coerceIn(0, binding.textEdit.length()))
        }
    }

    private fun Bundle.getCharset(key: String): Charset {
        val charsetName = getString(key)
        return if (charsetName != null && Charset.isSupported(charsetName)) {
            Charset.forName(charsetName)
        } else {
            StandardCharsets.UTF_8
        }
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        menuBinding = MenuBinding.inflate(menu, inflater)
    }

    override fun onPrepareOptionsMenu(menu: Menu) {
        super.onPrepareOptionsMenu(menu)

        updateSaveMenuItem()
        updateEncodingMenuItems()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_save -> {
                save()
                true
            }
            R.id.action_reload -> {
                onReload()
                true
            }
            Menu.FIRST -> {
                val charset = Charset.forName(item.titleCondensed!!.toString())
                if (viewModel.selectEncoding(charset)) {
                    ChangeEncodingDialogFragment.show(charset, this)
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    fun onSupportNavigateUp(): Boolean {
        if (onBackPressedCallback.isEnabled) {
            onBackPressedCallback.handleOnBackPressed()
            return true
        }
        return false
    }

    override fun finish() {
        requireActivity().finish()
    }

    private fun onEncodingChanged(encoding: Charset) {
        updateEncodingMenuItems()
    }

    private fun updateEncodingMenuItems() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        val charsetName = viewModel.encoding.value.name()
        val charsetItem = menuBinding.encodingSubMenu.children
            .find { it.titleCondensed == charsetName }!!
        charsetItem.isChecked = true
        // The encoding being written must stay the one the menu shows.
        val isEnabled = viewModel.writeFileState.value.isReady
        menuBinding.encodingSubMenu.children.forEach { it.isEnabled = isEnabled }
    }

    private fun onTextStateChanged(state: DataState<DecodedText>) {
        updateTitle()
        updateSaveMenuItem()
        when (state) {
            is DataState.Loading -> {
                binding.progress.fadeInUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeOutUnsafe()
            }
            is DataState.Success -> {
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeOutUnsafe()
                binding.textEdit.fadeInUnsafe()
                if (!viewModel.isTextChanged.value) {
                    setText(state.data.text)
                }
            }
            is DataState.Error -> {
                state.throwable.logFailure(FAILURE_LOG_TAG, "Failure in onTextStateChanged")
                binding.progress.fadeOutUnsafe()
                binding.errorText.fadeInUnsafe()
                binding.errorText.text = state.throwable.toString()
                binding.textEdit.fadeOutUnsafe()
            }
        }
        updateReadOnly()
        if (state is DataState.Success) {
            showEncodingMismatch(state.data)
        }
    }

    private val isReadOnly: Boolean
        get() {
            val state = viewModel.textState.value
            // Changed text, such as a restored draft, is never locked.
            return state is DataState.Success && !state.data.isValid &&
                !viewModel.isTextChanged.value
        }

    private fun updateReadOnly() {
        setReadOnlyFilter(isReadOnly)
        binding.toolbar.subtitle =
            if (isReadOnly) getString(R.string.text_editor_read_only) else null
        updateSaveMenuItem()
    }

    private fun setReadOnlyFilter(enabled: Boolean) {
        val filters = binding.textEdit.filters.filter { it !== readOnlyFilter }
        binding.textEdit.filters =
            (if (enabled) filters + readOnlyFilter else filters).toTypedArray()
    }

    private fun showEncodingMismatch(text: DecodedText) {
        if (!isReadOnly || viewModel.mismatchShownFor === text) {
            return
        }
        viewModel.mismatchShownFor = text
        // One may have been restored already.
        if (childFragmentManager.fragments.none { it is TextEncodingMismatchDialogFragment }) {
            TextEncodingMismatchDialogFragment.show(viewModel.readEncoding, this)
        }
    }

    private fun setText(text: String?) {
        // This is also called after saving because we'll be updating our state of the unchanged
        // text, but we don't want to call TextView.setText() again which resets things like cursor
        // position.
        if (binding.textEdit.text.toString() != text) {
            isSettingText = true
            setReadOnlyFilter(false)
            binding.textEdit.setText(text)
            isSettingText = false
        }
        viewModel.isTextChanged.value = false
    }

    private fun onIsTextChangedChanged(changed: Boolean) {
        updateTitle()
        updateReadOnly()
    }

    private fun updateTitle() {
        val fileName = viewModel.file.value.fileName.toString()
        val changed = viewModel.isTextChanged.value
        requireActivity().title = getString(
            if (changed) {
                R.string.text_editor_title_changed_format
            } else {
                R.string.text_editor_title_format
            }, fileName
        )
    }

    private fun onReload() {
        when {
            !viewModel.isTextChanged.value -> reload()
            // Nothing was loaded that could replace the text, so it must be kept.
            viewModel.textState.value is DataState.Error -> viewModel.reload()
            else -> ConfirmReloadDialogFragment.show(this)
        }
    }

    override fun reload() {
        viewModel.isTextChanged.value = false
        viewModel.encoding.value = viewModel.readEncoding
        viewModel.reload()
    }

    fun keepText(charset: Charset) {
        viewModel.encoding.value = charset
    }

    fun reloadAs(charset: Charset) {
        viewModel.isTextChanged.value = false
        viewModel.setEncodings(charset, charset)
    }

    // Without a loaded text, the text field holds nothing that may overwrite the file.
    private val canSave: Boolean
        get() = viewModel.textState.value is DataState.Success &&
            viewModel.writeFileState.value.isReady && !isReadOnly

    private fun save() {
        if (!canSave) {
            return
        }
        val text = binding.textEdit.text.toString()
        val charset = viewModel.encoding.value
        if (!canEncodeText(text, charset)) {
            UnencodableTextDialogFragment.show(charset, this)
            return
        }
        viewModel.writeFile(argsFile, text, requireContext())
    }

    fun saveAnyway() {
        if (!canSave) {
            return
        }
        viewModel.writeFile(argsFile, binding.textEdit.text.toString(), requireContext())
    }

    private fun onWriteFileStateChanged(state: ActionState<Pair<Path, String>, Unit>) {
        when (state) {
            is ActionState.Ready, is ActionState.Running -> {
                updateSaveMenuItem()
                updateEncodingMenuItems()
            }
            is ActionState.Success -> {
                showToast(R.string.text_editor_save_success)
                viewModel.finishWritingFile()
                // Text typed while writing is not in the file yet.
                if (binding.textEdit.text.toString() == state.argument.second) {
                    viewModel.isTextChanged.value = false
                    draftStore.delete(draftId)
                }
            }
            // The error will be toasted by service so we should never show it in UI.
            is ActionState.Error -> viewModel.finishWritingFile()
        }
    }

    private fun updateSaveMenuItem() {
        if (!this::menuBinding.isInitialized) {
            return
        }
        menuBinding.saveItem.isEnabled = canSave
    }

    @Parcelize
    class Args(val intent: Intent) : ParcelableArgs

    private class MenuBinding private constructor(
        val menu: Menu,
        val saveItem: MenuItem,
        val encodingSubMenu: SubMenu
    ) {
        companion object {
            fun inflate(menu: Menu, inflater: MenuInflater): MenuBinding {
                inflater.inflate(R.menu.text_editor, menu)
                val encodingSubMenu = menu.findItem(R.id.action_encoding).subMenu!!
                // Nothing can be saved in an encoding that only reads.
                val charsets = Charset.availableCharsets().filterValues { it.canEncode() }
                for ((charsetName, charset) in charsets) {
                    // HACK: Use titleCondensed to store charset name.
                    encodingSubMenu.add(Menu.NONE, Menu.FIRST, Menu.NONE, charset.displayName())
                        .titleCondensed = charsetName
                }
                encodingSubMenu.setGroupCheckable(Menu.NONE, true, true)
                return MenuBinding(menu, menu.findItem(R.id.action_save), encodingSubMenu)
            }
        }
    }
}

private const val FAILURE_LOG_TAG = "TextEditorFragment"
private const val STATE_DRAFT_ID = "draft_id"
private const val STATE_ENCODING = "encoding"
private const val STATE_READ_ENCODING = "read_encoding"
private const val STATE_CURSOR = "cursor"
