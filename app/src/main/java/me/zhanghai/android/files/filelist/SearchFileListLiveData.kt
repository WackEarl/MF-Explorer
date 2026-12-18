/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Path
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.loadFileItem
import me.zhanghai.android.files.provider.common.search
import me.zhanghai.android.files.util.BackgroundExecutor
import me.zhanghai.android.files.util.CloseableLiveData
import me.zhanghai.android.files.util.Failure
import me.zhanghai.android.files.util.Loading
import me.zhanghai.android.files.util.Stateful
import me.zhanghai.android.files.util.Success
import me.zhanghai.android.files.util.logFailure
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future

class SearchFileListLiveData(
    private val path: Path,
    private val query: String
) : CloseableLiveData<Stateful<List<FileItem>>>() {
    private var future: Future<Unit>? = null

    init {
        loadValue()
    }

    fun loadValue() {
        future?.cancel(true)
        value = Loading(null)
        future = BackgroundExecutor.service.submit<Unit> {
            val fileList = mutableListOf<FileItem>()
            try {
                path.search(query, INTERVAL_MILLIS) { paths: List<Path> ->
                    for (path in paths) {
                        val fileItem = try {
                            path.loadFileItem()
                        } catch (e: Exception) {
                            e.logFailure(TAG, "Cannot load search result $path")
                            continue
                        }
                        fileList.add(fileItem)
                        postValue(Loading(fileList.toList()))
                    }
                }
                postValue(Success(fileList.toList()))
            } catch (e: Exception) {
                e.logFailure(TAG, "Cannot search $path")
                postValue(Failure(value?.value ?: fileList.toList(), e))
            }
        }
    }

    private var closed = false

    override fun close() {
        if (closed) {
            return
        }
        closed = true
        future?.cancel(true)
    }

    companion object {
        private const val TAG = "SearchFileListLiveData"

        private const val INTERVAL_MILLIS = 500L
    }
}
