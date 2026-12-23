/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.storage

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import com.h6ah4i.android.widget.advrecyclerview.draggable.DraggableItemAdapter
import com.h6ah4i.android.widget.advrecyclerview.draggable.ItemDraggableRange
import com.h6ah4i.android.widget.advrecyclerview.utils.AbstractDraggableItemViewHolder
import me.zhanghai.android.files.compat.foregroundCompat
import me.zhanghai.android.files.compat.isTransformedTouchPointInViewCompat
import me.zhanghai.android.files.databinding.StorageItemBinding
import me.zhanghai.android.files.databinding.StorageListNoticeItemBinding
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.layoutInflater

/**
 * The storages, preceded by a notice row while [isNoticeVisible]. The notice is part of the list,
 * so that it scrolls with it and the list keeps its own scrolling, which dragging relies on. It
 * can neither be dragged nor be dropped on: adapter positions count it, storage positions do not.
 */
@Suppress("TooManyFunctions")
class StorageListAdapter(
    private val listener: Listener
) : SimpleAdapter<Storage, StorageListAdapter.ViewHolder>(),
    DraggableItemAdapter<StorageListAdapter.ViewHolder> {
    override val hasStableIds: Boolean
        get() = true

    var isNoticeVisible: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override val headerCount: Int
        get() = if (isNoticeVisible) 1 else 0

    override fun getItemCount(): Int = super.getItemCount() + headerCount

    override fun getItemViewType(position: Int): Int =
        if (position < headerCount) VIEW_TYPE_NOTICE else VIEW_TYPE_STORAGE

    override fun getItemId(position: Int): Long =
        if (position < headerCount) NOTICE_ID else getItem(position - headerCount).id

    override fun getItemId(item: Storage): Long = item.id

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        if (viewType == VIEW_TYPE_NOTICE) {
            NoticeViewHolder(
                StorageListNoticeItemBinding.inflate(parent.context.layoutInflater, parent, false)
            )
        } else {
            StorageViewHolder(
                StorageItemBinding.inflate(parent.context.layoutInflater, parent, false)
            )
        }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        if (holder is NoticeViewHolder) {
            holder.binding.resetSecretsButton.setOnClickListener {
                listener.onResetStorageSecretsClicked()
            }
            return
        }
        holder as StorageViewHolder
        val storage = getItem(position - headerCount)
        val binding = holder.binding
        // Need to remove the ripple before it's drawn onto the bitmap for dragging.
        binding.root.foregroundCompat!!.mutate().setVisible(!holder.dragState.isActive, false)
        binding.root.setOnClickListener { listener.editStorage(storage) }
        binding.iconImage.setImageResource(storage.iconRes)
        binding.nameText.isActivated = storage.isVisible
        binding.nameText.text = storage.getName(binding.nameText.context)
        binding.descriptionText.text = if (storage.isSecretMissing) {
            binding.descriptionText.context.getString(
                R.string.storage_list_secret_missing, storage.description
            )
        } else {
            storage.description
        }
    }

    override fun onCheckCanStartDrag(holder: ViewHolder, position: Int, x: Int, y: Int): Boolean =
        holder is StorageViewHolder &&
            (holder.binding.root as ViewGroup).isTransformedTouchPointInViewCompat(
                x.toFloat(), y.toFloat(), holder.binding.dragHandleView, null
            )

    override fun onGetItemDraggableRange(holder: ViewHolder, position: Int): ItemDraggableRange =
        ItemDraggableRange(headerCount, itemCount - 1)

    override fun onCheckCanDrop(draggingPosition: Int, dropPosition: Int): Boolean =
        draggingPosition >= headerCount && dropPosition >= headerCount

    override fun onItemDragStarted(position: Int) {
        notifyDataSetChanged()
    }

    override fun onItemDragFinished(fromPosition: Int, toPosition: Int, result: Boolean) {
        notifyDataSetChanged()
    }

    override fun onMoveItem(fromPosition: Int, toPosition: Int) {
        if (fromPosition == toPosition) {
            return
        }
        listener.moveStorage(fromPosition - headerCount, toPosition - headerCount)
    }

    sealed class ViewHolder(itemView: View) : AbstractDraggableItemViewHolder(itemView)

    class StorageViewHolder(val binding: StorageItemBinding) : ViewHolder(binding.root)

    class NoticeViewHolder(val binding: StorageListNoticeItemBinding) : ViewHolder(binding.root)

    companion object {
        private const val VIEW_TYPE_STORAGE = 0
        private const val VIEW_TYPE_NOTICE = 1
        private const val NOTICE_ID = Long.MIN_VALUE
    }

    interface Listener {
        fun editStorage(storage: Storage)
        fun onResetStorageSecretsClicked()
        fun moveStorage(fromPosition: Int, toPosition: Int)
    }
}
