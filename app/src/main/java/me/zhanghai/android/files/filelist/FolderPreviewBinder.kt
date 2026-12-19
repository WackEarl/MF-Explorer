/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.widget.ImageView
import androidx.core.view.isVisible
import coil.dispose
import coil.load
import java8.nio.file.Path
import java8.nio.file.attribute.BasicFileAttributes
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.zhanghai.android.files.R
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.formatShort

internal typealias FolderPreviewImageLoader = (
    imageView: ImageView,
    data: Pair<Path, BasicFileAttributes>,
    onSuccess: () -> Unit,
    onError: () -> Unit
) -> Unit

internal val defaultFolderPreviewImageLoader: FolderPreviewImageLoader =
    { imageView, data, onSuccess, onError ->
        imageView.load(data) {
            listener(
                onError = { _, _ -> onError() },
                onSuccess = { _, _ -> onSuccess() }
            )
        }
    }

/**
 * Owns the coroutine scope and view-binding logic for grid-view folder previews, keeping
 * [FileListAdapter] focused on list management.
 */
internal class FolderPreviewBinder(
    private val loader: FolderPreviewLoader,
    private val mainDispatcher: CoroutineDispatcher,
    private val loadImage: FolderPreviewImageLoader = defaultFolderPreviewImageLoader,
    private val parentScope: CoroutineScope? = null
) {
    private var scope: CoroutineScope? = null

    var showFolderPreview: Boolean = true

    fun ensureScope(): CoroutineScope {
        val existing = scope
        if (existing != null && existing.isActive) {
            return existing
        }
        val parentJob = parentScope?.coroutineContext?.get(Job)
        return CoroutineScope(SupervisorJob(parentJob) + mainDispatcher).also { scope = it }
    }

    fun cancelAll() {
        scope?.cancel()
        scope = null
    }

    fun resetHolder(holder: FileListAdapter.ViewHolder, boundPath: Path?) {
        holder.folderPreviewJob?.cancel()
        holder.folderPreviewJob = null
        holder.boundFolderPath = boundPath
        holder.itemLayout.contentDescription = null
        holder.folderInfoLayout?.isVisible = false
    }

    fun bind(holder: FileListAdapter.ViewHolder, file: FileItem) {
        val path = file.path
        val lastModifiedMillis = file.attributes.lastModifiedTime().toMillis()
        val isRemotePath = path.isRemotePath
        val cached = loader.peekCached(path, lastModifiedMillis, isRemotePath)
        if (cached != null) {
            applySummary(holder, file, cached, lastModifiedMillis)
            return
        }
        holder.folderPreviewJob = ensureScope().launch {
            val summary = loader.load(
                path = path,
                lastModifiedMillis = lastModifiedMillis,
                isRemotePath = isRemotePath
            )
            if (holder.boundFolderPath == path && summary != null) {
                applySummary(holder, file, summary, lastModifiedMillis)
            }
        }
    }

    private fun applySummary(
        holder: FileListAdapter.ViewHolder,
        file: FileItem,
        summary: FolderPreviewSummary,
        lastModifiedMillis: Long
    ) {
        val context = holder.itemLayout.context
        val isEmpty = summary.fileCount == 0 && summary.subfolderCount == 0 && !summary.truncated
        val fileCountText = formatFolderCount(summary.fileCount, summary.truncated)
        val subfolderCountText = formatFolderCount(summary.subfolderCount, summary.truncated)
        val dateText = if (lastModifiedMillis > 0L) {
            file.attributes.lastModifiedTime().toInstant().formatShort(context)
        } else {
            null
        }
        holder.itemLayout.contentDescription = when {
            isEmpty && dateText != null -> context.getString(
                R.string.file_item_folder_grid_description_empty,
                file.name,
                dateText
            )
            isEmpty -> context.getString(
                R.string.file_item_folder_grid_description_empty_no_date,
                file.name
            )
            dateText != null -> context.getString(
                R.string.file_item_folder_grid_description,
                file.name,
                fileCountText,
                subfolderCountText,
                dateText
            )
            else -> context.getString(
                R.string.file_item_folder_grid_description_no_date,
                file.name,
                fileCountText,
                subfolderCountText
            )
        }
        if (showFolderPreview && summary.previewCandidates.isNotEmpty()) {
            loadCandidate(holder, file, summary, lastModifiedMillis, candidateIndex = 0)
        } else {
            showFolderInfo(holder, isEmpty, fileCountText, subfolderCountText, dateText)
        }
    }

    private fun loadCandidate(
        holder: FileListAdapter.ViewHolder,
        file: FileItem,
        summary: FolderPreviewSummary,
        lastModifiedMillis: Long,
        candidateIndex: Int
    ) {
        val candidate = summary.previewCandidates.getOrNull(candidateIndex)
        if (candidate == null) {
            val context = holder.itemLayout.context
            val isEmpty = summary.fileCount == 0 && summary.subfolderCount == 0 && !summary.truncated
            val dateText = if (lastModifiedMillis > 0L) {
                file.attributes.lastModifiedTime().toInstant().formatShort(context)
            } else {
                null
            }
            showFolderInfo(
                holder,
                isEmpty,
                formatFolderCount(summary.fileCount, summary.truncated),
                formatFolderCount(summary.subfolderCount, summary.truncated),
                dateText
            )
            return
        }
        holder.folderInfoLayout?.isVisible = false
        holder.thumbnailOutlineView?.isVisible = true
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            isVisible = true
            loadImage(
                this,
                candidate,
                {
                    if (holder.boundFolderPath == file.path) {
                        holder.directoryThumbnailImage?.isVisible = false
                        holder.folderInfoLayout?.isVisible = false
                    }
                },
                {
                    if (holder.boundFolderPath == file.path) {
                        loadCandidate(holder, file, summary, lastModifiedMillis, candidateIndex + 1)
                    }
                }
            )
        }
    }

    private fun showFolderInfo(
        holder: FileListAdapter.ViewHolder,
        isEmpty: Boolean,
        fileCountText: String,
        subfolderCountText: String,
        dateText: String?
    ) {
        val infoLayout = holder.folderInfoLayout ?: return
        holder.directoryThumbnailImage?.isVisible = false
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            isVisible = false
        }
        holder.thumbnailOutlineView?.isVisible = true
        holder.folderCountsLayout?.isVisible = !isEmpty
        holder.folderEmptyText?.isVisible = isEmpty
        if (!isEmpty) {
            holder.folderFileCountText?.text = fileCountText
            holder.folderSubfolderCountText?.text = subfolderCountText
        }
        holder.folderDateText?.apply {
            text = dateText
            isVisible = dateText != null
        }
        infoLayout.isVisible = true
    }
}
