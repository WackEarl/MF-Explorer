/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.net.Uri
import android.view.View
import android.view.ViewGroup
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
import kotlin.math.max

internal class ImageViewerAdapter(
    private val lifecycleOwner: LifecycleOwner,
    private val listener: (View) -> Unit,
    private val preloadGate: NeighborPreloadGate,
    private val newLargeImageDecoder: (Path) -> ImageRegionDecoder = { PathImageRegionDecoder(it) },
    private val largeImageDecodeTimeoutMillis: Long = LARGE_IMAGE_DECODE_TIMEOUT_MILLIS,
    private val readPriority: ViewerReadPriority = ViewerReadPriority.shared,
    private val loadTimeoutMillis: Long = LOAD_TIMEOUT_MILLIS,
    private val readImageInfo: suspend (Path) -> ImageInfo = {
        withContext(Dispatchers.IO) { it.loadImageInfo() }
    }
) : SimpleAdapter<Path, ImageViewerAdapter.ViewHolder>() {
    override val hasStableIds: Boolean
        get() = true

    override fun getItemId(position: Int): Long = getItem(position).hashCode().toLong()

    /** Pages whose last load failed, e.g. a neighbor preloaded while the share was offline. */
    private val failedPaths = mutableSetOf<Path>()

    private var recyclerView: RecyclerView? = null


    private fun isSelectedPage(path: Path): Boolean = readPriority.isCurrent(path)

    override fun onAttachedToRecyclerView(recyclerView: RecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: RecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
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
        if (position != -1 && failedPaths.remove(path)) {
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
        val path = getItem(position)
        val binding = holder.binding
        binding.image.setOnPhotoTapListener { view, _, _ -> listener(view) }
        binding.largeImage.setOnClickListener(listener)
        loadImage(holder, path)
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)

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
        holder.cancelLoadTimeout()
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
        // A decoder of the previous image may still be reading its file. Its callbacks see that
        // this bind is not theirs any more.
        val bind = Any()
        holder.largeImageBind = bind
        val isCurrentBind = { holder.largeImageBind === bind }
        binding.image.dispose()
        binding.largeImage.setOnImageEventListener(null)
        binding.largeImage.recycle()
        binding.progress.show()
        binding.errorText.fadeOutUnsafe()
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
        val timing = ViewerLoadTiming(path, preload = !isSelectedPage(path))
        holder.timing = timing
        holder.loadJob.launch(lifecycleOwner.lifecycleScope) {
            preloadGate.awaitLoad(path)
            timing.markStarted()
            // Counted from when the load may start, so a neighbor that waits for the selected
            // image is not reported as timed out before it has started. A neighbor does not get
            // it: its spinner is off screen, and the gate has it wait for the selected image.
            if (isCurrentBind() && isSelectedPage(path)) {
                holder.loadTimeout = Runnable { onLoadTimeout(holder, path, bind) }
                    .also { binding.root.postDelayed(it, loadTimeoutMillis) }
            }
            val imageInfo = try {
                readImageInfoInTurn(path, timing).also {
                    timing.imageInfo = it
                    timing.markInfoRead()
                }
            } catch (e: Exception) {
                if (e is CancellationException && (!isActive || !isCurrentBind())) {
                    // Recycled or bound to another image. Its views belong to the new bind.
                    timing.finish(ViewerLoadTiming.Result.CANCELLED, e)
                    throw e
                }
                // Includes a CancellationException from the read itself, which must not leave
                // the page loading forever and its neighbors waiting.
                e.logFailure(TAG, "Cannot read the image info of $path")
                showError(binding, path, e)
                holder.cancelLoadTimeout()
                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, e)
                preloadGate.onPageLoaded(path)
                return@launch
            }
            loadImageWithInfo(holder, path, imageInfo, bind, isCurrentBind, timing)
        }
    }

    /**
     * Reads the image info of [path]. For a remote file this takes a turn of [readPriority], so
     * the selected image reads before pages the user has swiped past that are still reading. The
     * turn ends with this read: Coil and the large image decoder take their own turns for their
     * reads, so a page that is only decoding in memory never keeps the selected image waiting.
     */
    private suspend fun readImageInfoInTurn(path: Path, timing: ViewerLoadTiming): ImageInfo {
        if (!path.isRemotePathSafe) {
            return readImageInfo(path)
        }
        val waitStart = System.nanoTime()
        val turn = readPriority.acquire(path)
        timing.addTurnWait(System.nanoTime() - waitStart)
        return try {
            readImageInfo(path)
        } finally {
            readPriority.release(turn)
        }
    }

    private suspend fun loadImageWithInfo(
        holder: ViewHolder,
        path: Path,
        imageInfo: ImageInfo,
        bind: Any,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming
    ) {
        val binding = holder.binding
        if (!imageInfo.shouldUseLargeImageView) {
            loadNormalImage(holder, path, imageInfo, isCurrentBind, timing)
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
    private fun loadNormalImage(
        holder: ViewHolder,
        path: Path,
        imageInfo: ImageInfo,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming
    ) {
        val binding = holder.binding
        var restarts = 0
        fun start() {
            binding.image.apply {
                isVisible = true
                load(path to imageInfo.attributes) {
                    fullImage(path, imageInfo.attributes, timing)
                    fadeIn(context.shortAnimTime)
                    listener(
                        onSuccess = { _, _ ->
                            if (isCurrentBind()) {
                                showLoaded(binding.image, binding, path)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.OK)
                                preloadGate.onPageLoaded(path)
                            }
                        },
                        onError = { _, result ->
                            if (isCurrentBind()) {
                                result.throwable.logFailure(TAG, "Cannot load $path")
                                showError(binding, path, result.throwable)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, result.throwable)
                                preloadGate.onPageLoaded(path)
                            }
                        },
                        onCancel = { _ ->
                            if (isCurrentBind() && isAttachedToWindow) {
                                if (restarts < MAX_CANCEL_RESTARTS) {
                                    restarts++
                                    post { if (isCurrentBind()) start() }
                                } else {
                                    val cancelled = CancellationException("Cancelled")
                                    showError(binding, path, cancelled)
                                    holder.cancelLoadTimeout()
                                    holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED, cancelled)
                                    preloadGate.onPageLoaded(path)
                                }
                            }
                        }
                    )
                }
            }
        }
        start()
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
        fun fail(e: Exception) {
            if (!finished.complete(Unit)) {
                return
            }
            e.logFailure(TAG, "Cannot load $path")
            // Not recycled here: the view's recycle() waits for a tile that is being decoded,
            // which after a timeout may never return. Recycling the holder does it.
            binding.largeImage.setOnImageEventListener(null)
            showError(binding, path, e)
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
                // With a preview this comes before the full image has loaded.
                override fun onReady() {
                    setDoubleTapZoomScale(binding.largeImage.cropScale)
                    binding.largeImage.fadeInUnsafe(true)
                }

                override fun onImageLoaded() {
                    if (!finished.complete(Unit)) {
                        return
                    }
                    loaded = true
                    showLoaded(binding.largeImage, binding, path, large = true)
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
                    it.timing = holder.timing?.takeIf { timing -> timing.isEnabled }
                }
            }
            setRegionDecoderFactory {
                CurrentBindDecoder(
                    FirstTileListeningDecoder(
                        newLargeImageDecoder(path).also {
                            (it as? PathImageRegionDecoder)?.timing =
                                holder.timing?.takeIf { timing -> timing.isEnabled }
                        }
                    ) {
                        decodeStarted.complete(Unit)
                    },
                    isCurrent
                )
            }
            val imageSource = ImageSource.uri(LARGE_IMAGE_URI)
            val previewSource = binding.largeImagePreview(path, imageInfo)
            if (previewSource != null) {
                // A preview needs the dimensions of the image.
                imageSource.dimensions(imageInfo.width, imageInfo.height)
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
        imageView: View,
        binding: ImageViewerItemBinding,
        path: Path,
        large: Boolean = false
    ) {
        failedPaths.remove(path)
        binding.progress.hide()
        binding.errorText.fadeOutUnsafe(gone = true)
        imageView.isVisible = true
        (if (large) binding.image else binding.largeImage).isVisible = false
    }

    /**
     * Shows the error page. Tapping it loads the page again, so a page that timed out or failed
     * can be retried without swiping away and back.
     */
    private fun showError(binding: ImageViewerItemBinding, path: Path, throwable: Throwable) {
        failedPaths.add(path)
        binding.progress.hide()
        binding.errorText.text = throwable.toImageErrorMessage(binding.root.context) +
            "\n" + binding.root.context.getString(R.string.image_viewer_error_retry)
        binding.errorText.fadeInUnsafe(true)
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
    }

    /**
     * The page has shown its loading indicator for [loadTimeoutMillis]. It shows the error page
     * with a retry instead of a spinner that stays, e.g. while a remote read hangs. The load
     * itself goes on, and an image that arrives later replaces the error page.
     */
    private fun onLoadTimeout(holder: ViewHolder, path: Path, bind: Any) {
        holder.loadTimeout = null
        if (holder.largeImageBind !== bind) {
            return
        }
        val binding = holder.binding
        holder.timing?.markTimeout()
        showError(
            binding, path,
            TimeoutException("Loading took longer than $loadTimeoutMillis ms")
        )
    }

    class ViewHolder(val binding: ImageViewerItemBinding) : RecyclerView.ViewHolder(binding.root) {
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

        internal fun cancelLoadTimeout() {
            loadTimeout?.let { binding.root.removeCallbacks(it) }
            loadTimeout = null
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
    }

}
