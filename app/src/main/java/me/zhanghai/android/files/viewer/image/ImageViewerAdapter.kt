/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.net.Uri
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import coil.dispose
import coil.imageLoader
import coil.load
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView.DefaultOnImageEventListener
import com.davemorrissey.labs.subscaleview.decoder.ImageRegionDecoder
import java8.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.R
import me.zhanghai.android.files.coil.fadeIn
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.ui.SimpleAdapter
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.fadeOutUnsafe
import me.zhanghai.android.files.util.layoutInflater
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.shortAnimTime
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.max

internal class ImageViewerAdapter(
    private val lifecycleOwner: LifecycleOwner,
    private val listener: (View) -> Unit,
    private val preloadGate: NeighborPreloadGate,
    private val newLargeImageDecoder: (Path) -> ImageRegionDecoder = { PathImageRegionDecoder(it) },
    private val largeImageDecodeTimeoutMillis: Long = LARGE_IMAGE_DECODE_TIMEOUT_MILLIS,
    internal val pageWindow: ViewerPageWindow = ViewerPageWindow(),
    private val readPriority: ViewerReadPriority = ViewerReadPriority.shared,
    private val loadTimeoutMillis: Long = LOAD_TIMEOUT_MILLIS,
    private val readImageInfo: suspend (Path) -> ImageInfo = {
        // The stream stops at its next read if the page left the window meanwhile.
        val load = imageInfoLoads.get()
        withContext(Dispatchers.IO) { it.loadImageInfo { stream -> load?.cancellable(stream) ?: stream } }
    }
) : SimpleAdapter<Path, ImageViewerAdapter.ViewHolder>() {
    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).hashCode().toLong()

    /** Pages whose last load failed, e.g. a neighbor preloaded while the share was offline. */
    private val failedPaths = mutableSetOf<Path>()

    /** Pages whose error page comes from the UI timeout while their load may still run. */
    private val timedOutPaths = mutableSetOf<Path>()

    /** Holders that show a page, also one that is not laid out yet. */
    private val boundHolders = mutableSetOf<ViewHolder>()

    private var recyclerView: RecyclerView? = null


    private fun isSelectedPage(path: Path): Boolean = readPriority.isCurrent(path)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
        readPriority.window = pageWindow
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
        if (readPriority.window === pageWindow) {
            readPriority.window = null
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
        if (path !in failedPaths) {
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
        if (position != -1 && path in timedOutPaths && isLoadActive(path)) {
            // Only the UI timeout. The load is still running and an image that arrives later
            // replaces the error page, so it is not thrown away and started again.
            return
        }
        if (position != -1 && failedPaths.remove(path)) {
            timedOutPaths.remove(path)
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
        if (!reload && samePath && keepsItsLoad(holder, path)) {
            return
        }
        loadImage(holder, path)
    }

    /** The holder shows [path] and its load is running, shown, or waiting to enter the window. */
    private fun keepsItsLoad(holder: ViewHolder, path: Path): Boolean {
        val load = holder.load ?: return false
        if (holder.phase == LoadPhase.LOADED) {
            return true
        }
        if (holder.phase == LoadPhase.FAILED) {
            return false
        }
        // The flag alone does not count: a coroutine of an earlier bind may have set it.
        if (!load.isCancelled) {
            return true
        }
        // Cancelled because the page was outside the window. It is loaded again when the page
        // enters the window (see updateLoadsForWindow()).
        return !pageWindow.isInWindow(path)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)

        boundHolders.remove(holder)
        holder.boundPath = null

        holder.load?.cancel()
        holder.load = null
        holder.cancelledOutsideWindow = false
        holder.loadJob.cancel()
        holder.cancelLoadTimeout()
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
        holder.largeImageBind = null
        val binding = holder.binding
        binding.progress.hide()
        binding.image.dispose()
        binding.largeImage.setOnImageEventListener(null)
        binding.largeImage.recycle()
    }

    private fun loadImage(holder: ViewHolder, path: Path) {
        val binding = holder.binding
        failedPaths.remove(path)
        timedOutPaths.remove(path)
        holder.cancelLoadTimeout()
        holder.phase = LoadPhase.LOADING
        holder.loadStarted = false
        holder.cancelledOutsideWindow = false
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
        // A decoder of the previous image may still be reading its file. Its callbacks see that
        // this bind is not theirs any more.
        holder.load?.cancel()
        val bind = Any()
        holder.largeImageBind = bind
        val isCurrentBind = { holder.largeImageBind === bind }
        binding.image.dispose()
        binding.largeImage.setOnImageEventListener(null)
        binding.largeImage.recycle()
        binding.progress.show()
        // No fade here: a ViewPropertyAnimator marks the view as having transient state, and a
        // view that is not attached (e.g. bound by RecyclerView's prefetch) may not run the
        // animation for a while. RecyclerView does not recycle a holder with transient state, so
        // every prefetch would create a new holder, and each of them starts a load.
        binding.errorText.animate().cancel()
        binding.errorText.visibility = View.INVISIBLE
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
        val load = pageWindow.newLoad(path)
        holder.load = load
        val position = holder.bindingAdapterPosition
            .takeIf { it != RecyclerView.NO_POSITION }
            ?: list.indexOf(path).takeIf { it >= 0 }
        val timing = ViewerLoadTiming(
            path,
            preload = !isSelectedPage(path),
            loadId = load.id,
            holderId = holder.holderId,
            position = position
        )
        holder.timing = timing
        showCachedThumbnail(holder, path)
        holder.loadJob.launch(lifecycleOwner.lifecycleScope) {
            preloadGate.awaitLoad(path)
            if (load.isCancelled) {
                // Bound outside the window, e.g. prefetched. Loaded again when it enters it.
                holder.markCancelledOutsideWindow(load)
                timing.finish(ViewerLoadTiming.Result.CANCELLED)
                return@launch
            }
            timing.markStarted()
            // Counted from when the load may start, so a neighbor that waits for the selected
            // image is not reported as timed out before it has started. Every page that has
            // started is checked, also a neighbor: it may be selected while it loads, and then
            // its check shows the error page if it has stalled (see onPageSelected()).
            if (isCurrentBind()) {
                holder.loadStarted = true
                holder.checkedProgressBytes = timing.progressBytes
                scheduleLoadTimeout(holder, path, bind, loadTimeoutMillis)
            }
            val imageInfo = try {
                readImageInfoInTurn(path, timing, load).also {
                    timing.imageInfo = it
                    timing.markInfoRead()
                }
            } catch (e: Exception) {
                if (e is ViewerLoadCancelledException || load.isCancelled) {
                    // The page left the window. Loaded again when it enters it.
                    holder.markCancelledOutsideWindow(load)
                    timing.finish(ViewerLoadTiming.Result.CANCELLED, e)
                    return@launch
                }
                if (e is CancellationException && (!isActive || !isCurrentBind())) {
                    // Recycled or bound to another image. Its views belong to the new bind.
                    timing.finish(ViewerLoadTiming.Result.CANCELLED, e)
                    throw e
                }
                // Includes a CancellationException from the read itself, which must not leave
                // the page loading forever and its neighbors waiting.
                e.logFailure(TAG, "Cannot read the image info of $path")
                showError(holder, binding, path, e)
                holder.cancelLoadTimeout()
                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, e)
                preloadGate.onPageLoaded(path)
                return@launch
            }
            loadImageWithInfo(holder, path, imageInfo, bind, isCurrentBind, timing, load)
        }
    }

    /**
     * Shows the file list's thumbnail of [path], if it is in Coil's memory cache, while the page
     * waits for its image info. The image info is read from the share, and on a remote share that
     * read waits for its viewer turn behind pages the user has swiped past. Before that the
     * thumbnail can be shown without any read, so the page does not stay black with the spinner.
     * The normal view later gets the same thumbnail as Coil's placeholder, and the large image
     * view is transparent until its preview or base layer is ready, so the thumbnail stays in
     * sight until the image is there.
     */
    private fun showCachedThumbnail(holder: ViewHolder, path: Path) {
        val binding = holder.binding
        holder.earlyThumbnail = null
        binding.image.setImageDrawable(null)
        val thumbnail = ThumbnailPlaceholder.cachedThumbnail(
            binding.root.context.imageLoader.memoryCache, path
        ) ?: return
        holder.earlyThumbnail = thumbnail
        binding.image.setImageBitmap(thumbnail.bitmap)
        binding.image.isVisible = true
        holder.phase = LoadPhase.PREVIEW
        holder.timing?.markPreviewShown()
    }

    /**
     * Reads the image info of [path]. For a remote file this takes a turn of [readPriority], so
     * the selected image reads before pages the user has swiped past that are still reading. The
     * turn ends with this read: Coil and the large image decoder take their own turns for their
     * reads, so a page that is only decoding in memory never keeps the selected image waiting.
     */
    private suspend fun readImageInfoInTurn(
        path: Path,
        timing: ViewerLoadTiming,
        load: ViewerPageWindow.Load
    ): ImageInfo {
        load.checkCancelled()
        if (!path.isRemotePathSafe) {
            return withImageInfoLoad(load) { readImageInfo(path) }
        }
        val waitStart = System.nanoTime()
        val turn = readPriority.acquire(path, load)
        timing.addTurnWait(System.nanoTime() - waitStart)
        return try {
            withImageInfoLoad(load) { readImageInfo(path) }
        } finally {
            readPriority.release(turn)
        }
    }

    /**
     * Runs [block] with [load] as the window load of the default image info read, whose stream
     * then stops once the page left the window. The default read captures it on this thread
     * before it moves to the IO dispatcher.
     */
    private suspend fun <T> withImageInfoLoad(load: ViewerPageWindow.Load, block: suspend () -> T): T {
        val previous = imageInfoLoads.get()
        imageInfoLoads.set(load)
        try {
            return block()
        } finally {
            imageInfoLoads.set(previous)
        }
    }

    private suspend fun loadImageWithInfo(
        holder: ViewHolder,
        path: Path,
        imageInfo: ImageInfo,
        bind: Any,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming,
        load: ViewerPageWindow.Load
    ) {
        if (!imageInfo.shouldUseLargeImageView) {
            loadNormalImage(holder, path, imageInfo, isCurrentBind, timing, load)
        } else {
            loadLargeImage(holder, path, imageInfo, bind)
        }
    }

    /**
     * Shows [path] with Coil. Coil disposes a view's request when the view is detached from the
     * window and starts it again when the view is attached. A page that leaves the screen while
     * it loads, e.g. one in RecyclerView's view cache, is therefore cancelled, and if it comes
     * back without being bound again nothing would end its loading indicator. When the request of
     * the current bind is cancelled and its view is still attached, it is started again here.
     */
    private suspend fun loadNormalImage(
        holder: ViewHolder,
        path: Path,
        imageInfo: ImageInfo,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming,
        load: ViewerPageWindow.Load
    ) {
        val binding = holder.binding
        // Completed when Coil ends this bind with the image or an error. The load job of the
        // holder waits for it, so a Coil load that is still running counts as active, like the
        // large image load, and a tap on the timeout error page does not start it again.
        val coilEnded = CompletableDeferred<Unit>()
        val memoryCache = binding.root.context.imageLoader.memoryCache
        val exactKey = ThumbnailPlaceholder.memoryCacheKey(path, imageInfo.attributes)
        // The attributes read now may differ from those the file list stored its thumbnail
        // under. Then the thumbnail shown from the bind on is used, so Coil does not replace it
        // with its transparent placeholder.
        val placeholderKey = if (memoryCache?.get(exactKey) != null) {
            exactKey
        } else {
            holder.earlyThumbnail?.key?.takeIf { memoryCache?.get(it) != null }
        }
        if (placeholderKey != null) {
            // The thumbnail of the file list is shown as a placeholder while the full image
            // loads. A stall must not cover it.
            holder.phase = LoadPhase.PREVIEW
            holder.cancelLoadTimeout()
        }
        var restarts = 0
        fun start() {
            binding.image.apply {
                isVisible = true
                load(path to imageInfo.attributes) {
                    fullImage(path, imageInfo.attributes, timing, load)
                    fadeIn(context.shortAnimTime)
                    // After fadeIn(), which sets a transparent placeholder. The placeholder
                    // memory cache key wins over it if its thumbnail is still cached.
                    if (placeholderKey != null) {
                        placeholderMemoryCacheKey(placeholderKey)
                    } else {
                        holder.earlyThumbnail?.let { placeholder(it.bitmap.toDrawable(resources)) }
                    }
                    listener(
                        onSuccess = { _, _ ->
                            if (isCurrentBind()) {
                                showLoaded(holder, binding.image, binding, path)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.OK)
                                preloadGate.onPageLoaded(path)
                                coilEnded.complete(Unit)
                            }
                        },
                        onError = { _, result ->
                            if (isCurrentBind() && !load.isCancelled) {
                                result.throwable.logFailure(TAG, "Cannot load $path")
                                showError(holder, binding, path, result.throwable)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, result.throwable)
                                preloadGate.onPageLoaded(path)
                                coilEnded.complete(Unit)
                            }
                        },
                        onCancel = { _ ->
                            if (isCurrentBind() && isAttachedToWindow && !load.isCancelled) {
                                if (restarts < MAX_CANCEL_RESTARTS) {
                                    restarts++
                                    post { if (isCurrentBind()) start() }
                                } else {
                                    val cancelled = CancellationException("Cancelled")
                                    showError(holder, binding, path, cancelled)
                                    holder.cancelLoadTimeout()
                                    holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED, cancelled)
                                    preloadGate.onPageLoaded(path)
                                    coilEnded.complete(Unit)
                                }
                            } else if (isCurrentBind()) {
                                // Detached before the request started. Coil starts it again when
                                // the view is attached, also without a new bind, so the load goes
                                // on. Only this bind being replaced or its holder recycled ends it.
                            }
                        }
                    )
                }
            }
        }
        // Coil disposes the request of a view that is detached, and starts it again when the
        // view is attached. If the view stays detached, e.g. it sits in RecyclerView's view
        // cache, or Coil does not start it again, nothing ends this bind and the load job waits
        // here for good. Then a tap on the timeout error page would not load the page again. A
        // page that stays detached for DETACHED_COIL_GRACE_MILLIS without ending ends this wait.
        // Coil still starts its request again when the view is attached, and its result is shown.
        val detachWatch = object : Runnable {
            override fun run() {
                if (coilEnded.isCompleted || !isCurrentBind()) {
                    return
                }
                if (binding.image.isAttachedToWindow) {
                    binding.image.postDelayed(this, DETACHED_COIL_GRACE_MILLIS)
                } else {
                    coilEnded.complete(Unit)
                }
            }
        }
        binding.image.postDelayed(detachWatch, DETACHED_COIL_GRACE_MILLIS)
        try {
            start()
            coilEnded.await()
        } catch (e: Exception) {
            if (e is CancellationException) {
                throw e
            }
            // start() failed before Coil could call a listener.
            if (isCurrentBind()) {
                e.logFailure(TAG, "Cannot load $path")
                showError(holder, binding, path, e)
                holder.cancelLoadTimeout()
                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, e)
                preloadGate.onPageLoaded(path)
            }
        } finally {
            binding.image.removeCallbacks(detachWatch)
        }
    }

    /**
     * Ends in the image or the error page, never in a spinner that stays: the view reports a tile
     * it cannot decode only as a tile error, and without its base layer it never calls onReady()
     * or onImageLoaded(). A decoder that does not return at all is given up on after
     * [largeImageDecodeTimeoutMillis], counted from the first tile so that reading the file over
     * the network is not part of it.
     */
    private suspend fun loadLargeImage(
        holder: ViewHolder,
        path: Path,
        imageInfo: ImageInfo,
        // The bind of loadImage(). Reading holder.largeImageBind here would be wrong: the image
        // info was read in between, and a rebind in the meantime has replaced it.
        bind: Any?
    ) {
        val binding = holder.binding
        val isCurrent = { holder.largeImageBind === bind }
        val decodeStarted = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var loaded = false
        var hasPreview = false
        fun fail(e: Exception) {
            if (!finished.complete(Unit)) {
                return
            }
            if (!isCurrent()) {
                // Bound to another image, recycled, or cancelled outside the window.
                return
            }
            e.logFailure(TAG, "Cannot load $path")
            // Not recycled here: the view's recycle() waits for a tile that is being decoded,
            // which after a timeout may never return. Recycling the holder does it.
            binding.largeImage.setOnImageEventListener(null)
            showError(holder, binding, path, e)
            holder.cancelLoadTimeout()
            holder.timing?.finish(
                if (e is TimeoutException) {
                    ViewerLoadTiming.Result.TIMEOUT
                } else {
                    ViewerLoadTiming.Result.ERROR
                },
                e
            )
            preloadGate.onPageLoaded(path)
        }
        if (!isCurrent()) {
            // Bound to another image or recycled while the image info was read.
            holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
            return
        }
        binding.largeImage.apply {
            setDoubleTapZoomDuration(300)
            // ORIENTATION_USE_EXIF only works for file URIs, and the view cannot mirror.
            orientation = imageInfo.largeImageOrientation.rotation
            scaleX = if (imageInfo.largeImageOrientation.isMirrored) -1f else 1f
            // Otherwise OnImageEventListener.onReady() is never called.
            isVisible = true
            alpha = 0f
            setOnImageEventListener(object : DefaultOnImageEventListener() {
                // Called once the view knows the image size and has something to draw: the
                // preview, if there is one, otherwise the base layer.
                override fun onReady() {
                    setDoubleTapZoomScale(binding.largeImage.cropScale)
                    binding.largeImage.fadeInUnsafe(true)
                    // Only a preview counts here. Without one, onImageLoaded() ends the load.
                    if (isCurrent() && hasPreview) {
                        holder.phase = LoadPhase.PREVIEW
                        holder.cancelLoadTimeout()
                    }
                }

                override fun onImageLoaded() {
                    if (!finished.complete(Unit)) {
                        return
                    }
                    loaded = true
                    showLoaded(holder, binding.largeImage, binding, path, large = true)
                    holder.cancelLoadTimeout()
                    holder.timing?.finish(ViewerLoadTiming.Result.OK)
                    preloadGate.onPageLoaded(path)
                }

                override fun onImageLoadError(e: Exception) {
                    if (e is StaleDecoderException) {
                        // The previous image's decoder. This image's own is still coming.
                        return
                    }
                    fail(e)
                }

                override fun onTileLoadError(e: Exception) {
                    if (e is StaleDecoderException) {
                        // The previous image's decoder was handed over right after this bind.
                        // Start again, so the view gets a decoder of this image.
                        if (isCurrent()) {
                            loadImage(holder, path)
                        }
                        return
                    }
                    if (loaded) {
                        // A tile for zooming in. The image itself is shown.
                        e.logFailure(TAG, "Cannot load a tile of $path")
                        return
                    }
                    // A tile of the base layer, e.g. a HEIC the system decoder does not support.
                    fail(e)
                }
            })
            // Not our file provider's URI: see PathImageRegionDecoder. The view needs a URI,
            // and the decoder ignores it. The base layer, though, is loaded by the view's
            // bitmap decoder, which opens that URI. Give it a decoder that reads the path.
            setBitmapDecoderFactory {
                PathImageBitmapDecoder(path, isCurrent = isCurrent).also {
                    it.timing = holder.timing
                    it.load = holder.load
                }
            }
            setRegionDecoderFactory {
                CurrentBindDecoder(
                    FirstTileListeningDecoder(
                        newLargeImageDecoder(path).also {
                            (it as? PathImageRegionDecoder)?.apply {
                                timing = holder.timing
                                this.isCurrent = isCurrent
                                load = holder.load
                            }
                        }
                    ) {
                        decodeStarted.complete(Unit)
                    },
                    isCurrent
                )
            }
            val imageSource = ImageSource.uri(LARGE_IMAGE_URI)
            val previewSource = binding.largeImagePreview(path, imageInfo)
            hasPreview = previewSource != null
            if (previewSource != null) {
                // A preview needs the dimensions of the image.
                imageSource.dimensions(imageInfo.width, imageInfo.height)
                // The preview is shown while the base layer loads. A stall must not cover it.
                holder.phase = LoadPhase.PREVIEW
                holder.cancelLoadTimeout()
            }
            setImageRestoringSavedState(imageSource, previewSource)
        }
        // Not drawn yet, e.g. a neighbor off screen, is not a decoder that hangs.
        select {
            decodeStarted.onAwait {}
            finished.onAwait {}
        }
        if (finished.isCompleted) {
            return
        }
        withTimeoutOrNull(largeImageDecodeTimeoutMillis) { finished.await() } ?: fail(
            TimeoutException(
                "Decoding $path took longer than $largeImageDecodeTimeoutMillis ms"
            )
        )
    }

    private fun ImageViewerItemBinding.largeImagePreview(
        path: Path,
        imageInfo: ImageInfo
    ): ImageSource? {
        val key = ThumbnailPlaceholder.memoryCacheKey(path, imageInfo.attributes)
        val cached = root.context.imageLoader.memoryCache?.get(key)?.bitmap ?: return null
        return try {
            val preview = ThumbnailPlaceholder.toStoredOrientation(
                cached, imageInfo.largeImageOrientation
            )
            // The view recycles a bitmap it was given, but the memory cache owns the cached one.
            if (preview === cached) {
                ImageSource.cachedBitmap(preview)
            } else {
                ImageSource.bitmap(preview)
            }
        } catch (e: Exception) {
            // Only a placeholder.
            e.logFailure(TAG, "Cannot use the thumbnail of $path as a preview")
            null
        }
    }

    private val SubsamplingScaleImageView.cropScale: Float
        get() {
            val viewWidth = (width - paddingLeft - paddingRight)
            val viewHeight = (height - paddingTop - paddingBottom)
            val orientation = appliedOrientation
            val rotated90Or270 = orientation == SubsamplingScaleImageView.ORIENTATION_90
                || orientation == SubsamplingScaleImageView.ORIENTATION_270
            val imageWidth = if (rotated90Or270) sHeight else sWidth
            val imageHeight = if (rotated90Or270) sWidth else sHeight
            return max(viewWidth.toFloat() / imageWidth, viewHeight.toFloat() / imageHeight)
        }

    /**
     * The page shows its image. A load timeout may have shown the error page meanwhile, e.g. while
     * a remote read was slow. The image that arrived late replaces it.
     */
    private fun showLoaded(
        holder: ViewHolder,
        imageView: View,
        binding: ImageViewerItemBinding,
        path: Path,
        large: Boolean = false
    ) {
        failedPaths.remove(path)
        timedOutPaths.remove(path)
        holder.phase = LoadPhase.LOADED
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
    private fun showError(
        holder: ViewHolder,
        binding: ImageViewerItemBinding,
        path: Path,
        throwable: Throwable,
        keepLargeImageView: Boolean = false
    ) {
        failedPaths.add(path)
        holder.phase = LoadPhase.FAILED
        holder.cancelLoadTimeout()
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
        if (holder.largeImageBind !== bind || holder.phase != LoadPhase.LOADING) {
            return
        }
        val progress = holder.timing?.progressBytes ?: 0
        if (progress > holder.checkedProgressBytes) {
            holder.checkedProgressBytes = progress
            scheduleLoadTimeout(holder, path, bind, loadTimeoutMillis)
            return
        }
        if (!isSelectedPage(path)) {
            holder.timeoutPending = true
            return
        }
        showTimeout(holder, path)
    }

    private fun showTimeout(holder: ViewHolder, path: Path) {
        holder.timeoutPending = false
        timedOutPaths.add(path)
        holder.timing?.markTimeout()
        showError(
            holder, holder.binding, path,
            TimeoutException("Loading took longer than $loadTimeoutMillis ms"),
            keepLargeImageView = holder.binding.largeImage.isVisible
        )
        // The error page is a UI state. The load goes on.
        holder.phase = LoadPhase.LOADING
    }

    private fun scheduleLoadTimeout(holder: ViewHolder, path: Path, bind: Any, delay: Long) {
        holder.cancelLoadTimeout()
        holder.loadTimeout = Runnable { onLoadTimeout(holder, path, bind) }
            .also { holder.binding.root.postDelayed(it, delay) }
    }

    /**
     * The page at [position] is selected. A neighbor that started loading earlier and stalled
     * since gets the error page now, and one that is still loading is checked from now on.
     */
    fun onPageSelected(position: Int) {
        val path = list.getOrNull(position) ?: return
        pageWindow.setPages(list)
        pageWindow.onPageSelected(position)
        updateLoadsForWindow()
        val holder = boundHolders.firstOrNull { it.boundPath == path }
            ?: return
        if (holder.phase != LoadPhase.LOADING || !holder.loadStarted) {
            return
        }
        val bind = holder.largeImageBind ?: return
        if (holder.timeoutPending) {
            val progress = holder.timing?.progressBytes ?: 0
            if (progress > holder.checkedProgressBytes) {
                holder.checkedProgressBytes = progress
                holder.timeoutPending = false
                scheduleLoadTimeout(holder, path, bind, loadTimeoutMillis)
            } else {
                showTimeout(holder, path)
            }
        } else if (holder.loadTimeout == null) {
            scheduleLoadTimeout(holder, path, bind, loadTimeoutMillis)
        }
    }

    /**
     * After the selected page changed: a bound page outside the window stops loading, also one
     * in RecyclerView's view cache, which is not recycled. A page that entered the window and
     * was cancelled before loads again, unless it has its image already.
     */
    private fun updateLoadsForWindow() {
        for (holder in boundHolders.toList()) {
            val path = holder.boundPath ?: continue
            if (!pageWindow.isInWindow(path)) {
                cancelOutsideWindow(holder)
            } else if (holder.load?.isCancelled == true && holder.phase != LoadPhase.LOADED) {
                holder.cancelledOutsideWindow = false
                loadImage(holder, path)
            } else if (holder.cancelledOutsideWindow) {
                // Set by an earlier bind of this holder. The load of this bind is running.
                holder.cancelledOutsideWindow = false
            }
        }
    }

    private fun cancelOutsideWindow(holder: ViewHolder) {
        if (holder.phase == LoadPhase.LOADED || holder.cancelledOutsideWindow) {
            return
        }
        holder.cancelledOutsideWindow = true
        holder.load?.cancel()
        holder.loadJob.cancel()
        holder.cancelLoadTimeout()
        // Coil's request. The stream it reads stops at its next chunk through the window load.
        holder.binding.image.dispose()
        // The decoders of the large image view see that this bind is not theirs any more.
        holder.largeImageBind = null
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
    }

    private fun isLoadActive(path: Path): Boolean {
        val holder = boundHolders.firstOrNull { it.boundPath == path }
        return holder?.loadJob?.isActive == true && holder.phase == LoadPhase.LOADING
    }


    class ViewHolder(val binding: ImageViewerItemBinding) : RecyclerView.ViewHolder(binding.root) {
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

        internal var phase = LoadPhase.LOADING

        /** The neighbor preload gate let this load start. */
        internal var loadStarted = false

        /** Bytes read at the last stall check. */
        internal var checkedProgressBytes = 0L

        /** Stalled while it was a neighbor. Checked again when the page is selected. */
        internal var timeoutPending = false

        /** The path this holder shows. */
        internal var boundPath: Path? = null

        /** The window load of the current bind. Cancelled when the page leaves the window. */
        internal var load: ViewerPageWindow.Load? = null

        /** The load was cancelled because the page is outside the window. Loaded again in it. */
        internal var cancelledOutsideWindow = false

        /**
         * Marks the holder if [load] is still the load of its bind. A coroutine of an earlier bind
         * ends after the holder was bound again, and must not mark the new load as cancelled: the
         * next page selection would start the running load again.
         */
        internal fun markCancelledOutsideWindow(load: ViewerPageWindow.Load) {
            if (this.load === load) {
                cancelledOutsideWindow = true
            }
        }

        /**
         * The file list's thumbnail shown from the bind on, before the image info is read. Its key
         * is the placeholder of the Coil request.
         */
        internal var earlyThumbnail: ThumbnailPlaceholder.CachedThumbnail? = null

        internal fun cancelLoadTimeout() {
            loadTimeout?.let { binding.root.removeCallbacks(it) }
            loadTimeout = null
        }

        companion object {
            private val nextHolderId = AtomicInteger(1)
        }
    }

    companion object {
        private const val TAG = "ImageViewerAdapter"

        private val LARGE_IMAGE_URI: Uri = Uri.parse("mfx-large-image:")

        private val PAYLOAD_RELOAD = Any()

        /** Far longer than the base layer of a 100 MP JPEG takes on a slow phone. */
        private const val LARGE_IMAGE_DECODE_TIMEOUT_MILLIS = 30_000L

        /** A request that keeps being cancelled ends in the error page instead of a spinner. */
        private const val MAX_CANCEL_RESTARTS = 3

        /**
         * A page that has been loading for this long shows the error page with a retry. Longer
         * than a 200 KB JPEG takes over a slow WLAN, and shorter than the NFS RPC timeout of 30 s
         * that a hanging read waits for.
         */
        private const val LOAD_TIMEOUT_MILLIS = 15_000L

        /** How long a Coil load of a detached view may stay without ending its bind. */
        private const val DETACHED_COIL_GRACE_MILLIS = 15_000L

        /** The window load of the image info read that the default [readImageInfo] runs. */
        private val imageInfoLoads = ThreadLocal<ViewerPageWindow.Load?>()
    }

}

/** How far the load of a page is. Only [LOADING] can turn into the timeout error page. */
internal enum class LoadPhase { LOADING, PREVIEW, LOADED, FAILED }
