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

    private val executor = java.util.concurrent.Executors.newSingleThreadExecutor()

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

    override fun onResume() {
        super.onResume()

        reload()
    }

    override fun onDestroy() {
        super.onDestroy()

        executor.shutdownNow()
    }

    private fun reload() {
        val root = args.root
        if (executor.isShutdown) {
            return
        }
        executor.execute {
            if (root == null) {
                val context = context ?: return@execute
                val storages = TrashLocations.trashStorages(context).map { storage ->
                    val store = TrashStore(storage.root)
                    store.autoEmpty(Settings.TRASH_AUTO_EMPTY_DAYS.valueCompat)
                    TrashStorageAdapter.Item(storage, store.list().size)
                }
                post { showStorages(storages) }
            } else {
                val store = TrashStore(root)
                // Auto-empty compares the stored deletion times with the current time, so items
                // expire even if the app has not run for a long time.
                store.autoEmpty(Settings.TRASH_AUTO_EMPTY_DAYS.valueCompat)
                val entries = store.list()
                post { showEntries(entries) }
            }
        }
    }

    private fun post(action: () -> Unit) {
        view?.post {
            if (view != null) {
                action()
            }
        }
    }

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
        binding.recyclerView.postDelayed({ if (view != null) reload() }, RELOAD_DELAY_MILLIS)
    }

    private fun confirmDelete(entry: TrashEntry) {
        MaterialAlertDialogBuilder(requireContext())
            .setMessage(getString(R.string.trash_delete_permanently_confirm_message_format, entry.name))
            .setPositiveButton(R.string.trash_delete_permanently) { _, _ ->
                FileJobService.deleteFromTrash(args.root!!, listOf(entry.container), requireContext())
                binding.recyclerView.postDelayed({ if (view != null) reload() }, RELOAD_DELAY_MILLIS)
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
                binding.recyclerView.postDelayed({ if (view != null) reload() }, RELOAD_DELAY_MILLIS)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    @Parcelize
    class Args(
        val root: @WriteWith<ParcelableParceler> Path?,
        val name: String?
    ) : ParcelableArgs

    companion object {
        private const val RELOAD_DELAY_MILLIS = 1500L
    }
}
