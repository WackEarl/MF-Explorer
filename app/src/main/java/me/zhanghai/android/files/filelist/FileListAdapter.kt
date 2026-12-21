/*
 * Copyright (c) 2018 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.text.TextUtils
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import java8.nio.file.Path
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import me.zhanghai.android.fastscroll.PopupTextProvider
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.AppIconPackageName
import me.zhanghai.android.files.compat.foregroundCompat
import me.zhanghai.android.files.compat.getDrawableCompat
import me.zhanghai.android.files.compat.isSingleLineCompat
import me.zhanghai.android.files.databinding.FileItemGridBinding
import me.zhanghai.android.files.databinding.FileItemListBinding
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.file.fileSize
import me.zhanghai.android.files.file.formatShort
import me.zhanghai.android.files.file.iconRes
import me.zhanghai.android.files.file.isApk
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.isEncrypted
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.AnimatedListAdapter
import me.zhanghai.android.files.ui.CheckableForegroundLinearLayout
import me.zhanghai.android.files.ui.CheckableItemBackground
import me.zhanghai.android.files.util.isMaterial3Theme
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.valueCompat
import java.util.Locale

class FileListAdapter(
    private val listener: Listener,
    private val folderPreviewLoader: FolderPreviewLoader = FolderPreviewLoader(),
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    loadFolderPreviewImage: FolderPreviewImageLoader = defaultFolderPreviewImageLoader,
    previewScope: CoroutineScope? = null
) : AnimatedListAdapter<FileItem, FileListAdapter.ViewHolder>(CALLBACK), PopupTextProvider {
    private var isSearching = false

    private var searchDirectory: Path? = null

    private lateinit var _viewType: FileViewType
    var viewType: FileViewType
        get() = _viewType
        set(value) {
            _viewType = value
            if (!isSearching) {
                super.replace(list, true)
            }
        }

    private val sorter = FileListSorter()

    private var unsortedList: List<FileItem> = emptyList()

    /**
     * Called on the main thread whenever a list has been applied to the adapter. Sorting runs in
     * the background, so the list is applied after [replaceListAndIsSearching] has returned.
     */
    var onListApplied: (() -> Unit)? = null

    private lateinit var _sortOptions: FileSortOptions
    var sortOptions: FileSortOptions
        get() = _sortOptions
        set(value) {
            _sortOptions = value
            if (!isSearching) {
                val source = unsortedList.ifEmpty { list }
                sorter.sort(source, value.createComparator()) { sortedList ->
                    super.replace(sortedList, true)
                    rebuildFilePositionMap()
                    onListApplied?.invoke()
                }
            }
        }

    var pickOptions: PickOptions? = null
        set(value) {
            field = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    private val selectedFiles = fileItemSetOf()

    /** Path of the last item toggled or used as the end of a range. */
    private var selectionAnchorPath: Path? = null

    private val filePositionMap = mutableMapOf<Path, Int>()

    private val failedThumbnails = FailedThumbnails()

    private val folderPreviewBinder = FolderPreviewBinder(
        folderPreviewLoader, mainDispatcher, loadFolderPreviewImage, previewScope
    )

    var showFolderPreview: Boolean
        get() = folderPreviewBinder.showFolderPreview
        set(value) {
            if (folderPreviewBinder.showFolderPreview == value) {
                return
            }
            folderPreviewBinder.showFolderPreview = value
            refreshFolderPreviews()
        }

    /**
     * Drops cached previews of [directory] and its children and rebinds all folder tiles. Needed on
     * reload because DiffUtil compares [FileItem]s by value and does not rebind a folder whose mtime
     * did not change, e.g. after a file in a subfolder was overwritten or a scan failed.
     */
    fun reloadFolderPreviews(directory: Path) {
        folderPreviewLoader.invalidateDirectoryAndChildren(directory)
        refreshFolderPreviews()
    }

    fun refreshFolderPreviews() {
        if (::_viewType.isInitialized && itemCount > 0) {
            notifyItemRangeChanged(0, itemCount, PAYLOAD_RETRY_THUMBNAIL)
        }
    }

    /** Loads the thumbnails again that failed to read, e.g. while the share was offline. */
    fun retryFailedThumbnails() {
        for (position in failedThumbnails.takeRetryPositions { filePositionMap[it] }) {
            notifyItemChanged(position, PAYLOAD_RETRY_THUMBNAIL)
        }
    }

    private lateinit var _nameEllipsize: TextUtils.TruncateAt
    var nameEllipsize: TextUtils.TruncateAt
        get() = _nameEllipsize
        set(value) {
            _nameEllipsize = value
            notifyItemRangeChanged(0, itemCount, PAYLOAD_STATE_CHANGED)
        }

    fun replaceSelectedFiles(files: FileItemSet) {
        val changedFiles = fileItemSetOf()
        val iterator = selectedFiles.iterator()
        while (iterator.hasNext()) {
            val file = iterator.next()
            if (file !in files) {
                iterator.remove()
                changedFiles.add(file)
            }
        }
        for (file in files) {
            if (file !in selectedFiles) {
                selectedFiles.add(file)
                changedFiles.add(file)
            }
        }
        for (file in changedFiles) {
            val position = filePositionMap[file.path]
            position?.let { notifyItemChanged(it, PAYLOAD_STATE_CHANGED) }
        }
    }

    private fun selectFile(file: FileItem) {
        if (!isFileSelectable(file)) {
            return
        }
        val selected = file in selectedFiles
        val pickOptions = pickOptions
        if (!selected && pickOptions != null && !pickOptions.allowMultiple) {
            listener.clearSelectedFiles()
        }
        selectionAnchorPath = file.path
        listener.selectFile(file, !selected)
    }

    /**
     * Selects every selectable item from the current selection anchor to [file], inclusive.
     * Used for a long press after selection has already started, so the item is not opened.
     */
    private fun selectFileRange(file: FileItem) {
        val pickOptions = pickOptions
        if (pickOptions != null && !pickOptions.allowMultiple) {
            selectFile(file)
            return
        }
        val targetIndex = filePositionMap[file.path] ?: FileRangeSelection.NO_POSITION
        val anchorIndex = selectionAnchorPath?.let { filePositionMap[it] }
            ?: FileRangeSelection.NO_POSITION
        val range = FileRangeSelection.indices(itemCount, anchorIndex, targetIndex) ?: return
        val files = fileItemSetOf()
        for (index in range) {
            val item = getItem(index)
            if (isFileSelectable(item)) {
                files.add(item)
            }
        }
        if (files.isEmpty()) {
            return
        }
        selectionAnchorPath = file.path
        listener.selectFiles(files, true)
    }

    fun selectAllFiles() {
        val files = fileItemSetOf()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            if (isFileSelectable(file)) {
                files.add(file)
            }
        }
        listener.selectFiles(files, true)
    }

    private fun isFileSelectable(file: FileItem): Boolean {
        val pickOptions = pickOptions ?: return true
        return when (pickOptions.mode) {
            PickOptions.Mode.OPEN_FILE, PickOptions.Mode.CREATE_FILE ->
                !file.attributes.isDirectory &&
                    pickOptions.mimeTypes.any { it.match(file.mimeType) }
            PickOptions.Mode.OPEN_DIRECTORY -> file.attributes.isDirectory
        }
    }

    override fun clear() {
        folderPreviewBinder.cancelAll()
        sorter.cancel()
        unsortedList = emptyList()
        super.clear()

        rebuildFilePositionMap()
    }

    @Deprecated("", ReplaceWith("replaceListAndSearching(list, searching)"))
    override fun replace(list: List<FileItem>, clear: Boolean) {
        throw UnsupportedOperationException()
    }

    fun replaceListAndIsSearching(
        list: List<FileItem>,
        isSearching: Boolean,
        searchDirectory: Path?
    ) {
        val clear = this.isSearching != isSearching
        this.isSearching = isSearching
        this.searchDirectory = if (isSearching) searchDirectory else null
        unsortedList = list
        if (!isSearching) {
            sorter.sort(list, sortOptions.createComparator()) { sortedList ->
                super.replace(sortedList, clear)
                rebuildFilePositionMap()
                onListApplied?.invoke()
            }
        } else {
            sorter.cancel()
            super.replace(list, clear)
            rebuildFilePositionMap()
            onListApplied?.invoke()
        }
    }

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        folderPreviewBinder.ensureScope()
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        folderPreviewBinder.cancelAll()
        sorter.cancel()
        super.onDetachedFromRecyclerView(recyclerView)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        folderPreviewBinder.resetHolder(holder, null)
        holder.thumbnailImage.dispose()
        super.onViewRecycled(holder)
    }

    private fun relativeParentPath(path: Path): String? {
        val root = searchDirectory ?: return null
        return try {
            val rootText = root.toString().trimEnd('/')
            val full = path.toString()
            val rest = when {
                rootText.isEmpty() -> full.trimStart('/')
                full.startsWith("$rootText/") -> full.removePrefix("$rootText/")
                else -> return null
            }
            val slash = rest.lastIndexOf('/')
            if (slash <= 0) null else rest.substring(0, slash)
        } catch (e: Exception) {
            null
        }
    }

    private fun ellipsizeStart(text: String, view: TextView): CharSequence {
        val width = view.width.takeIf { it > 0 }
            ?: (96 * view.resources.displayMetrics.density).toInt()
        return TextUtils.ellipsize(text, view.paint, width.toFloat(), TextUtils.TruncateAt.START)
    }

    fun positionOf(path: Path): Int = filePositionMap[path] ?: RecyclerView.NO_POSITION

    private fun rebuildFilePositionMap() {
        filePositionMap.clear()
        for (index in 0..<itemCount) {
            val file = getItem(index)
            filePositionMap[file.path] = index
        }
    }

    override fun getItemViewType(position: Int): Int = viewType.ordinal

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val viewType = FileViewType.entries[viewType]
        val inflater = parent.context.layoutInflater
        val holder = when (viewType) {
            FileViewType.LIST -> ViewHolder(FileItemListBinding.inflate(inflater, parent, false))
            FileViewType.GRID -> ViewHolder(FileItemGridBinding.inflate(inflater, parent, false))
        }
        return holder.apply {
            itemLayout.apply {
                val context = context
                val isMaterial3Theme = context.isMaterial3Theme
                if (viewType == FileViewType.GRID && isMaterial3Theme) {
                    foregroundCompat =
                        context.getDrawableCompat(R.drawable.file_item_grid_foreground_material3)
                }
                background = if (viewType == FileViewType.GRID && isMaterial3Theme) {
                    CheckableItemBackground.create(4f, 12f, context)
                } else {
                    CheckableItemBackground.create(0f, 0f, context)
                }
            }
            thumbnailOutlineView?.apply {
                val context = context
                if (context.isMaterial3Theme) {
                    background = context.getDrawableCompat(
                        R.drawable.file_item_grid_thumbnail_outline_material3
                    )
                }
            }
            popupMenu = PopupMenu(menuButton.context, menuButton)
                .apply { inflate(R.menu.file_item) }
            menuButton.setOnClickListener { popupMenu.show() }
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        throw UnsupportedOperationException()
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: List<Any>) {
        val file = getItem(position)
        val isDirectory = file.attributes.isDirectory
        val isEnabled = isFileSelectable(file) || isDirectory
        holder.itemLayout.isEnabled = isEnabled
        holder.menuButton.isEnabled = isEnabled
        val menu = holder.popupMenu.menu
        val path = file.path
        val hasPickOptions = pickOptions != null
        val isReadOnly = path.fileSystem.isReadOnly
        menu.findItem(R.id.action_cut).isVisible = !hasPickOptions && !isReadOnly
        menu.findItem(R.id.action_copy).isVisible = !hasPickOptions
        val checked = file in selectedFiles
        holder.itemLayout.isChecked = checked
        // Screen readers hear the selection, which the checked state only shows to the eye.
        ViewCompat.setStateDescription(
            holder.itemLayout,
            if (checked) holder.itemLayout.context.getString(R.string.file_list_item_selected) else null
        )
        holder.nameText.apply {
            if (isSingleLineCompat) {
                val nameEllipsize = nameEllipsize
                ellipsize = nameEllipsize
                isSelected = nameEllipsize == TextUtils.TruncateAt.MARQUEE
            }
        }
        // A thumbnail retry binds the whole item again, on the same holder.
        if (payloads.isNotEmpty() && PAYLOAD_RETRY_THUMBNAIL !in payloads) {
            return
        }
        bindViewHolderAnimation(holder)
        holder.itemLayout.apply {
            setOnClickListener {
                if (selectedFiles.isEmpty()) {
                    listener.openFile(file)
                } else {
                    selectFile(file)
                }
            }
            setOnLongClickListener {
                if (selectedFiles.isEmpty()) {
                    selectFile(file)
                } else {
                    selectFileRange(file)
                }
                true
            }
            // The long press selects, which TalkBack would announce without a name.
            ViewCompat.replaceAccessibilityAction(
                this, AccessibilityActionCompat.ACTION_LONG_CLICK,
                context.getString(R.string.file_list_item_select_action), null
            )
        }
        holder.iconLayout.apply {
            setOnClickListener { selectFile(file) }
            // The row itself is the node for screen readers; the icon area is only a touch shortcut.
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val iconRes = file.mimeType.iconRes
        holder.iconImage.apply {
            isVisible = true
            setImageResource(iconRes)
        }
        folderPreviewBinder.resetHolder(holder, if (isDirectory) path else null)
        holder.directoryThumbnailImage?.isVisible = isDirectory
        holder.thumbnailOutlineView?.isVisible = !isDirectory
        val supportsThumbnail = file.supportsThumbnail
        val shouldLoadThumbnailIcon = supportsThumbnail && holder.thumbnailIconImage != null &&
            file.mimeType.isApk
        val attributes = file.attributes
        holder.thumbnailIconImage?.apply {
            dispose()
            isVisible = !isDirectory
            setImageResource(iconRes)
            if (shouldLoadThumbnailIcon) {
                load(path to attributes)
            }
        }
        holder.thumbnailImage.apply {
            dispose()
            setImageDrawable(null)
            val shouldLoadThumbnail = supportsThumbnail && !shouldLoadThumbnailIcon
            isVisible = shouldLoadThumbnail
            if (shouldLoadThumbnail) {
                failedThumbnails.onLoadStarted(path)
                load(path to attributes) {
                    listener(
                        onError = { _, result ->
                            failedThumbnails.onLoadFailed(path, result.throwable)
                        },
                        onSuccess = { _, _ ->
                            val iconImage = holder.thumbnailIconImage ?: holder.iconImage
                            iconImage.isVisible = false
                        }
                    )
                }
            }
        }
        holder.appIconBadgeImage.apply {
            dispose()
            setImageDrawable(null)
            val appDirectoryPackageName = file.appDirectoryPackageName
            val hasAppIconBadge = appDirectoryPackageName != null
            isVisible = hasAppIconBadge
            if (hasAppIconBadge) {
                load(AppIconPackageName(appDirectoryPackageName!!))
            }
        }
        holder.badgeImage.apply {
            val badgeIconRes = if (file.attributesNoFollowLinks.isSymbolicLink) {
                if (file.isSymbolicLinkBroken) {
                    R.drawable.error_badge_icon_18dp
                } else {
                    R.drawable.symbolic_link_badge_icon_18dp
                }
            } else if (file.attributesNoFollowLinks.isEncrypted()) {
                R.drawable.encrypted_badge_icon_18dp
            } else {
                null
            }
            val hasBadge = badgeIconRes != null
            isVisible = hasBadge
            if (hasBadge) {
                setImageResource(badgeIconRes!!)
            } else {
                setImageDrawable(null)
            }
        }
        val parentPath = relativeParentPath(path)
        val description = holder.descriptionText
        val details = if (description == null) {
            null
        } else {
            val context = description.context
            val lastModificationTime = attributes.lastModifiedTime().toInstant()
                .formatShort(context)
            if (isDirectory) {
                // A directory's size is the inode size, not its contents.
                lastModificationTime
            } else {
                val size = attributes.fileSize.formatHumanReadable(context)
                val descriptionSeparator =
                    context.getString(R.string.file_item_description_separator)
                listOf(lastModificationTime, size).joinToString(descriptionSeparator)
            }
        }
        if (description == null) {
            holder.nameText.ellipsize = TextUtils.TruncateAt.END
            holder.nameText.text = if (parentPath != null) {
                file.name + "\n" + ellipsizeStart(parentPath, holder.nameText)
            } else {
                file.name
            }
        } else {
            holder.nameText.text = file.name
            description.ellipsize = TextUtils.TruncateAt.END
            description.text = when {
                parentPath == null -> details
                details == null -> parentPath
                else -> parentPath + description.context.getString(
                    R.string.file_item_description_separator
                ) + details
            }
        }
        if (isDirectory) {
            folderPreviewBinder.bind(holder, file, parentPath)
        }
        val isArchivePath = path.isArchivePath
        menu.findItem(R.id.action_copy)
            .setTitle(if (isArchivePath) R.string.file_item_action_extract else R.string.copy)
        menu.findItem(R.id.action_delete).isVisible = !isReadOnly
        menu.findItem(R.id.action_rename).isVisible = !isReadOnly
        menu.findItem(R.id.action_extract).isVisible = file.isArchiveFile
        menu.findItem(R.id.action_archive).isVisible = !isArchivePath
        menu.findItem(R.id.action_add_bookmark).isVisible = isDirectory
        holder.popupMenu.setOnMenuItemClickListener {
            when (it.itemId) {
                R.id.action_open_with -> {
                    listener.openFileWith(file)
                    true
                }
                R.id.action_cut -> {
                    listener.cutFile(file)
                    true
                }
                R.id.action_copy -> {
                    listener.copyFile(file)
                    true
                }
                R.id.action_delete -> {
                    listener.confirmDeleteFile(file)
                    true
                }
                R.id.action_rename -> {
                    listener.showRenameFileDialog(file)
                    true
                }
                R.id.action_extract -> {
                    listener.extractFile(file)
                    true
                }
                R.id.action_archive -> {
                    listener.showCreateArchiveDialog(file)
                    true
                }
                R.id.action_share -> {
                    listener.shareFile(file)
                    true
                }
                R.id.action_copy_path -> {
                    listener.copyPath(file)
                    true
                }
                R.id.action_add_bookmark -> {
                    listener.addBookmark(file)
                    true
                }
                R.id.action_create_shortcut -> {
                    listener.createShortcut(file)
                    true
                }
                R.id.action_properties -> {
                    listener.showPropertiesDialog(file)
                    true
                }
                else -> false
            }
        }
    }

    override fun getPopupText(view: View, position: Int): CharSequence {
        val file = getItem(position)
        return when (sortOptions.by) {
            FileSortOptions.By.NAME -> file.name.take(1).uppercase(Locale.getDefault())
            FileSortOptions.By.TYPE -> file.extension.uppercase(Locale.getDefault())
            FileSortOptions.By.SIZE -> file.attributes.fileSize.formatHumanReadable(view.context)
            FileSortOptions.By.LAST_MODIFIED ->
                file.attributes.lastModifiedTime().toInstant().formatShort(view.context)
        }
    }

    override val isAnimationEnabled: Boolean
        get() = Settings.FILE_LIST_ANIMATION.valueCompat

    companion object {
        private val PAYLOAD_STATE_CHANGED = Any()

        private val PAYLOAD_RETRY_THUMBNAIL = Any()

        private val CALLBACK = object : DiffUtil.ItemCallback<FileItem>() {
            override fun areItemsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem.path == newItem.path

            override fun areContentsTheSame(oldItem: FileItem, newItem: FileItem): Boolean =
                oldItem == newItem
        }
    }

    class ViewHolder private constructor(
        root: View,
        val itemLayout: CheckableForegroundLinearLayout,
        val iconLayout: View,
        val iconImage: ImageView,
        val directoryThumbnailImage: ImageView?,
        val thumbnailOutlineView: View?,
        val thumbnailIconImage: ImageView?,
        val thumbnailImage: ImageView,
        val appIconBadgeImage: ImageView,
        val badgeImage: ImageView,
        val nameText: TextView,
        val descriptionText: TextView?,
        val menuButton: ImageButton
    ) : RecyclerView.ViewHolder(root) {
        constructor(binding: FileItemListBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            null,
            null,
            null,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.nameText,
            binding.descriptionText,
            binding.menuButton
        ) {
            folderBadgeImage = binding.folderBadgeImage
        }

        var folderBadgeImage: ImageView? = null
            private set

        constructor(binding: FileItemGridBinding) : this(
            binding.root,
            binding.itemLayout,
            binding.iconLayout,
            binding.iconImage,
            binding.directoryThumbnailImage,
            binding.thumbnailOutlineView,
            binding.thumbnailIconImage,
            binding.thumbnailImage,
            binding.appIconBadgeImage,
            binding.badgeImage,
            binding.nameText,
            null,
            binding.menuButton
        ) {
            folderInfoLayout = binding.folderInfoLayout
            folderCountsLayout = binding.folderCountsLayout
            folderEmptyText = binding.folderEmptyText
            folderFileCountText = binding.folderFileCountText
            folderFileCountIcon = binding.folderFileCountIcon
            folderSubfolderCountText = binding.folderSubfolderCountText
            folderSubfolderCountIcon = binding.folderSubfolderCountIcon
            folderDateText = binding.folderDateText
        }

        var folderInfoLayout: View? = null
            private set

        var folderCountsLayout: View? = null
            private set

        var folderEmptyText: TextView? = null
            private set

        var folderFileCountText: TextView? = null
            private set

        var folderSubfolderCountText: TextView? = null
            private set

        var folderFileCountIcon: View? = null
            private set

        var folderSubfolderCountIcon: View? = null
            private set

        var folderDateText: TextView? = null
            private set

        lateinit var popupMenu: PopupMenu

        var folderPreviewJob: Job? = null

        var boundFolderPath: Path? = null
    }

    interface Listener {
        fun clearSelectedFiles()
        fun selectFile(file: FileItem, selected: Boolean)
        fun selectFiles(files: FileItemSet, selected: Boolean)
        fun openFile(file: FileItem)
        fun openFileWith(file: FileItem)
        fun cutFile(file: FileItem)
        fun copyFile(file: FileItem)
        fun confirmDeleteFile(file: FileItem)
        fun showRenameFileDialog(file: FileItem)
        fun extractFile(file: FileItem)
        fun showCreateArchiveDialog(file: FileItem)
        fun shareFile(file: FileItem)
        fun copyPath(file: FileItem)
        fun addBookmark(file: FileItem)
        fun createShortcut(file: FileItem)
        fun showPropertiesDialog(file: FileItem)
    }
}
