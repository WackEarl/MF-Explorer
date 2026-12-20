/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.load
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java8.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import me.zhanghai.android.files.R
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.layoutInflater
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

internal class ImageViewerAdapter(
    private val lifecycleOwner: LifecycleOwner,
    private val listener: (View) -> Unit,
    private val preloadGate: NeighborPreloadGate,
    private val newLargeImageDecoder: (Path) -> ImageRegionDecoder = { PathImageRegionDecoder(it) },
    private val largeImageDecodeTimeoutMillis: Long = LARGE_IMAGE_DECODE_TIMEOUT_MILLIS,
    private val readPriority: ViewerReadPriority = ViewerReadPriority.shared,
    internal val swipeWindow: ViewerSwipeWindow = ViewerSwipeWindow.shared,
    private val loadTimeoutMillis: Long = LOAD_TIMEOUT_MILLIS,
    private val storedThumbnails: StoredThumbnails = StoredThumbnails.Default,
    private val preloadInfoTimeoutMillis: Long = PRELOAD_INFO_TIMEOUT_MILLIS,
    private val readImageInfo: suspend (Path) -> ImageInfo = {
        // The stream is closed if the page leaves the window meanwhile.
        withContext(Dispatchers.IO) {
            it.loadImageInfo { stream -> swipeWindow.cancellable(stream, swipeWindow.readFor(it)) }
        }
    }
) : SimpleAdapter<Path, ImageViewerAdapter.ViewHolder>(), PageLoadViews {
    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).hashCode().toLong()

    override fun getItemId(item: Path): Long = item.hashCode().toLong()

    /** Failed and timed out pages, the stall checks and the swipe window of the loads. */
    private val loads = PageLoadController(
        isInWindow = swipeWindow::isInWindow, isSelected = ::isSelectedPage,
        usesReadTurn = readPriority::isHoldingOrWaiting
    )

    private val pageLoader = ImagePageLoader(
        lifecycleOwner, loads, this, preloadGate, newLargeImageDecoder,
        largeImageDecodeTimeoutMillis, readPriority, swipeWindow, storedThumbnails,
        preloadInfoTimeoutMillis, readImageInfo
    )

    /** Holders that show a page, also one that is not laid out yet. */
    private val boundHolders = mutableSetOf<ViewHolder>()

    private var recyclerView: RecyclerView? = null


    private fun isSelectedPage(path: Path): Boolean = readPriority.isCurrent(path)

    override fun positionOf(path: Path): Int = list.indexOf(path)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
        releaseAll()
    }

    /**
     * Releases the pages that are still bound, as [onViewRecycled] does. Leaving the viewer does
     * not recycle its holders, so without this the large image decoders were never recycled:
     * their reads stayed open, and the tiles line of the debug log, written on recycle, was
     * missing for a page that was zoomed before going back. A page released twice writes it
     * once, as the decoder hands its counts over and resets them.
     */
    fun releaseAll() {
        for (holder in boundHolders.toList()) {
            release(holder)
        }
    }

    /**
     * Loads the page at [position] again if its last load failed, so a page that is shown again
     * does not keep an error from an earlier attempt. Called when the page is selected.
     *
     * ViewPager2 selects a page from a scroll callback of its RecyclerView, where the adapter
     * must not change, so the reload is posted to the next frame.
     */
    fun reloadIfFailed(position: Int) {
        val path = list.getOrNull(position) ?: return
        onPageSelected(position)
        if (!loads.hasFailed(path)) {
            return
        }
        val recyclerView = recyclerView
        if (recyclerView == null) {
            reloadNowIfFailed(path)
        } else {
            recyclerView.post { reloadNowIfFailed(path) }
        }
    }

    private fun reloadNowIfFailed(path: Path) {
        // The list may have changed in the meantime, e.g. after a delete.
        val position = list.indexOf(path)
        if (position != -1 && loads.takeFailedForReload(path) { isLoadActive(path) }) {
            // A payload keeps the same holder instead of a change animation with a new one.
            notifyItemChanged(position, PAYLOAD_RELOAD)
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder =
        ViewHolder(ImageViewerItemBinding.inflate(parent.context.layoutInflater, parent, false))
            .also { holder ->
                holder.binding.errorText.setOnClickListener {
                    val position = holder.bindingAdapterPosition
                    if (position != RecyclerView.NO_POSITION) {
                        reloadIfFailed(position)
                    }
                }
            }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        bindPage(holder, position, reload = false)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int, payloads: MutableList<Any>) {
        bindPage(holder, position, reload = payloads.contains(PAYLOAD_RELOAD))
    }

    /**
     * RecyclerView binds a holder again for the page it already shows, e.g. after the data set
     * changed. That bind keeps the load of the page: starting it again would cancel the running
     * load, or throw away an image that is shown already. Only a reload that was asked for, e.g.
     * of a page whose last load failed, loads the page again.
     */
    private fun bindPage(holder: ViewHolder, position: Int, reload: Boolean) {
        val path = getItem(position)
        val binding = holder.binding
        binding.image.setOnPhotoTapListener { view, _, _ -> listener(view) }
        binding.largeImage.setOnClickListener(listener)
        boundHolders.add(holder)
        val samePath = holder.boundPath == path
        holder.boundPath = path
        if (!reload && samePath && loads.keepsItsLoad(holder, path)) {
            return
        }
        pageLoader.loadImage(holder, path)
    }

    override fun onViewAttachedToWindow(holder: ViewHolder) {
        super.onViewAttachedToWindow(holder)
        val path = holder.boundPath ?: return
        if (loads.needsLoadOnAttach(holder, boundHolders)) {
            pageLoader.loadImage(holder, path)
        }
    }

    override fun onFailedToRecycleView(holder: ViewHolder): Boolean {
        // A ViewPropertyAnimator (e.g. the error text fade on bind) marks the item as having
        // transient state. An unattached prefetch may not run that animation, so RecyclerView
        // would drop the holder instead of recycling it, and the next prefetch would create a
        // new holder that starts another load. Recycle it anyway.
        holder.binding.cancelAnimations(includingRoot = true)
        return true
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        release(holder)
    }

    private fun release(holder: ViewHolder) {
        boundHolders.remove(holder)
        holder.boundPath = null

        holder.loadJob.cancel()
        // Cancelling the coroutine does not end a read that is blocked on the share. Closing the
        // streams of the read does, so a recycled holder does not keep the connection busy.
        holder.read?.let { swipeWindow.endRead(it) }
        holder.read = null
        holder.cancelLoadTimeout()
        holder.timing?.markCancelReason(ViewerLoadTiming.CancelReason.RECYCLE)
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
        holder.largeImageBind = null
        val binding = holder.binding
        binding.progress.hide()
        binding.image.dispose()
        binding.largeImage.setOnImageEventListener(null)
        binding.largeImage.recycle()
    }

    /**
     * The page shows its image. A load timeout may have shown the error page meanwhile, e.g. while
     * a remote read was slow. The image that arrived late replaces it.
     */
    override fun showLoaded(holder: ViewHolder, imageView: View, path: Path, large: Boolean) {
        val binding = holder.binding
        loads.onLoaded(path, holder.load)
        holder.cancelLoadTimeout()
        binding.progress.hide()
        binding.errorText.fadeOutUnsafe(gone = true)
        imageView.isVisible = true
        (if (large) binding.image else binding.largeImage).isVisible = false
    }

    /**
     * Shows the error page. Tapping it loads the page again, so a page that timed out or failed
     * can be retried without swiping away and back.
     */
    override fun showError(holder: ViewHolder, path: Path, throwable: Throwable) {
        loads.onFailed(path, holder.load)
        holder.cancelLoadTimeout()
        showErrorPage(holder.binding, throwable, keepLargeImageView = false)
    }

    private fun showErrorPage(
        binding: ImageViewerItemBinding,
        throwable: Throwable,
        keepLargeImageView: Boolean
    ) {
        binding.progress.hide()
        binding.errorText.text = throwable.toImageErrorMessage(binding.root.context) +
            "\n" + binding.root.context.getString(R.string.image_viewer_error_retry)
        binding.errorText.bringToFront()
        binding.progress.bringToFront()
        binding.errorText.fadeInUnsafe(true)
        binding.image.isVisible = false
        // The large image view only decodes its tiles while it is laid out and drawn. Hiding it
        // would stop a load that is still running, and an image that arrives later could not
        // replace the error page. The view is transparent until it is ready, and the error text
        // is in front of it.
        if (!keepLargeImageView) {
            binding.largeImage.isVisible = false
        }
    }

    /**
     * Checks the load of [holder] after [loadTimeoutMillis]. A load that read more bytes since the
     * last check is not stalled and is checked again. A stalled load of the selected page shows
     * the error page, unless something of the image is already visible (a preview). A stalled
     * neighbor is only remembered, and checked again when it is selected.
     */
    private fun onLoadTimeout(holder: ViewHolder, path: Path, bind: Any) {
        holder.loadTimeout = null
        if (holder.largeImageBind !== bind) {
            return
        }
        val check = loads.onStallCheck(path, holder.load, holder.timing?.progressBytes ?: 0)
        applyStallCheck(holder, path, bind, check)
    }

    private fun applyStallCheck(holder: ViewHolder, path: Path, bind: Any, check: StallCheck) {
        when (check) {
            StallCheck.NONE -> {}
            StallCheck.CHECK_AGAIN -> scheduleLoadTimeout(holder, path, bind)
            StallCheck.TIME_OUT -> showTimeout(holder, path)
        }
    }

    private fun showTimeout(holder: ViewHolder, path: Path) {
        loads.onTimedOut(path, holder.load)
        holder.cancelLoadTimeout()
        holder.timing?.markTimeout()
        showErrorPage(
            holder.binding, TimeoutException("Loading took longer than $loadTimeoutMillis ms"),
            keepLargeImageView = holder.binding.largeImage.isVisible
        )
    }

    override fun scheduleLoadTimeout(holder: ViewHolder, path: Path, bind: Any) {
        holder.cancelLoadTimeout()
        holder.loadTimeout = Runnable { onLoadTimeout(holder, path, bind) }
            .also { holder.binding.root.postDelayed(it, loadTimeoutMillis) }
    }

    /**
     * The page at [position] is selected. A neighbor that started loading earlier and stalled
     * since gets the error page now, and one that is still loading is checked from now on.
     */
    fun onPageSelected(position: Int) {
        val path = list.getOrNull(position) ?: return
        swipeWindow.setPages(list)
        swipeWindow.onPageSelected(position)
        updateLoadsForWindow()
        // A neighbor that is still reading would keep the selected page waiting for its turn.
        for (neighbor in loads.loadsToYield(boundHolders, path)) {
            // Its timing line says cancel=yield: the read stopped and gave up its turn.
            neighbor.timing?.markCancelReason(ViewerLoadTiming.CancelReason.YIELD)
            pageLoader.loadImage(neighbor, neighbor.boundPath!!)
        }
        val holder = boundHolders.firstOrNull { it.boundPath == path }
            ?: return
        val bind = holder.largeImageBind ?: return
        val check = loads.onSelected(
            holder.load, holder.timing?.progressBytes ?: 0,
            hasScheduledCheck = holder.loadTimeout != null
        )
        applyStallCheck(holder, path, bind, check)
    }

    private fun updateLoadsForWindow() {
        for (holder in loads.updateForWindow(boundHolders, onCancel = ::stopLoadOutsideWindow)) {
            pageLoader.loadImage(holder, holder.boundPath!!)
        }
    }

    /** The page of [holder] left the window: its load stops until the page is back. */
    private fun stopLoadOutsideWindow(holder: ViewHolder) {
        holder.loadJob.cancel()
        holder.cancelLoadTimeout()
        holder.largeImageBind = null
        holder.timing?.markCancelReason(ViewerLoadTiming.CancelReason.WINDOW)
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
    }

    private fun isLoadActive(path: Path): Boolean {
        val holder = boundHolders.firstOrNull { it.boundPath == path }
        return holder?.loadJob?.isActive == true && holder.load.phase == LoadPhase.LOADING
    }


    class ViewHolder(val binding: ImageViewerItemBinding) :
        RecyclerView.ViewHolder(binding.root), LoadSlot {
        /** Short number of this holder, for the viewer debug log. Stable for the holder's life. */
        internal val holderId: Int = nextHolderId.getAndIncrement()

        internal val loadJob = BindJob()

        /**
         * Identifies the large image load of the current bind. Written on the main thread, read
         * by its decoder on the view's decoder threads.
         */
        @Volatile
        internal var largeImageBind: Any? = null

        /** Shows the error page if the load of the current bind takes too long. */
        internal var loadTimeout: Runnable? = null

        /** Timing of the load of the current bind, written to the debug log when it ends. */
        internal var timing: ViewerLoadTiming? = null

        /** The load state of the current bind, without the views. */
        override val load = PageLoadState()

        /** The path this holder shows. */
        override var boundPath: Path? = null

        /**
         * The file list's thumbnail shown from the bind on, before the image info is read. Its key
         * is the placeholder of the Coil request.
         */
        internal var earlyThumbnail: ThumbnailPlaceholder.CachedThumbnail? = null

        /** The window read of the current bind. Cancelled when the page leaves the window. */
        override var read: ViewerSwipeWindow.Read? = null

        /** The read was not started or was cancelled because the page is outside the window. */
        override var cancelledOutsideWindow = false

        override val isAttached: Boolean
            get() = itemView.isAttachedToWindow

        override val hasReadWholeFile: Boolean
            get() {
                val timing = timing ?: return false
                val size = timing.imageInfo?.let { runCatching { it.attributes.size() }.getOrNull() }
                    ?: return false
                return size > 0 && timing.progressBytes >= size
            }

        internal fun markCancelledOutsideWindow(read: ViewerSwipeWindow.Read?) {
            if (this.read === read) {
                cancelledOutsideWindow = true
            }
        }

        /** The error comes from this bind's read being cancelled because its page left the window. */
        internal fun isCancelledRead(error: Throwable?): Boolean {
            if (cancelledOutsideWindow) {
                return true
            }
            var e = error
            while (e != null) {
                if (e is ViewerReadCancelledException) {
                    return true
                }
                e = e.cause?.takeIf { it !== e }
            }
            return false
        }

        internal fun cancelLoadTimeout() {
            loadTimeout?.let { binding.root.removeCallbacks(it) }
            loadTimeout = null
        }

        companion object {
            private val nextHolderId = AtomicInteger(1)
        }
    }

    companion object {
        private val PAYLOAD_RELOAD = Any()

        /** Far longer than the base layer of a 100 MP JPEG takes on a slow phone. */
        private const val LARGE_IMAGE_DECODE_TIMEOUT_MILLIS = 30_000L

        /**
         * A page that has been loading for this long shows the error page with a retry. Longer
         * than a 200 KB JPEG takes over a slow WLAN, and shorter than the NFS RPC timeout of 30 s
         * that a hanging read waits for.
         */
        private const val LOAD_TIMEOUT_MILLIS = 15_000L

        /**
         * A page that is not selected gives up reading its image info after this long, counted
         * from when it holds the turn. Reading the start of an image takes milliseconds, so this
         * is a read that hangs on the share, well before the load timeout and the NFS RPC timeout.
         */
        private const val PRELOAD_INFO_TIMEOUT_MILLIS = 8_000L
    }

}
