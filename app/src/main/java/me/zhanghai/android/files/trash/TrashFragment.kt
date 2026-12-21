/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.trash

import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.MenuProvider
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java8.nio.file.Path
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.TrashFragmentBinding
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.ui.ScrollingViewOnApplyWindowInsetsListener
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableParceler
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.createIntent
import me.zhanghai.android.files.util.fadeToVisibilityUnsafe
import me.zhanghai.android.files.util.putArgs
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.valueCompat

/**
 * Without arguments, lists the storages with their trash. With a storage, lists the items in the
 * trash of that storage, with restore, delete permanently and empty trash.
 */
class TrashFragment : Fragment() {
    private val args by args<Args>()

    private lateinit var binding: TrashFragmentBinding

    private var storageAdapter: TrashStorageAdapter? = null
    private var entryAdapter: TrashEntryAdapter? = null


    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        TrashFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val activity = requireActivity() as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        binding.recyclerView.layoutManager = LinearLayoutManager(activity)
        binding.recyclerView.setOnApplyWindowInsetsListener(
            ScrollingViewOnApplyWindowInsetsListener(binding.recyclerView)
        )
        if (args.root == null) {
            activity.supportActionBar!!.setTitle(R.string.trash_title)
            storageAdapter = TrashStorageAdapter { storage ->
                startActivitySafe(
                    TrashActivity::class.createIntent()
                        .putArgs(Args(storage.root, storage.name))
                )
            }
            binding.recyclerView.adapter = storageAdapter
        } else {
            activity.title = getString(R.string.trash_title) + " – " + args.name
            entryAdapter = TrashEntryAdapter(
                storageRoot = args.root!!,
                onRestore = { restore(listOf(it)) },
                onDelete = { confirmDelete(it) }
            )
            binding.recyclerView.adapter = entryAdapter
            activity.addMenuProvider(
                object : MenuProvider {
                    override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                        menuInflater.inflate(R.menu.trash, menu)
                    }

                    override fun onMenuItemSelected(menuItem: MenuItem): Boolean =
                        when (menuItem.itemId) {
                            R.id.action_empty_trash -> {
                                confirmEmpty()
                                true
                            }
                            else -> false
                        }
                },
                viewLifecycleOwner, Lifecycle.State.RESUMED
            )
        }
    }

    private val jobCompletionListener: () -> Unit = { reload() }

    override fun onResume() {
        super.onResume()

        TrashJobCompletions.addListener(jobCompletionListener)
        reload()
    }

    override fun onPause() {
        super.onPause()

        TrashJobCompletions.removeListener(jobCompletionListener)
    }

    private fun reload() {
        val root = args.root
        if (view == null) {
            return
        }
        // A newer reload replaces one that is still running, so the list always shows the
        // latest state.
        reloadJob?.cancel()
        reloadJob = viewLifecycleOwner.lifecycleScope.launch {
            if (root == null) {
                val context = context ?: return@launch
                val storages = withContext(Dispatchers.IO) {
                    TrashLocations.trashStorages(context).map { storage ->
                        val store = TrashStore(storage.root)
                        // A network root is emptied when its own view is opened, so the
                        // list of storages does not wait for it.
                        if (TrashLocations.isLocalRoot(storage.root)) {
                            store.autoEmpty(Settings.TRASH_AUTO_EMPTY_DAYS.valueCompat)
                        }
                        TrashStorageAdapter.Item(storage, store.list().size)
                    }
                }
                showStorages(storages)
            } else {
                val entries = withContext(Dispatchers.IO) {
                    val store = TrashStore(root)
                    // Auto-empty compares the stored deletion times with the current time, so
                    // items expire even if the app has not run for a long time.
                    store.autoEmpty(Settings.TRASH_AUTO_EMPTY_DAYS.valueCompat)
                    store.list()
                }
                showEntries(entries)
            }
        }
    }

    private var reloadJob: Job? = null

    private fun showStorages(storages: List<TrashStorageAdapter.Item>) {
        binding.progress.visibility = View.GONE
        binding.emptyView.setText(R.string.trash_no_storages)
        binding.emptyView.fadeToVisibilityUnsafe(storages.isEmpty())
        storageAdapter?.replace(storages)
    }

    private fun showEntries(entries: List<TrashEntry>) {
        binding.progress.visibility = View.GONE
        binding.emptyView.setText(R.string.trash_empty_view)
        binding.emptyView.fadeToVisibilityUnsafe(entries.isEmpty())
        entryAdapter?.replace(entries)
    }

    private fun restore(entries: List<TrashEntry>) {
        FileJobService.restoreFromTrash(
            args.root!!, entries.map { it.container }, requireContext()
        )
    }

    private fun confirmDelete(entry: TrashEntry) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(getString(R.string.trash_delete_permanently_confirm_message_format, entry.name))
            .setPositiveButton(R.string.trash_delete_permanently) { _, _ ->
                FileJobService.deleteFromTrash(args.root!!, listOf(entry.container), requireContext())
                    }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmEmpty() {
        if (entryAdapter?.list.isNullOrEmpty()) {
            return
        }
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(R.string.trash_empty_confirm_message)
            .setPositiveButton(R.string.trash_empty) { _, _ ->
                FileJobService.deleteFromTrash(args.root!!, null, requireContext())
                    }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @Parcelize
    class Args(
        val root: @WriteWith<ParcelableParceler> Path?,
        val name: String?
    ) : ParcelableArgs
}
