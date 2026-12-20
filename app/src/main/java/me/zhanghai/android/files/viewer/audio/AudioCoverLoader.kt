/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import androidx.media3.common.MediaItem
import me.zhanghai.android.files.R
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import me.zhanghai.android.files.util.logFailure

/**
 * Shows the cover of the file that plays: the picture in its tags if it has one, else the picture
 * of the folder, else a note. The folder's picture is read from this app's file provider on a
 * thread of its own, so that a cover on a network storage does not block the screen.
 */
internal class AudioCoverLoader(private val view: ImageView) {
    private val handler = Handler(Looper.getMainLooper())
    private val executor: ExecutorService by lazy { Executors.newSingleThreadExecutor() }
    private var shownKey: Any? = null
    private var released = false

    /** Shows the cover of [item]: [data] is the picture from its tags, [uri] the one of its folder. */
    fun show(item: MediaItem?, data: ByteArray?, uri: Uri?) {
        val key: Any? = if (data != null) item?.mediaId to data.size else uri
        if (key == shownKey) {
            return
        }
        shownKey = key
        val embedded = data?.let { decode(it) }
        when {
            embedded != null -> showCover(embedded)
            uri == null -> showPlaceholder()
            else -> {
                showPlaceholder()
                load(key, uri)
            }
        }
    }

    fun release() {
        released = true
        if (executor.isShutdown.not()) {
            executor.shutdownNow()
        }
    }

    private fun load(key: Any?, uri: Uri) {
        val resolver = view.context.contentResolver
        try {
            executor.execute {
                val bitmap = runCatching {
                    resolver.openInputStream(uri)?.use { decode(it.readBytes()) }
                }.getOrNull()
                if (bitmap != null) {
                    handler.post {
                        if (shownKey == key && !released) {
                            showCover(bitmap)
                        }
                    }
                }
            }
        } catch (e: RejectedExecutionException) {
            e.logFailure(LOG_TAG, "Cover not loaded, the player is going away")
        }
    }

    private fun showCover(bitmap: Bitmap) {
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        view.setImageBitmap(bitmap)
    }

    private fun showPlaceholder() {
        view.setImageResource(R.drawable.music_note_icon_control_normal_24dp)
        view.scaleType = ImageView.ScaleType.CENTER_INSIDE
    }

    /** Decodes [data] no bigger than needed for the screen, or null if it is no picture. */
    private fun decode(data: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= MAX_SIZE && bounds.outHeight / (sample * 2) >= MAX_SIZE) {
            sample *= 2
        }
        return if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            null
        } else {
            BitmapFactory.decodeByteArray(
                data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }
            )
        }
    }

    private companion object {
        const val LOG_TAG = "AudioCoverLoader"
        const val MAX_SIZE = 1024
    }
}
