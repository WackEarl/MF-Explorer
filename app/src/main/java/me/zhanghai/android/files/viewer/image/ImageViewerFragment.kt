/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.doOnPreDraw
import androidx.fragment.app.Fragment
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import androidx.viewpager2.widget.ViewPager2
import dev.chrisbanes.insetter.applySystemWindowInsetsToPadding
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.parcelize.Parcelize
import kotlinx.parcelize.WriteWith
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ImageViewerFragmentBinding
import me.zhanghai.android.files.file.fileProviderUri
import me.zhanghai.android.files.filejob.FileJobService
import me.zhanghai.android.files.trash.TrashMoveResults
import me.zhanghai.android.files.ui.DepthPageTransformer
import me.zhanghai.android.files.util.ParcelableArgs
import me.zhanghai.android.files.util.ParcelableListParceler
import me.zhanghai.android.files.util.ParcelableState
import me.zhanghai.android.files.util.args
import me.zhanghai.android.files.util.createSendImageIntent
import me.zhanghai.android.files.util.extraPath
import me.zhanghai.android.files.util.extraPathList
import me.zhanghai.android.files.util.finish
import me.zhanghai.android.files.util.getState
import me.zhanghai.android.files.util.mediumAnimTime
import me.zhanghai.android.files.util.putState
import me.zhanghai.android.files.util.showToast
import me.zhanghai.android.files.util.startActivitySafe
import me.zhanghai.android.files.util.withChooser
import me.zhanghai.android.systemuihelper.SystemUiHelper

class ImageViewerFragment : Fragment(), ConfirmDeleteDialogFragment.Listener {
    private val args by args<Args>()
    private val argsPaths by lazy { args.intent.extraPathList }

    private lateinit var paths: MutableList<Path>

    private lateinit var binding: ImageViewerFragmentBinding

    private lateinit var systemUiHelper: SystemUiHelper

    private lateinit var adapter: ImageViewerAdapter

    private lateinit var neighborPreloadGate: NeighborPreloadGate

    private val deletingPaths = mutableSetOf<Path>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        paths = (savedInstanceState?.getState<State>()?.paths ?: argsPaths).toMutableList()
        savedInstanceState?.getState<State>()?.trashingPaths?.let {
            trashingPaths.addAll(it)
            deletingPaths.addAll(it)
            // The viewer may have been destroyed without being closed, for example when the
            // system ended the activity in the background. Keep waiting for these moves.
            for (path in it) {
                TrashMoveResults.expectAgain(path)
            }
        }

        setHasOptionsMenu(true)
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View =
        ImageViewerFragmentBinding.inflate(inflater, container, false)
            .also { binding = it }
            .root

    override fun onActivityCreated(savedInstanceState: Bundle?) {
        super.onActivityCreated(savedInstanceState)

        if (paths.isEmpty()) {
            // TODO: Show a toast.
            finish()
            return
        }

        val activity = activity as AppCompatActivity
        activity.setSupportActionBar(binding.toolbar)
        activity.supportActionBar!!.setDisplayHomeAsUpEnabled(true)
        // Our app bar will draw the status bar background.
        activity.window.statusBarColor = Color.TRANSPARENT
        binding.appBarLayout.applySystemWindowInsetsToPadding(left = true, top = true, right = true)
        systemUiHelper = SystemUiHelper(
            activity, SystemUiHelper.LEVEL_IMMERSIVE, SystemUiHelper.FLAG_IMMERSIVE_STICKY
        ) { visible: Boolean ->
            binding.appBarLayout.animate()
                .alpha(if (visible) 1f else 0f)
                .translationY(if (visible) 0f else -binding.appBarLayout.bottom.toFloat())
                .setDuration(mediumAnimTime.toLong())
                .setInterpolator(FastOutSlowInInterpolator())
                .start()
        }
        // This will set up window flags.
        systemUiHelper.show()
        neighborPreloadGate = NeighborPreloadGate(paths.getOrNull(args.position))
        ViewerReadPriority.selectPage(paths.getOrNull(args.position))
        ViewerSwipeWindow.shared.setPages(paths)
        ViewerSwipeWindow.shared.onPageSelected(args.position)
        adapter = ImageViewerAdapter(
            viewLifecycleOwner, { systemUiHelper.toggle() }, neighborPreloadGate
        ).apply { replace(paths) }
        binding.viewPager.apply {
            // Holders can be prepared ahead; the gate suspends their loads until the current
            // image has loaded. This also covers RecyclerView's own prefetch.
            offscreenPageLimit = 1
            adapter = this@ImageViewerFragment.adapter
            // ViewPager saves its position and will restore it later.
            setCurrentItem(args.position, false)
            setPageTransformer(DepthPageTransformer)
            registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    neighborPreloadGate.onPageSelected(paths.getOrNull(position))
                    ViewerReadPriority.selectPage(paths.getOrNull(position))
                    this@ImageViewerFragment.adapter.onPageSelected(position)
                    this@ImageViewerFragment.adapter.reloadIfFailed(position)
                    // ViewPager2 selects the page from a scroll callback of its RecyclerView,
                    // which may run inside a layout pass. Changing the title or subtitle there
                    // makes the toolbar's TextViews call requestLayout() during layout, which
                    // logs "requestLayout() improperly called". Post it to the next frame.
                    binding.toolbar.post { if (view != null && paths.isNotEmpty()) updateTitle() }
                }
            })
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        // Going back does not recycle the pages: release their decoders and reads.
        if (::adapter.isInitialized) {
            adapter.releaseAll()
        }
    }

    override fun onViewStateRestored(savedInstanceState: Bundle?) {
        super.onViewStateRestored(savedInstanceState)

        if (paths.isEmpty()) {
            // We did finish the activity in onActivityCreated(), however we will still be called
            // here before the activity is actually finished.
            return
        }

        // The pager may have restored another page than the one it was opened with.
        neighborPreloadGate.onPageSelected(currentPath)
        ViewerReadPriority.selectPage(currentPath)
        adapter.onPageSelected(binding.viewPager.currentItem)
        updateTitle()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putState(State(paths, trashingPaths.toList()))
    }

    override fun onCreateOptionsMenu(menu: Menu, inflater: MenuInflater) {
        super.onCreateOptionsMenu(menu, inflater)

        inflater.inflate(R.menu.image_viewer, menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean =
        when (item.itemId) {
            R.id.action_delete -> {
                confirmDelete()
                true
            }
            R.id.action_share -> {
                share()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }

    private fun confirmDelete() {
        ConfirmDeleteDialogFragment.show(currentPath, this)
    }

    override fun delete(path: Path, permanently: Boolean) {
        // A second confirmation while the first delete still runs, or after it, would delete
        // twice and show an error for an image that is already gone.
        if (path !in paths || !deletingPaths.add(path)) {
            return
        }
        if (!permanently) {
            // Moving to the trash runs as a file job, which asks before deleting permanently
            // when the trash cannot be used. The image stays until the job has ended and the
            // file is really gone, so Skip on that question keeps it in the viewer.
            trashingPaths.add(path)
            TrashMoveResults.expect(path)
            FileJobService.moveToTrash(listOf(path), requireContext())
            return
        }
        viewLifecycleOwner.lifecycleScope.launch {
            val errorMessage = try {
                deleteImage(path)
            } finally {
                deletingPaths.remove(path)
            }
            if (errorMessage != null) {
                showToast(errorMessage)
                return@launch
            }
            onDeleted(path)
        }
    }

    private val trashingPaths = mutableSetOf<Path>()

    private val trashMoveListener: () -> Unit = { checkTrashedPaths() }

    private fun checkTrashedPaths() {
        val finished = trashingPaths.filter { TrashMoveResults.takeFinished(it) }
        if (finished.isEmpty()) {
            return
        }
        trashingPaths.removeAll(finished.toSet())
        // Checking a remote file is a network call, so it runs off the main thread.
        viewLifecycleOwner.lifecycleScope.launch {
            val gone = withContext(Dispatchers.IO) {
                finished.filter { shouldRemoveAfterTrashMove(true, it.existsForViewer()) }
            }
            deletingPaths.removeAll(finished.toSet())
            for (path in gone) {
                if (path in paths && view != null) {
                    onDeleted(path)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()

        TrashMoveResults.addListener(trashMoveListener)
        checkTrashedPaths()
    }

    override fun onStop() {
        super.onStop()

        TrashMoveResults.removeListener(trashMoveListener)
    }

    override fun onDestroy() {
        super.onDestroy()

        // A viewer that is only recreated keeps waiting; a viewer that is closed stops waiting,
        // so its results are not kept. When the system ends the activity in the background, it
        // is neither a configuration change nor finishing, and the viewer keeps waiting too.
        val activity = activity
        if (activity != null &&
            shouldForgetTrashMovesOnDestroy(activity.isFinishing, activity.isChangingConfigurations)
        ) {
            TrashMoveResults.forget(trashingPaths)
        }
    }

    private fun onDeleted(path: Path) {
        paths.removeAll(listOf(path))
        if (paths.isEmpty()) {
            finish()
            return
        }
        adapter.replace(paths)
        // ViewPager only asynchronously sets current item to 0, which isn't a desirable behavior
        // for us and will make updateTitle() crash for index out of bounds.
        if (binding.viewPager.currentItem > paths.lastIndex) {
            binding.viewPager.currentItem = paths.lastIndex
        }
        // Another image now sits at the current position without a page change.
        neighborPreloadGate.onPageSelected(currentPath)
        ViewerReadPriority.selectPage(currentPath)
        adapter.onPageSelected(binding.viewPager.currentItem)
        updateTitle()
        // Work around blank screen due to ViewPager2.PageTransformer not being called (and thus the
        // next item keeps its 0 alpha) when we have offscreenPageLimit = 1.
        binding.viewPager.doOnPreDraw { binding.viewPager.requestTransform() }
    }

    private fun updateTitle() {
        val path = currentPath
        requireActivity().title = path.fileName.toString()
        val size = paths.size
        binding.toolbar.subtitle = if (size > 1) {
            getString(
                R.string.image_viewer_subtitle_format, binding.viewPager.currentItem + 1, size
            )
        } else {
            null
        }
    }

    private fun share() {
        val path = currentPath
        val intent = path.fileProviderUri.createSendImageIntent()
            .apply { extraPath = path }
            .withChooser()
        startActivitySafe(intent)
    }

    private val currentPath: Path
        get() = paths[binding.viewPager.currentItem]

    @Parcelize
    class Args(val intent: Intent, val position: Int) : ParcelableArgs

    @Parcelize
    private class State(
        val paths: @WriteWith<ParcelableListParceler> List<Path>,
        val trashingPaths: @WriteWith<ParcelableListParceler> List<Path> = emptyList()
    ) : ParcelableState
}
