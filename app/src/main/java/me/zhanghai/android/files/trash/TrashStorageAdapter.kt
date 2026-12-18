/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TrashStorageItemBinding
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.layoutInflater

class TrashStorageAdapter(
    private val onClick: (TrashLocations.TrashStorage) -> Unit
) : SimpleAdapter<TrashStorageAdapter.Item, TrashStorageAdapter.ViewHolder>() {
    class Item(val storage: TrashLocations.TrashStorage, val count: Int)

    override val hasStableIds: Boolean
        get() = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(TrashStorageItemBinding.inflate(parent.context.layoutInflater, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val binding = holder.binding
        val context = binding.root.context
        binding.nameText.text = item.storage.name
        binding.countText.text =
            context.resources.getQuantityString(R.plurals.trash_storage_item_count_format, item.count, item.count)
        binding.root.contentDescription = context.getString(
            R.string.trash_storage_item_content_description_format, item.storage.name
        ) + ", " + binding.countText.text
        binding.root.setOnClickListener { onClick(item.storage) }
    }

    class ViewHolder(val binding: TrashStorageItemBinding) : RecyclerView.ViewHolder(binding.root)
}
