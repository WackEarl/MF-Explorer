/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.DynamicDrawableSpan
import android.text.style.ImageSpan
import android.widget.ImageView
import android.view.View
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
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
import kotlin.math.roundToInt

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
 * Owns the coroutine scope and view-binding logic for folder previews in grid and list view, keeping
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
        holder.folderBadgeImage?.isVisible = false
    }

    /**
     * Binds the folder preview of [file]; [parentPath] is the folder's path relative to the
     * search directory for search results, read out by TalkBack.
     */
    fun bind(holder: FileListAdapter.ViewHolder, file: FileItem, parentPath: String? = null) {
        val path = file.path
        val lastModifiedMillis = file.attributes.lastModifiedTime().toMillis()
        val isRemotePath = path.isRemotePath
        // In list view the row's info line (search path, date) is already bound; the counts take
        // the place a file's size has.
        val listDescription = holder.descriptionText?.text
        val cached = loader.peekCached(path, lastModifiedMillis, isRemotePath)
        if (cached != null) {
            applySummary(holder, file, cached, listDescription, parentPath)
            return
        }
        holder.folderPreviewJob = ensureScope().launch {
            val summary = loader.load(
                path = path,
                lastModifiedMillis = lastModifiedMillis,
                isRemotePath = isRemotePath
            )
            if (holder.boundFolderPath == path && summary != null) {
                applySummary(holder, file, summary, listDescription, parentPath)
            }
        }
    }

    private fun applySummary(
        holder: FileListAdapter.ViewHolder,
        file: FileItem,
        summary: FolderPreviewSummary,
        listDescription: CharSequence?,
        parentPath: String?
    ) {
        val lastModifiedMillis = file.attributes.lastModifiedTime().toMillis()
        if (holder.descriptionText != null) {
            applyListSummary(holder, file, summary, lastModifiedMillis, listDescription)
        } else {
            applyGridSummary(holder, file, summary, lastModifiedMillis)
        }
        if (parentPath != null) {
            val context = holder.itemLayout.context
            holder.itemLayout.contentDescription = context.getString(
                R.string.file_item_folder_description_in_parent,
                holder.itemLayout.contentDescription,
                parentPath
            )
        }
    }

    private fun applyGridSummary(
        holder: FileListAdapter.ViewHolder,
        file: FileItem,
        summary: FolderPreviewSummary,
        lastModifiedMillis: Long
    ) {
        val context = holder.itemLayout.context
        val isEmpty = summary.isEmptyFolder
        val dateText = if (lastModifiedMillis > 0L) {
            file.attributes.lastModifiedTime().toInstant().formatShort(context)
        } else {
            null
        }
        holder.itemLayout.contentDescription =
            formatFolderContentDescription(context, file.name, summary, dateText)
        if (showFolderPreview && summary.previewCandidates.isNotEmpty()) {
            loadCandidate(holder, file, summary, lastModifiedMillis, candidateIndex = 0)
        } else {
            showFolderInfo(holder, isEmpty, summary, dateText)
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
        val context = holder.itemLayout.context
        val dateText = if (lastModifiedMillis > 0L) {
            file.attributes.lastModifiedTime().toInstant().formatShort(context)
        } else {
            null
        }
        if (candidate == null) {
            showFolderInfo(holder, summary.isEmptyFolder, summary, dateText)
            return
        }
        // The info block stays until a cover has loaded: a cover read can take a while, and a
        // candidate that fails (an audio file without a picture) must not leave the tile empty.
        bindFolderInfo(holder, summary.isEmptyFolder, summary, dateText)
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
        summary: FolderPreviewSummary,
        dateText: String?
    ) {
        if (holder.folderInfoLayout == null) {
            return
        }
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            isVisible = false
        }
        holder.thumbnailOutlineView?.isVisible = true
        bindFolderInfo(holder, isEmpty, summary, dateText)
    }

    /** Fills and shows the info block (counters, date) in place of the folder symbol. */
    private fun bindFolderInfo(
        holder: FileListAdapter.ViewHolder,
        isEmpty: Boolean,
        summary: FolderPreviewSummary,
        dateText: String?
    ) {
        val infoLayout = holder.folderInfoLayout ?: return
        holder.directoryThumbnailImage?.isVisible = false
        holder.folderCountsLayout?.isVisible = !isEmpty
        holder.folderEmptyText?.isVisible = isEmpty
        if (!isEmpty) {
            bindGridCount(
                holder.folderFileCountIcon, holder.folderFileCountText,
                summary.fileCount, summary.fileCountComplete
            )
            bindGridCount(
                holder.folderSubfolderCountIcon, holder.folderSubfolderCountText,
                summary.subfolderCount, summary.subfolderCountComplete
            )
        }
        holder.folderDateText?.apply {
            text = dateText
            isVisible = dateText != null
        }
        infoLayout.isVisible = true
    }

    private fun applyListSummary(
        holder: FileListAdapter.ViewHolder,
        file: FileItem,
        summary: FolderPreviewSummary,
        lastModifiedMillis: Long,
        listDescription: CharSequence?
    ) {
        val descriptionText = holder.descriptionText ?: return
        val context = holder.itemLayout.context
        val dateText = if (lastModifiedMillis > 0L) {
            file.attributes.lastModifiedTime().toInstant().formatShort(context)
        } else {
            null
        }
        holder.itemLayout.contentDescription =
            formatFolderContentDescription(context, file.name, summary, dateText)
        val countsText = buildFolderCountsText(descriptionText, summary)
        descriptionText.text = if (listDescription.isNullOrEmpty()) {
            countsText
        } else {
            SpannableStringBuilder(listDescription)
                .append(context.getString(R.string.file_item_description_separator))
                .append(countsText)
        }
        if (showFolderPreview && summary.previewCandidates.isNotEmpty()) {
            loadListCandidate(holder, file.path, summary, candidateIndex = 0)
        }
    }

    private fun loadListCandidate(
        holder: FileListAdapter.ViewHolder,
        path: Path,
        summary: FolderPreviewSummary,
        candidateIndex: Int
    ) {
        val candidate = summary.previewCandidates.getOrNull(candidateIndex)
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            isVisible = candidate != null
        }
        if (candidate == null) {
            holder.iconImage.isVisible = true
            holder.folderBadgeImage?.isVisible = false
            return
        }
        loadImage(
            holder.thumbnailImage,
            candidate,
            {
                if (holder.boundFolderPath == path) {
                    holder.iconImage.isVisible = false
                    holder.folderBadgeImage?.isVisible = true
                }
            },
            {
                if (holder.boundFolderPath == path) {
                    loadListCandidate(holder, path, summary, candidateIndex + 1)
                }
            }
        )
    }
}

/** Shows a grid counter with its icon, or hides both for an incomplete zero. */
private fun bindGridCount(icon: View?, text: TextView?, count: Int, complete: Boolean) {
    val shown = isFolderCountShown(count, complete)
    icon?.isVisible = shown
    text?.isVisible = shown
    if (shown) {
        text?.text = formatFolderCount(count, complete)
    }
}

private val FolderPreviewSummary.isEmptyFolder: Boolean
    get() = fileCount == 0 && subfolderCount == 0 && isComplete

/**
 * Builds the compact count line of a folder row, e.g. "[file icon] 12  [folder icon] 3", with
 * icons drawn at text height in the text color. Zero counts are left out; an empty folder reads
 * "Empty".
 */
internal fun buildFolderCountsText(textView: TextView, summary: FolderPreviewSummary): CharSequence {
    val context = textView.context
    if (summary.isEmptyFolder) {
        return context.getString(R.string.file_item_folder_empty)
    }
    val builder = SpannableStringBuilder()
    fun appendCount(@DrawableRes iconRes: Int, count: Int, complete: Boolean) {
        if (count <= 0) {
            return
        }
        if (builder.isNotEmpty()) {
            builder.append("\u2002")
        }
        val icon = AppCompatResources.getDrawable(context, iconRes)!!.mutate().apply {
            val size = textView.textSize.roundToInt()
            setBounds(0, 0, size, size)
            setTintList(textView.textColors)
        }
        val start = builder.length
        builder.append(FOLDER_COUNT_ICON_PLACEHOLDER)
        builder.setSpan(
            ImageSpan(icon, DynamicDrawableSpan.ALIGN_CENTER),
            start,
            start + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        builder.append('\u00A0').append(formatFolderCount(count, complete))
    }
    appendCount(R.drawable.file_icon_white_24dp, summary.fileCount, summary.fileCountComplete)
    appendCount(
        R.drawable.directory_icon_white_24dp, summary.subfolderCount, summary.subfolderCountComplete
    )
    return builder
}

internal const val FOLDER_COUNT_ICON_PLACEHOLDER = '\uFFFC'

/** TalkBack text of a folder tile or row, e.g. "Photos, 12 files, 3 folders, 1/2/26". */
internal fun formatFolderContentDescription(
    context: Context,
    name: String,
    summary: FolderPreviewSummary,
    dateText: String?
): String {
    val resources = context.resources
    val parts = mutableListOf(name)
    if (summary.isEmptyFolder) {
        parts += context.getString(R.string.file_item_folder_list_description_empty)
    } else {
        if (summary.fileCount > 0) {
            parts += resources.getQuantityString(
                R.plurals.file_item_folder_list_file_count,
                summary.fileCount,
                formatFolderCount(summary.fileCount, summary.fileCountComplete)
            )
        }
        if (summary.subfolderCount > 0) {
            parts += resources.getQuantityString(
                R.plurals.file_item_folder_list_subfolder_count,
                summary.subfolderCount,
                formatFolderCount(summary.subfolderCount, summary.subfolderCountComplete)
            )
        }
    }
    if (dateText != null) {
        parts += dateText
    }
    return parts.joinToString(", ")
}
