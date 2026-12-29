/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import me.zhanghai.android.files.file.fileProviderPath
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.provider.nfs.newViewerByteChannel
import me.zhanghai.android.files.viewer.media.PathDataSource

/**
 * Reads the file of a [DataSpec] from where it is.
 *
 * A URI of this app's file provider stands for a path on a storage of this app, local or on a
 * network, and is read straight from that path ([PathDataSource]). Any other URI is one that
 * another app handed over, and is read through the content resolver ([DefaultDataSource]), which
 * checks the access that the other app gave.
 *
 * Which of the two a URI gets is decided here, where the file is opened, and not when the item
 * is queued. Whether a URI may be played at all was decided before that: the player only queues
 * a URI of this app's file provider when it was started from within this app.
 */
@OptIn(UnstableApi::class)
class AudioDataSourceFactory(private val context: Context) : DataSource.Factory {
    override fun createDataSource(): DataSource = RoutingDataSource(context.applicationContext)

    private class RoutingDataSource(private val context: Context) : DataSource {
        private val listeners = mutableListOf<TransferListener>()
        private var delegate: DataSource? = null

        override fun addTransferListener(transferListener: TransferListener) {
            listeners += transferListener
            delegate?.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            val source = createFor(dataSpec.uri)
            listeners.forEach { source.addTransferListener(it) }
            delegate = source
            return source.open(dataSpec)
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            checkNotNull(delegate) { "read before open" }.read(buffer, offset, length)

        override fun getUri(): Uri? = delegate?.uri

        override fun getResponseHeaders(): Map<String, List<String>> =
            delegate?.responseHeaders ?: emptyMap()

        override fun close() {
            val source = delegate ?: return
            delegate = null
            source.close()
        }

        private fun createFor(uri: Uri): DataSource =
            if (uri.isFileProviderUri) {
                // The path of a network storage is resolved on the loading thread, when the file
                // is opened, because that can connect to the server.
                PathDataSource { uri.fileProviderPath.newViewerByteChannel() }
            } else {
                DefaultDataSource.Factory(context).createDataSource()
            }
    }

    companion object {
        /** Which source reads [uri]: true for a path of this app, false for another app's URI. */
        fun readsFromPath(uri: Uri): Boolean = uri.isFileProviderUri
    }
}
