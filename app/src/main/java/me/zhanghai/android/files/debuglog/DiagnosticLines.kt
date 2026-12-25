/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.debuglog

import me.zhanghai.android.files.viewer.image.ViewerLoadTiming
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lines of the debug log outside the viewer's page loads. Like [ViewerLoadTiming], they name a
 * file only by a hash of its name and its extension and a source only by its type: no path, host
 * or share name.
 */
internal object DiagnosticLines {
    /**
     * One listing of an NFS directory: [totalMillis] for the whole call, including waiting for
     * the mount's context, [listMillis] for the listing itself, the number of [entries] and how
     * many of them came with their attributes, which later attribute reads take without a stat.
     */
    fun nfsList(
        totalMillis: Long,
        listMillis: Long,
        entries: Int,
        withAttributes: Int,
        wallClock: Long = System.currentTimeMillis()
    ): String = buildString {
        append(timestamp(wallClock))
        append(" nfs-list")
        append(" totalMs=").append(totalMillis)
        append(" listMs=").append(listMillis)
        append(" waitMs=").append((totalMillis - listMillis).coerceAtLeast(0))
        append(" entries=").append(entries)
        append(" attrs=listed:").append(withAttributes)
        append(",stat:").append((entries - withAttributes).coerceAtLeast(0))
    }

    /**
     * Where a file list thumbnail came from. MEMO: an audio file known to have no picture, nothing
     * was read.
     */
    enum class ThumbnailFrom { DISK, FILE, MEMO }

    /**
     * One thumbnail fetch of the file list. A thumbnail in Coil's memory cache never gets here,
     * so a fetch is a disk cache hit or a read of the file.
     */
    fun thumbnail(
        source: String,
        fileName: String?,
        millis: Long,
        from: ThumbnailFrom,
        ok: Boolean,
        wallClock: Long = System.currentTimeMillis()
    ): String = buildString {
        append(timestamp(wallClock))
        append(" thumbnail")
        append(" result=").append(if (ok) "ok" else "error")
        append(" source=").append(source)
        append(" file=").append(ViewerLoadTiming.fileNameHash(fileName))
        append(" ext=").append(ViewerLoadTiming.extension(fileName))
        append(" from=").append(from.name.lowercase(Locale.US))
        append(" ms=").append(millis)
    }

    private fun timestamp(wallClock: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(wallClock))
}
