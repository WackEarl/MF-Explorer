/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import android.media.MediaMetadataRetriever
import coil.fetch.FetchResult
import coil.request.Options
import java8.nio.file.OpenOption
import java8.nio.file.Path
import me.zhanghai.android.files.util.setDataSource
import me.zhanghai.android.files.util.withMediaMetadataRetriever

/**
 * What [PathAttributesFetcher] needs from a [MediaMetadataRetriever], so a test can count the data
 * source opens and script the picture, the failures and a cancellation.
 */
internal interface ThumbnailRetriever {
    /**
     * Sets the data source. The options only apply to a path read through a byte channel, and so
     * does the read budget of the retriever. Once [isCancelled] returns true, every read fails at
     * once.
     */
    fun setDataSource(path: Path, vararg openOptions: OpenOption, isCancelled: () -> Boolean)

    /** Whether the read budget of this retriever ended a read of the data source. */
    val isReadBudgetReached: Boolean

    val embeddedPicture: ByteArray?

    fun decodeVideoFrame(options: Options): FetchResult
}

/** Gives out the one retriever that may exist at a time. */
internal interface ThumbnailRetrieverProvider {
    /** [readBudget]: most bytes read from the data source of a path read through a byte channel. */
    suspend fun <R> use(readBudget: Long, block: suspend (ThumbnailRetriever) -> R): R
}

/** The real retriever, held by [withMediaMetadataRetriever]. */
internal object DefaultThumbnailRetrieverProvider : ThumbnailRetrieverProvider {
    override suspend fun <R> use(readBudget: Long, block: suspend (ThumbnailRetriever) -> R): R =
        withMediaMetadataRetriever { block(RealThumbnailRetriever(it, readBudget)) }
}

private class RealThumbnailRetriever(
    private val retriever: MediaMetadataRetriever,
    private val readBudget: Long
) : ThumbnailRetriever {
    @Volatile
    override var isReadBudgetReached = false
        private set

    override fun setDataSource(
        path: Path,
        vararg openOptions: OpenOption,
        isCancelled: () -> Boolean
    ) {
        retriever.setDataSource(
            path, *openOptions, readBudget = readBudget,
            onReadBudgetReached = { isReadBudgetReached = true }, isCancelled = isCancelled
        )
    }

    override val embeddedPicture: ByteArray?
        get() = retriever.embeddedPicture

    override fun decodeVideoFrame(options: Options): FetchResult =
        retriever.decodeVideoFrame(options)
}
