/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import android.content.Context
import android.os.Parcelable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.provider.common.readAllBytes
import me.zhanghai.android.files.provider.common.size
import me.zhanghai.android.files.util.ActionState
import me.zhanghai.android.files.util.DataState
import me.zhanghai.android.files.util.isFinished
import me.zhanghai.android.files.util.isReady
import me.zhanghai.android.files.util.rethrowIfCancelled
import me.zhanghai.android.files.util.toError
import me.zhanghai.android.files.util.toLoading
import java.io.IOException
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

class TextEditorViewModel(file: Path) : ViewModel() {
    private val _file = MutableStateFlow(file)
    val file = _file.asStateFlow()

    /** The bytes of the file together with the encoding to read them in, to change as one. */
    private class Content(val bytes: ByteArray, val encoding: Charset)

    private val _contentState = MutableStateFlow<DataState<Content>>(DataState.Loading())

    /** The encoding the loaded text is read in, which may differ from the one to save in. */
    var readEncoding: Charset = StandardCharsets.UTF_8
        private set

    private var loadJob: Job? = null
    private var reloadJob: Job? = null

    init {
        viewModelScope.launch {
            _file.collectLatest {
                loadJob?.cancel()?.also { loadJob = null }
                reloadJob?.cancel()?.also { reloadJob = null }
                loadJob = launch {
                    mapFileToBytesState(it)
                    if (isActive) {
                        loadJob = null
                    }
                }
            }
        }
    }

    fun reload() {
        viewModelScope.launch {
            loadJob?.cancel()?.also { loadJob = null }
            reloadJob?.cancel()?.also { reloadJob = null }
            reloadJob = launch {
                mapFileToBytesState(_file.value)
                if (isActive) {
                    reloadJob = null
                }
            }
        }
    }

    private suspend fun mapFileToBytesState(file: Path) {
        _contentState.value = _contentState.value.toLoading()
        _contentState.loadInto {
            val bytes = runInterruptible(Dispatchers.IO) {
                val size = file.size()
                if (size > MAX_FILE_SIZE) {
                    throw IOException("File size $size is too large")
                }
                file.readAllBytes()
            }
            Content(bytes, readEncoding)
        }
    }

    val encoding = MutableStateFlow(StandardCharsets.UTF_8)

    private val _textState = MutableStateFlow<DataState<DecodedText>>(DataState.Loading())
    internal val textState = _textState.asStateFlow()

    /** The reading for which the user was told that the file does not fit the encoding. */
    internal var mismatchShownFor: DecodedText? = null

    init {
        viewModelScope.launch {
            _contentState.collectLatest { contentState ->
                when (contentState) {
                    is DataState.Loading -> _textState.value = _textState.value.toLoading()
                    // No Loading state in between, or typing right after saving would not
                    // count as a change.
                    is DataState.Success -> {
                        _textState.loadInto {
                            withContext(Dispatchers.Default) {
                                decodeText(contentState.data.bytes, contentState.data.encoding)
                            }
                        }
                    }
                    is DataState.Error ->
                        _textState.value = _textState.value.toError(contentState.throwable)
                }
            }
        }
    }

    val isTextChanged = MutableStateFlow(false)

    private val _writeFileState =
        MutableStateFlow<ActionState<Pair<Path, String>, Unit>>(ActionState.Ready())
    val writeFileState = _writeFileState.asStateFlow()

    /**
     * Applies a choice from the encoding menu, and returns whether the user has to decide first
     * what happens to the changed text.
     */
    fun selectEncoding(charset: Charset): Boolean {
        val isDifferent = charset != encoding.value
        val needsDecision =
            isDifferent && isTextChanged.value && textState.value is DataState.Success
        when {
            !isDifferent || needsDecision -> {}
            // Nothing is loaded that could replace the changed text.
            isTextChanged.value -> encoding.value = charset
            else -> setEncodings(charset, charset)
        }
        return needsDecision
    }

    /** Sets the encoding to save in and the one to read the loaded bytes in, again. */
    fun setEncodings(encoding: Charset, readEncoding: Charset) {
        this.encoding.value = encoding
        this.readEncoding = readEncoding
        val contentState = _contentState.value
        if (contentState is DataState.Success) {
            _contentState.value =
                DataState.Success(Content(contentState.data.bytes, readEncoding))
        }
    }

    fun writeFile(path: Path, text: String, context: Context) {
        val charset = encoding.value
        viewModelScope.launch {
            check(_writeFileState.value.isReady)
            val argument = path to text
            _writeFileState.value = ActionState.Running(argument)
            val (bytes, writtenText) = withContext(Dispatchers.Default) {
                val bytes = text.toByteArray(charset)
                bytes to String(bytes, charset)
            }
            FileJobService.write(path, bytes, context) { successful ->
                if (successful) {
                    loadJob?.cancel()?.also { loadJob = null }
                    reloadJob?.cancel()?.also { reloadJob = null }
                    readEncoding = charset
                    _contentState.value = DataState.Success(Content(bytes, charset))
                }
                _writeFileState.value = if (successful) {
                    // What is in the file now, which differs if characters were replaced.
                    ActionState.Success(path to writtenText, Unit)
                } else {
                    // The error will be toasted by service so we should never show it in UI, but we
                    // need a non-null value here.
                    ActionState.Error(argument, Throwable())
                }
            }
        }
    }

    fun finishWritingFile() {
        viewModelScope.launch {
            check(_writeFileState.value.isFinished)
            _writeFileState.value = ActionState.Ready()
        }
    }

    private var editTextSavedState: Parcelable? = null

    fun setEditTextSavedState(editTextSavedState: Parcelable?) {
        this.editTextSavedState = editTextSavedState
    }

    fun removeEditTextSavedState(): Parcelable? {
        val savedState = editTextSavedState
        editTextSavedState = null
        return savedState
    }

    companion object {
        private const val MAX_FILE_SIZE = 1024 * 1024.toLong()
    }
}

/**
 * Runs [load] and publishes its value or error. A cancelled load leaves the state alone and
 * propagates the cancellation, also when the load failed with an I/O error on the way out.
 */
internal suspend fun <T> MutableStateFlow<DataState<T>>.loadInto(load: suspend () -> T) {
    try {
        val loaded = load()
        currentCoroutineContext().ensureActive()
        value = DataState.Success(loaded)
    } catch (e: Exception) {
        e.rethrowIfCancelled()
        value = value.toError(e)
    }
}
