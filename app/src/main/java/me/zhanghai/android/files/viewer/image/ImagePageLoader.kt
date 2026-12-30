/*
 * Copyright (c) 2019 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import android.net.Uri
import android.view.View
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
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.zhanghai.android.files.coil.fadeIn
import me.zhanghai.android.files.databinding.ImageViewerItemBinding
import me.zhanghai.android.files.util.fadeInUnsafe
import me.zhanghai.android.files.util.logFailure
import me.zhanghai.android.files.util.rethrowIfCancelled
import me.zhanghai.android.files.util.shortAnimTime
import java.util.concurrent.TimeoutException
import kotlin.math.max

private typealias Holder = ImageViewerAdapter.ViewHolder

/** What the page loader needs from the adapter that owns the views of the pages. */
internal interface PageLoadViews {
    /** The position of [path] in the viewer's list, or -1. */
    fun positionOf(path: Path): Int

    /** The page shows its image ([imageView] is the normal or the large image view). */
    fun showLoaded(holder: Holder, imageView: View, path: Path, large: Boolean = false)

    /** The page shows the error page for [throwable]. Tapping it loads the page again. */
    fun showError(holder: Holder, path: Path, throwable: Throwable)

    /** The stall check of the load of [bind] runs after the load timeout. */
    fun scheduleLoadTimeout(holder: Holder, path: Path, bind: Any)
}

/**
 * Loads the image of a viewer page into the views of its [ImageViewerAdapter.ViewHolder]: waits
 * for the window read and the neighbor preload gate, reads the image info, and shows the image
 * with Coil or, for a large one, the subsampling view. The adapter only binds and recycles the
 * holders; what the page looks like when it is loaded, failed or timed out is up to [views].
 */
internal class ImagePageLoader(
    private val lifecycleOwner: LifecycleOwner,
    private val loads: PageLoadController,
    private val views: PageLoadViews,
    private val preloadGate: NeighborPreloadGate,
    private val newLargeImageDecoder: (Path) -> ImageRegionDecoder,
    private val largeImageDecodeTimeoutMillis: Long,
    private val readPriority: ViewerReadPriority,
    private val swipeWindow: ViewerSwipeWindow,
    private val storedThumbnails: StoredThumbnails,
    private val preloadInfoTimeoutMillis: Long,
    private val readImageInfo: suspend (Path) -> ImageInfo
) {
    private fun isSelectedPage(path: Path): Boolean = readPriority.isCurrent(path)

    fun loadImage(holder: Holder, path: Path) {
        val binding = holder.binding
        loads.onLoadBegin(path, holder.load)
        holder.cancelLoadTimeout()
        holder.timing?.markCancelReason(ViewerLoadTiming.CancelReason.REBIND)
        holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED)
        // A decoder of the previous image may still be reading its file. Its callbacks see that
        // this bind is not theirs any more.
        val bind = Any()
        holder.largeImageBind = bind
        val isCurrentBind = { holder.largeImageBind === bind }
        binding.image.dispose()
        binding.largeImage.setOnImageEventListener(null)
        binding.largeImage.recycle()
        // An indicator that is on screen stays. show() would post its delay again, and hide() of
        // a visible indicator does not cancel that: a load that fails sooner would end in the
        // error page with the indicator drawn over it when the delay runs out.
        if (binding.progress.visibility != View.VISIBLE) {
            binding.progress.show()
        }
        // No fade here: a ViewPropertyAnimator marks the view as having transient state, and a
        // view that is not attached (e.g. bound by RecyclerView's prefetch) may not run the
        // animation for a while. RecyclerView does not recycle a holder with transient state, so
        // every prefetch would create a new holder, and each of them starts a load.
        binding.cancelAnimations()
        binding.errorText.visibility = View.INVISIBLE
        binding.image.isVisible = false
        binding.largeImage.isVisible = false
        val position = holder.bindingAdapterPosition
            .takeIf { it != RecyclerView.NO_POSITION }
            ?: views.positionOf(path).takeIf { it >= 0 }
        val timing = ViewerLoadTiming(
            path,
            preload = !isSelectedPage(path),
            isCurrent = { isSelectedPage(path) },
            selectedAt = { readPriority.selectedAt(path) },
            loadId = ViewerLoadIds.next(),
            holderId = holder.holderId,
            position = position
        )
        holder.timing = timing
        showCachedThumbnail(holder, path)
        val read = swipeWindow.newRead(path)
        holder.read?.let { swipeWindow.endRead(it) }
        holder.read = read
        if (read.isCancelled) {
            // Outside the window: no network read. The cached thumbnail, if there is one, is
            // already shown. Loaded again when the page enters the window.
            holder.cancelledOutsideWindow = true
            holder.loadJob.cancel()
            return
        }
        holder.cancelledOutsideWindow = false
        holder.loadJob.launch(lifecycleOwner.lifecycleScope) {
            if (holder.earlyThumbnail == null && path.isRemotePathSafe &&
                storedThumbnails.mayHave(path)) {
                showStoredThumbnail(holder, path, isCurrentBind)
            }
            preloadGate.awaitLoad(path)
            if (read.isCancelled) {
                holder.markCancelledOutsideWindow(read)
                timing.markCancelReason(ViewerLoadTiming.CancelReason.WINDOW)
                timing.finish(ViewerLoadTiming.Result.CANCELLED)
                return@launch
            }
            timing.markStarted()
            // Counted from when the load may start, so a neighbor that waits for the selected
            // image is not reported as timed out before it has started. Every page that has
            // started is checked, also a neighbor: it may be selected while it loads, and then
            // its check shows the error page if it has stalled (see onPageSelected()).
            if (isCurrentBind()) {
                holder.load.markStarted(timing.progressBytes)
                views.scheduleLoadTimeout(holder, path, bind)
            }
            val imageInfo = try {
                readImageInfoInTurn(path, timing, read).also {
                    timing.imageInfo = it
                    timing.markInfoRead()
                }
            } catch (e: Exception) {
                if (e is ViewerReadCancelledException || read.isCancelled) {
                    holder.markCancelledOutsideWindow(read)
                    timing.markCancelReason(ViewerLoadTiming.CancelReason.WINDOW)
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
                e.logFailure(TAG, "Cannot read the image info")
                views.showError(holder, path, e)
                holder.cancelLoadTimeout()
                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, e)
                preloadGate.onPageLoaded(path)
                return@launch
            }
            loadImageWithInfo(holder, path, imageInfo, bind, isCurrentBind, timing)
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
    private fun showCachedThumbnail(holder: Holder, path: Path) {
        val binding = holder.binding
        holder.earlyThumbnail = null
        binding.image.setImageDrawable(null)
        val thumbnail = ThumbnailPlaceholder.cachedThumbnail(
            binding.root.context.imageLoader.memoryCache, path
        ) ?: return
        showEarlyThumbnail(holder, thumbnail, ViewerLoadTiming.Placeholder.MEMORY)
    }

    /**
     * Shows the file list's thumbnail of the remote file [path] from Coil's disk cache, if it is
     * not in the memory cache any more. Reading the small stored copy takes a few milliseconds
     * and no read of the share, so the page shows the thumbnail instead of the spinner while it
     * waits for its turn.
     */
    private suspend fun showStoredThumbnail(
        holder: Holder,
        path: Path,
        isCurrentBind: () -> Boolean
    ) {
        val context = holder.binding.root.context
        val thumbnail = withContext(Dispatchers.IO) {
            try {
                storedThumbnails.read(context, path)
            } catch (e: Exception) {
                e.rethrowIfCancelled()
                // Only a placeholder.
                e.logFailure(TAG, "Cannot read the stored thumbnail")
                null
            }
        } ?: return
        // The image itself may have been shown meanwhile, e.g. from Coil's memory cache.
        if (!isCurrentBind() || holder.earlyThumbnail != null ||
            holder.load.phase != LoadPhase.LOADING) {
            return
        }
        showEarlyThumbnail(holder, thumbnail, ViewerLoadTiming.Placeholder.DISK)
    }

    private fun showEarlyThumbnail(
        holder: Holder,
        thumbnail: ThumbnailPlaceholder.CachedThumbnail,
        source: ViewerLoadTiming.Placeholder
    ) {
        val binding = holder.binding
        holder.earlyThumbnail = thumbnail
        binding.image.setImageBitmap(thumbnail.bitmap)
        binding.image.isVisible = true
        loads.onPreview(holder.load)
        holder.timing?.markPreviewShown(source)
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
        read: ViewerSwipeWindow.Read
    ): ImageInfo {
        read.checkCancelled()
        if (!path.isRemotePathSafe) {
            return readImageInfo(path)
        }
        val turn = readPriority.acquire(path, timing)
        return try {
            readImageInfoUnlessStuck(path, timing, read)
        } finally {
            readPriority.release(turn)
        }
    }

    /**
     * Reads the image info while holding the turn. A page that is not selected and has not got its
     * info after [preloadInfoTimeoutMillis] is given up on: its read is cancelled, which closes the
     * streams of the blocked read and gives the turn back, so a neighbor that hangs on the share
     * does not keep the selected page waiting for it. The page is cancelled like one that left the
     * window and loads again when it is selected (see [PageLoadController.updateForWindow]). The
     * time spent waiting for the turn is not counted: a queue behind other pages is not a hang.
     * The page that is selected when the time runs out, or is selected before, is not cut off; its
     * stall is dealt with by the load timeout of the adapter.
     */
    private suspend fun readImageInfoUnlessStuck(
        path: Path,
        timing: ViewerLoadTiming,
        read: ViewerSwipeWindow.Read
    ): ImageInfo = coroutineScope {
        val info = async { readImageInfo(path) }
        // Giving up waiting does not cancel the read itself.
        val infoInTime = withTimeoutOrNull(preloadInfoTimeoutMillis) { info.await() }
        if (infoInTime != null) {
            return@coroutineScope infoInTime
        }
        if (isSelectedPage(path)) {
            return@coroutineScope info.await()
        }
        timing.markCancelReason(ViewerLoadTiming.CancelReason.INFO_TIMEOUT)
        read.cancel()
        info.cancel()
        throw ViewerReadCancelledException()
    }

    private suspend fun loadImageWithInfo(
        holder: Holder,
        path: Path,
        imageInfo: ImageInfo,
        bind: Any,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming
    ) {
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
    private suspend fun loadNormalImage(
        holder: Holder,
        path: Path,
        imageInfo: ImageInfo,
        isCurrentBind: () -> Boolean,
        timing: ViewerLoadTiming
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
            loads.onPreview(holder.load)
            holder.cancelLoadTimeout()
        }
        var restarts = 0
        fun start() {
            binding.image.apply {
                isVisible = true
                load(path to imageInfo.attributes) {
                    fullImage(path, imageInfo.attributes, timing)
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
                                views.showLoaded(holder, binding.image, path)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.OK)
                                preloadGate.onPageLoaded(path)
                                coilEnded.complete(Unit)
                            }
                        },
                        onError = { _, result ->
                            if (isCurrentBind() && holder.isCancelledRead(result.throwable)) {
                                // The page left the window. It is loaded again when it is back.
                                holder.markCancelledOutsideWindow(holder.read)
                                holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED, result.throwable)
                                coilEnded.complete(Unit)
                            } else if (isCurrentBind()) {
                                result.throwable.logFailure(TAG, "Cannot load the image")
                                views.showError(holder, path, result.throwable)
                                holder.cancelLoadTimeout()
                                holder.timing?.finish(ViewerLoadTiming.Result.ERROR, result.throwable)
                                preloadGate.onPageLoaded(path)
                                coilEnded.complete(Unit)
                            }
                        },
                        onCancel = { _ ->
                            if (isCurrentBind() && isAttachedToWindow) {
                                if (restarts < MAX_CANCEL_RESTARTS) {
                                    restarts++
                                    post { if (isCurrentBind()) start() }
                                } else {
                                    val cancelled = CancellationException("Cancelled")
                                    views.showError(holder, path, cancelled)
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
        start()
        coilEnded.await()
    }

    /**
     * Ends in the image or the error page, never in a spinner that stays: the view reports a tile
     * it cannot decode only as a tile error, and without its base layer it never calls onReady()
     * or onImageLoaded(). A decoder that does not return at all is given up on after
     * [largeImageDecodeTimeoutMillis], counted from the first tile so that reading the file over
     * the network is not part of it.
     */
    private suspend fun loadLargeImage(
        holder: Holder,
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
            if (holder.isCancelledRead(e)) {
                // The page left the window. It is loaded again when it is back.
                holder.markCancelledOutsideWindow(holder.read)
                holder.timing?.finish(ViewerLoadTiming.Result.CANCELLED, e)
                return
            }
            e.logFailure(TAG, "Cannot load the image")
            // Not recycled here: the view's recycle() waits for a tile that is being decoded,
            // which after a timeout may never return. Recycling the holder does it.
            binding.largeImage.setOnImageEventListener(null)
            views.showError(holder, path, e)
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
        // A remote file is kept in memory once read, so binding the page again does not read it
        // again. A local file is cheap to read again.
        val cachedBytesAttributes = imageInfo.attributes.takeIf { path.isRemotePathSafe }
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
                    // Without a preview this means the base layer is loaded, and onImageLoaded()
                    // follows and ends the load. It is not the place to end the stall check.
                    if (isCurrent() && hasPreview) {
                        loads.onPreview(holder.load)
                        holder.cancelLoadTimeout()
                    }
                }

                override fun onImageLoaded() {
                    if (!finished.complete(Unit)) {
                        return
                    }
                    loaded = true
                    views.showLoaded(holder, binding.largeImage, path, large = true)
                    holder.cancelLoadTimeout()
                    holder.timing?.finish(ViewerLoadTiming.Result.OK)
                    preloadGate.onPageLoaded(path)
                }

                override fun onImageLoadError(error: Exception) {
                    val e = error.unwrapDecoderFailure()
                    if (e is StaleDecoderException) {
                        // The previous image's decoder. This image's own is still coming.
                        return
                    }
                    fail(e)
                }

                override fun onTileLoadError(error: Exception) {
                    val e = error.unwrapDecoderFailure()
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
                        e.logFailure(TAG, "Cannot load a tile")
                        return
                    }
                    // A tile of the base layer, e.g. a HEIC the system decoder does not support.
                    fail(e)
                }
            })
            // Not our file provider's URI: see PathImageRegionDecoder. The view needs a URI,
            // and the decoder ignores it. The base layer, though, is loaded by the view's
            // bitmap decoder, which opens that URI. Give it a decoder that reads the path.
            // The view logs decoder failures itself: see LogSafeRegionDecoder.
            setBitmapDecoderFactory {
                LogSafeBitmapDecoder(
                    PathImageBitmapDecoder(path, isCurrent = isCurrent).also {
                        it.timing = holder.timing
                        it.attributes = cachedBytesAttributes
                        it.fileSize = imageInfo.attributes.size()
                    }
                )
            }
            setRegionDecoderFactory {
                LogSafeRegionDecoder(CurrentBindDecoder(
                    FirstTileListeningDecoder(
                        newLargeImageDecoder(path).also {
                            (it as? PathImageRegionDecoder)?.apply {
                                timing = holder.timing
                                this.isCurrent = isCurrent
                                attributes = cachedBytesAttributes
                                fileSize = imageInfo.attributes.size()
                            }
                        }
                    ) {
                        decodeStarted.complete(Unit)
                    },
                    isCurrent
                ))
            }
            val imageSource = ImageSource.uri(LARGE_IMAGE_URI)
            val previewSource = binding.largeImagePreview(path, imageInfo, holder.earlyThumbnail) {
                holder.timing?.markPreviewShown(ViewerLoadTiming.Placeholder.EXIF)
            }
            hasPreview = previewSource != null
            if (previewSource != null) {
                // A preview needs the dimensions of the image.
                imageSource.dimensions(imageInfo.width, imageInfo.height)
                // The preview is shown while the base layer loads. A stall must not cover it.
                loads.onPreview(holder.load)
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
                "Decoding the image took longer than $largeImageDecodeTimeoutMillis ms"
            )
        )
    }

    private fun ImageViewerItemBinding.largeImagePreview(
        path: Path,
        imageInfo: ImageInfo,
        earlyThumbnail: ThumbnailPlaceholder.CachedThumbnail?,
        onExifPreview: () -> Unit
    ): ImageSource? {
        val key = ThumbnailPlaceholder.memoryCacheKey(path, imageInfo.attributes)
        // The thumbnail shown from the bind on, e.g. from the disk cache, if the memory cache has
        // none under the attributes read now.
        val cached = root.context.imageLoader.memoryCache?.get(key)?.bitmap
            ?: earlyThumbnail?.bitmap
        // Otherwise the thumbnail embedded in the file, read with the image info. It belongs to
        // this load alone, so the view may recycle it.
        val shown = cached ?: imageInfo.exifThumbnail ?: return null
        return try {
            val preview = ThumbnailPlaceholder.toStoredOrientation(
                shown, imageInfo.largeImageOrientation
            )
            if (cached == null) {
                if (preview !== shown) {
                    shown.recycle()
                }
                onExifPreview()
            }
            // The view recycles a bitmap it was given, but the memory cache owns the cached one.
            if (preview === cached) {
                ImageSource.cachedBitmap(preview)
            } else {
                ImageSource.bitmap(preview)
            }
        } catch (e: Exception) {
            // Only a placeholder.
            e.logFailure(TAG, "Cannot use the thumbnail as a preview")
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

    companion object {
        private const val TAG = "ImageViewerAdapter"

        private val LARGE_IMAGE_URI: Uri = Uri.parse("mfx-large-image:")

        /** A request that keeps being cancelled ends in the error page instead of a spinner. */
        private const val MAX_CANCEL_RESTARTS = 3
    }
}
