/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.text.format.DateUtils
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import java8.nio.file.Path
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TrashEntryItemBinding
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.layoutInflater

class TrashEntryAdapter(
    private val storageRoot: Path,
    private val onRestore: (TrashEntry) -> Unit,
    private val onDelete: (TrashEntry) -> Unit
) : SimpleAdapter<TrashEntry, TrashEntryAdapter.ViewHolder>() {
    override val hasStableIds: Boolean
        get() = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(TrashEntryItemBinding.inflate(parent.context.layoutInflater, parent, false))

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val entry = getItem(position)
        val binding = holder.binding
        val context = binding.root.context
        binding.nameText.text = entry.name
        val relative = entry.originalRelativePath
        binding.locationText.text = if (relative != null) {
            val parent = relative.substringBeforeLast('/', "")
            val location = if (parent.isEmpty()) {
                storageRoot.toString()
            } else {
                storageRoot.resolve(parent).toString()
            }
            context.getString(R.string.trash_original_location_format, location)
        } else {
            context.getString(R.string.trash_original_location_unknown)
        }
        binding.dateText.text = context.getString(
            R.string.trash_deleted_at_format,
            DateUtils.formatDateTime(
                context, entry.deletedAtMillis,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR
            )
        )
        binding.textLayout.contentDescription = listOf(
            entry.name, binding.locationText.text, binding.dateText.text
        ).joinToString(", ")
        binding.restoreButton.isEnabled = relative != null
        binding.restoreButton.alpha = if (relative != null) 1f else 0.38f
        binding.restoreButton.setOnClickListener { onRestore(entry) }
        binding.deleteButton.setOnClickListener { onDelete(entry) }
    }

    class ViewHolder(val binding: TrashEntryItemBinding) : RecyclerView.ViewHolder(binding.root)
}
