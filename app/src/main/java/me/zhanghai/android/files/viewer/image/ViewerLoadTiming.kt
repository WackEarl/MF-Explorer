/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import me.zhanghai.android.files.debuglog.DebugLog
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.ftp.isFtpPath
import me.zhanghai.android.files.provider.sftp.isSftpPath
import me.zhanghai.android.files.provider.smb.isSmbPath
import me.zhanghai.android.files.provider.webdav.isWebDavPath
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Times one load of a viewer page and, when the debug log is on, writes one line for it.
 *
 * Phases, all in milliseconds from the start of the load, which is after the neighbor preload
 * gate let it start:
 * - info: reading the image info, i.e. the attributes and the dimensions
 * - open: opening the file for the image itself, including waiting for a viewer turn
 * - read: time spent in reads of the image bytes
 * - decode: from the end of the image info to the end of the load, minus open and read
 *
 * The line names the file only by a hash of its file name and its extension, and the source only
 * by its type, so no path, host or share name ends up in the log. It also has a running number of
 * the load, a number of the view holder, and the adapter position when it is known.
 */
internal class ViewerLoadTiming(
    private val fileName: () -> String?,
    private val source: () -> String,
    private val preload: Boolean,
    private val isCurrent: () -> Boolean = { !preload },
    private val enabled: Boolean = DebugLog.isEnabled,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val sink: (String) -> Unit = DebugLog::write,
    private val loadId: Int? = null,
    private val holderId: Int? = null,
    private val position: Int? = null,
    /** When the page of this load was selected, on [clock], or null while it is not selected. */
    private val selectedAt: () -> Long? = { null }
) {
    // Read only when a line is written, and only if the path can tell: nothing of the path is
    // touched while the debug log is off.
    constructor(
        path: Path,
        preload: Boolean,
        loadId: Int? = null,
        holderId: Int? = null,
        position: Int? = null,
        isCurrent: () -> Boolean = { !preload },
        selectedAt: () -> Long? = { null }
    ) : this(
        { runCatching { path.fileName?.toString() }.getOrNull() },
        { runCatching { sourceType(path) }.getOrDefault("unknown") },
        preload,
        isCurrent = isCurrent,
        loadId = loadId,
        holderId = holderId,
        position = position,
        selectedAt = selectedAt
    )

    enum class Result { OK, ERROR, TIMEOUT, CANCELLED }

    /** Where the preview shown before the image came from. */
    enum class Placeholder { MEMORY, DISK, EXIF }

    /** Why a load was cancelled, written as cancel=… on its line. */
    enum class CancelReason {
        /** A neighbor that was still reading gave its turn to the selected page. */
        YIELD,
        /** The page left the window of pages around the selected one. */
        WINDOW,
        /** The holder was bound again, e.g. to another page. */
        REBIND,
        /** RecyclerView recycled the holder. */
        RECYCLE,
        /** A neighbor did not get its image info from the share in time and gave up its turn. */
        INFO_TIMEOUT
    }

    @Volatile
    var imageInfo: ImageInfo? = null

    private val createdAt = clock()
    private var startedAt = createdAt
    @Volatile
    private var started = false
    @Volatile
    private var placeholder: Placeholder? = null
    @Volatile
    private var cancelReason: CancelReason? = null
    private val queuedCount = AtomicLong()
    private val queueMax = AtomicLong()
    private var infoEndedAt = -1L
    private var previewShownAt = -1L
    private val openNanos = AtomicLong()
    private val openCount = AtomicLong()
    private val turnWaitNanos = AtomicLong()
    private val decodeWaitNanos = AtomicLong()
    private val readNanos = AtomicLong()
    private val bytesRead = AtomicLong()
    private val cachedBytes = AtomicLong()
    private val finished = AtomicBoolean()
    private val timedOut = AtomicBoolean()

    val isEnabled: Boolean
        get() = enabled

    /** Bytes read for this load so far, also counted when the debug log is off. */
    val progressBytes: Long
        get() = bytesRead.get()

    /** The neighbor preload gate let the load start. */
    fun markStarted() {
        startedAt = clock()
        started = true
    }

    /**
     * The cached thumbnail of the file list was set as the preview, before the image info was
     * read. Written as previewMs, from the bind of the page.
     */
    fun markPreviewShown(source: Placeholder = Placeholder.MEMORY) {
        if (previewShownAt < 0) {
            previewShownAt = clock()
            placeholder = source
        }
    }

    /** Sets why the load is cancelled, if it is, unless a reason was set before. */
    fun markCancelReason(reason: CancelReason) {
        if (cancelReason == null) {
            cancelReason = reason
        }
    }

    /**
     * A read of this load waits for a viewer turn, with [queueLength] reads waiting including it.
     * Written as queued=… (how often it waited) and queueMax=… (the longest queue).
     */
    fun noteQueued(queueLength: Int) {
        queuedCount.incrementAndGet()
        queueMax.accumulateAndGet(queueLength.toLong(), ::maxOf)
    }

    /**
     * Writes one line for the tiles the large image view decoded for this page, e.g. when it was
     * zoomed in, with the same file hash and load number as the load's line.
     */
    fun writeTiles(regions: Int, decodeNanos: Long, fullSizeRegions: Int, fallback: Boolean) {
        if (!enabled || regions <= 0) {
            return
        }
        sink(formatTiles(regions, decodeNanos, fullSizeRegions, fallback))
    }

    internal fun formatTiles(
        regions: Int,
        decodeNanos: Long,
        fullSizeRegions: Int,
        fallback: Boolean
    ): String = buildString {
        append(timestamp())
        append(" tiles")
        appendIdentity()
        append(" regions=").append(regions)
        append(" sample1=").append(fullSizeRegions)
        append(" decodeMs=").append(decodeNanos / 1_000_000)
        if (fallback) {
            append(" fallback=true")
        }
    }

    private fun timestamp(): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US).format(Date(wallClock()))

    private fun StringBuilder.appendIdentity() {
        append(" page=").append(if (isCurrent()) "current" else "preload")
        append(" source=").append(source())
        val name = fileName()
        append(" file=").append(fileNameHash(name))
        append(" ext=").append(extension(name))
        if (loadId != null) {
            append(" load=").append(loadId)
        }
        if (holderId != null) {
            append(" holder=").append(holderId)
        }
        if (position != null) {
            append(" position=").append(position)
        }
    }

    fun markInfoRead() {
        infoEndedAt = clock()
    }

    fun addOpen(nanos: Long) {
        openNanos.addAndGet(nanos)
        openCount.incrementAndGet()
    }

    fun addTurnWait(nanos: Long) {
        turnWaitNanos.addAndGet(nanos)
    }

    /** Time a decode of this load waited for its decode turn, see [ViewerReadPriority.decodes]. */
    fun addDecodeWait(nanos: Long) {
        decodeWaitNanos.addAndGet(nanos)
    }

    /** Bytes of the image taken from the disk cache of large files instead of the share. */
    fun addCachedBytes(bytes: Long) {
        cachedBytes.addAndGet(bytes)
    }

    fun addRead(nanos: Long, bytes: Int) {
        readNanos.addAndGet(nanos)
        if (bytes > 0) {
            bytesRead.addAndGet(bytes.toLong())
        }
    }

    /**
     * The page showed the error page after the load timeout. Written as its own line at once, so
     * a load that never ends still leaves a line in the log.
     */
    fun markTimeout() {
        timedOut.set(true)
        if (enabled) {
            sink(format(Result.TIMEOUT, null))
        }
    }

    /** Writes the line, once. Later calls, e.g. a cancel after the image was shown, do nothing. */
    fun finish(result: Result, error: Throwable? = null) {
        if (!enabled || !finished.compareAndSet(false, true)) {
            return
        }
        sink(format(result, error))
    }

    internal fun format(result: Result, error: Throwable?): String {
        val now = clock()
        val infoEnd = if (infoEndedAt >= 0) infoEndedAt else now
        // A load cancelled while it waited at the gate never started: all its time was gated.
        val gated = if (started) startedAt - createdAt else now - createdAt
        val info = if (started) infoEnd - startedAt else 0
        val open = openNanos.get() / 1_000_000
        val read = readNanos.get() / 1_000_000
        val afterInfo = now - infoEnd
        val decode = (afterInfo - open - read).coerceAtLeast(0)
        val total = now - startedAt
        val imageInfo = imageInfo
        return buildString {
            append(timestamp())
            append(" result=").append(result.name.lowercase(Locale.US))
            appendIdentity()
            if (result == Result.CANCELLED) {
                cancelReason?.let { append(" cancel=").append(it.name.lowercase(Locale.US)) }
            }
            imageInfo?.let {
                append(" size=").append(runCatching { it.attributes.size() }.getOrDefault(-1L))
                append(" dim=").append(it.width).append('x').append(it.height)
                append(" view=").append(if (it.shouldUseLargeImageView) "large" else "normal")
                it.exifThumbnailState?.let { state -> append(" exifThumb=").append(state) }
            }
            append(" totalMs=").append(total)
            // How long the user has looked at this page, the wait they see: from its selection,
            // also when the load began before as a neighbor or after as a new bind.
            if (isCurrent()) {
                selectedAt()?.let { append(" sinceSelectMs=").append((now - it).coerceAtLeast(0)) }
            }
            if (gated > 0) {
                append(" gatedMs=").append(gated)
            }
            if (!started) {
                append(" started=false")
            }
            if (previewShownAt >= 0) {
                append(" previewMs=").append(previewShownAt - createdAt)
            }
            append(" placeholder=").append(placeholder?.name?.lowercase(Locale.US) ?: "none")
            append(" infoMs=").append(info)
            imageInfo?.readStats?.let {
                append(" infoCache=").append(if (it.cacheHit) "hit" else "miss")
                append(" statMs=").append(it.statNanos / 1_000_000)
                if (!it.cacheHit) {
                    append(" infoOpenMs=").append(it.openNanos / 1_000_000)
                    append(" infoOpens=").append(it.opens)
                    append(" headerMs=").append(it.headerNanos / 1_000_000)
                }
            }
            append(" openMs=").append(open).append(" opens=").append(openCount.get())
            val turnWait = turnWaitNanos.get() / 1_000_000
            if (turnWait > 0) {
                append(" turnWaitMs=").append(turnWait)
            }
            val queued = queuedCount.get()
            if (queued > 0) {
                append(" queued=").append(queued).append(" queueMax=").append(queueMax.get())
            }
            append(" readMs=").append(read)
            append(" bytes=").append(bytesRead.get())
            val diskBytes = cachedBytes.get()
            if (diskBytes > 0) {
                append(" diskBytes=").append(diskBytes)
            }
            append(" decodeMs=").append(decode)
            val decodeWait = decodeWaitNanos.get() / 1_000_000
            if (decodeWait > 0) {
                append(" decodeWaitMs=").append(decodeWait)
            }
            if (timedOut.get()) {
                append(" uiTimeout=true")
            }
            if (error != null) {
                append(" error=").append(error.javaClass.name)
                error.message?.let { append(" message=\"").append(sanitize(it)).append('"') }
                error.cause?.takeIf { it !== error }?.let {
                    append(" cause=").append(it.javaClass.name)
                }
            }
        }
    }

    companion object {
        fun sourceType(path: Path): String = when {
            path.isNfsPathSafe() -> "nfs"
            path.isSmbPath -> "smb"
            path.isSftpPath -> "sftp"
            path.isFtpPath -> "ftp"
            path.isWebDavPath -> "webdav"
            path.isArchivePath -> "archive"
            else -> when (val scheme = runCatching { path.toUri().scheme }.getOrNull()
                ?.lowercase(Locale.US)) {
                "file" -> "local"
                null -> "unknown"
                else -> scheme
            }
        }

        private fun Path.isNfsPathSafe(): Boolean =
            runCatching { toUri().scheme == "nfs" }.getOrDefault(false)

        /** First 8 hex digits of the SHA-256 of the file name, without its directory. */
        fun fileNameHash(fileName: String?): String {
            if (fileName == null) {
                return "-"
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(fileName.toByteArray())
            return digest.take(4).joinToString("") { "%02x".format(it) }
        }

        fun extension(fileName: String?): String {
            val name = fileName ?: return "-"
            val dot = name.lastIndexOf('.')
            if (dot <= 0 || dot == name.length - 1) {
                return "-"
            }
            val extension = name.substring(dot + 1).lowercase(Locale.US)
            // An "extension" that is long or odd is more likely part of a private name.
            return if (extension.length <= 5 && extension.all { it.isLetterOrDigit() }) {
                extension
            } else {
                "-"
            }
        }

        /**
         * Removes paths, URIs, hosts and share names from an exception message. Quoted or
         * bracketed parts, URI-like parts and anything with a slash or backslash become `…`.
         */
        fun sanitize(message: String): String {
            var text = message
            for (regex in PRIVATE_PATTERNS) {
                text = regex.replace(text, "…")
            }
            return text.replace('"', '\'').take(MAX_MESSAGE_LENGTH)
        }

        private const val MAX_MESSAGE_LENGTH = 200

        private val PRIVATE_PATTERNS = listOf(
            // Messages that quote a path or name.
            Regex(""""[^"]*""""),
            Regex("""'[^']*'"""),
            // smb://host/share/x, nfs://host/export/x, content://..., file:/... A file name may
            // contain spaces, so the rest of the message goes with it.
            Regex("""[A-Za-z][A-Za-z0-9+.-]*:(//)?\S.*"""),
            // /storage/..., \\host\share, host/share. From the word that holds the slash to the
            // end of the message.
            Regex("""\S*[/\\].*"""),
            // Hosts and addresses without a slash, e.g. "Connection to nas.local timed out" or
            // "192.168.0.233: Connection refused". The word itself is replaced.
            Regex("""\b(?:\d{1,3}\.){3}\d{1,3}\b"""),
            Regex("""\b(?![\w.]*Exception\b)[\w-]+(?:\.[\w-]+)*\.[A-Za-z]{2,}\b""")
        )
    }
}
