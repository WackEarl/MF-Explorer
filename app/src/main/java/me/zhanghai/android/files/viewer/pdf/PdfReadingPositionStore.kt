/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import me.zhanghai.android.files.viewer.media.PlaybackPositionStore

/**
 * Where a reader left a PDF document: the page count of the document the position belongs to, the
 * centre of the view as a 0-based [page] and a point on it in PDF points ([x], [y]), and the zoom
 * relative to the zoom the viewer chose by itself when it showed the document.
 */
data class PdfReadingPosition(
    val pageCount: Int,
    val page: Int,
    val x: Float,
    val y: Float,
    val relativeZoom: Float
) {
    /** Whether this can be restored: a page of the document and finite numbers. */
    fun isValid(): Boolean = hasValidPage() && hasValidNumbers()

    private fun hasValidPage() = pageCount > 0 && page in 0 until pageCount

    private fun hasValidNumbers() =
        relativeZoom > 0f && listOf(x, y, relativeZoom).all { it.isFinite() }
}

/**
 * Persists the reading position of each PDF document, keyed only by the SHA-256 hash of the
 * document's path or URI (see [PlaybackPositionStore.keyFor]), so no plaintext path is stored. The
 * key is a hash of the path, not of the content; a document replaced at the same path is
 * detected by its page count.
 *
 * Positions live in a dedicated [SharedPreferences] file outside the exported app settings and
 * are bounded by an LRU limit. An in-memory index mirrors the file, so a save does not copy the
 * whole preferences map. All methods are thread-safe.
 */
class PdfReadingPositionStore internal constructor(
    private val preferences: SharedPreferences,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    // Access-ordered, so the first entry is the least recently used one.
    private var index: LinkedHashMap<String, Entry>? = null
    private var lastOrder = 0L

    init {
        require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
    }

    /** Loads the preferences file and builds the index; call off the main thread if possible. */
    @Synchronized
    fun preload() {
        ensureIndex()
    }

    /** The saved position for [key], or null to start at the beginning. */
    @Synchronized
    fun get(key: String): PdfReadingPosition? {
        val index = ensureIndex()
        val entry = index[key] ?: return null
        val touched = entry.copy(order = ++lastOrder)
        index[key] = touched
        preferences.edit { putString(key, touched.format()) }
        return touched.position
    }

    @Synchronized
    fun save(key: String, position: PdfReadingPosition) {
        val index = ensureIndex()
        val entry = Entry(position, ++lastOrder)
        index.remove(key)
        val evicted = mutableListOf<String>()
        val iterator = index.keys.iterator()
        while (index.size >= maxEntries && iterator.hasNext()) {
            evicted += iterator.next()
            iterator.remove()
        }
        index[key] = entry
        preferences.edit {
            evicted.forEach { remove(it) }
            putString(key, entry.format())
        }
    }

    @Synchronized
    fun remove(key: String) {
        val index = ensureIndex()
        if (index.remove(key) != null || preferences.contains(key)) {
            preferences.edit { remove(key) }
        }
    }

    @Synchronized
    fun clear() {
        preferences.edit { clear() }
        index = newIndex()
        lastOrder = 0L
    }

    private fun newIndex() = LinkedHashMap<String, Entry>(INITIAL_CAPACITY, LOAD_FACTOR, true)

    private fun ensureIndex(): LinkedHashMap<String, Entry> {
        index?.let { return it }
        val loaded = mutableListOf<Pair<String, Entry>>()
        val invalid = mutableListOf<String>()
        for ((key, value) in preferences.all) {
            val entry = parseEntry(value as? String)
            if (entry == null) invalid += key else loaded += key to entry
        }
        loaded.sortBy { it.second.order }
        val built = newIndex()
        for ((key, entry) in loaded) {
            built[key] = entry
        }
        lastOrder = loaded.lastOrNull()?.second?.order ?: 0L
        index = built
        val evicted = built.keys.take((built.size - maxEntries).coerceAtLeast(0))
        evicted.forEach { built.remove(it) }
        if (invalid.isNotEmpty() || evicted.isNotEmpty()) {
            preferences.edit { (invalid + evicted).forEach { remove(it) } }
        }
        return built
    }

    private data class Entry(val position: PdfReadingPosition, val order: Long) {
        fun format(): String =
            listOf(
                VERSION, order, position.pageCount, position.page, position.x, position.y,
                position.relativeZoom
            ).joinToString(SEPARATOR.toString())
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 200
        internal const val PREFS_NAME = "pdf_reading_positions"

        /** Positions within this many PDF points of the top edge count as the top. */
        const val TOP_TOLERANCE = 1f

        /** Zooms within this fraction of the initial zoom count as unchanged. */
        const val ZOOM_TOLERANCE = 0.05f

        private const val VERSION = "v1"
        private const val SEPARATOR = ':'
        private const val FIELD_COUNT = 7
        private const val ORDER_INDEX = 1
        private const val PAGE_COUNT_INDEX = 2
        private const val X_INDEX = 4
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f

        @Volatile
        private var instance: PdfReadingPositionStore? = null

        fun getInstance(context: Context): PdfReadingPositionStore =
            instance ?: synchronized(this) {
                instance ?: PdfReadingPositionStore(
                    context.applicationContext.getSharedPreferences(
                        PREFS_NAME, Context.MODE_PRIVATE
                    )
                ).also { instance = it }
            }

        @androidx.annotation.VisibleForTesting
        internal fun resetInstanceForTesting() {
            synchronized(this) { instance = null }
        }

        /**
         * Key for a document: the SHA-256 of its path or URI. A URI of this app's file provider
         * maps to the same key as the path of the file it serves.
         */
        fun keyFor(uri: Uri): String = PlaybackPositionStore.keyFor(uri)

        /**
         * Whether a reader who closes the document looking at [topPage] (0-based) with the top
         * edge of the view at [topY] PDF points has left something worth restoring. The start of
         * the document at the initial zoom is not, so its entry is deleted instead.
         */
        fun shouldStore(topPage: Int, topY: Float, relativeZoom: Float): Boolean =
            topPage != 0 || topY > TOP_TOLERANCE ||
                kotlin.math.abs(relativeZoom - 1f) > ZOOM_TOLERANCE

        /**
         * The position to restore in a loaded document of [pageCount] pages, or null if the saved
         * position belongs to a document with another page count (the file was replaced).
         */
        fun restorableOrNull(
            position: PdfReadingPosition,
            pageCount: Int
        ): PdfReadingPosition? =
            if (position.pageCount == pageCount && pageCount > 0) {
                position.copy(page = position.page.coerceIn(0, pageCount - 1))
            } else {
                null
            }

        private fun parseEntry(raw: String?): Entry? {
            val parts = raw?.split(SEPARATOR)?.takeIf {
                it.size == FIELD_COUNT && it[0] == VERSION
            } ?: return null
            val order = parts[ORDER_INDEX].toLongOrNull()?.takeIf { it >= 0L }
            val position = parsePosition(parts)
            return if (order != null && position != null) Entry(position, order) else null
        }

        private fun parsePosition(parts: List<String>): PdfReadingPosition? {
            val counts = parts.subList(PAGE_COUNT_INDEX, X_INDEX).mapNotNull { it.toIntOrNull() }
            val numbers = parts.subList(X_INDEX, FIELD_COUNT).mapNotNull { it.toFloatOrNull() }
            if (counts.size != X_INDEX - PAGE_COUNT_INDEX || numbers.size != FIELD_COUNT - X_INDEX) {
                return null
            }
            val (pageCount, page) = counts
            val (x, y, relativeZoom) = numbers
            return PdfReadingPosition(pageCount, page, x, y, relativeZoom).takeIf { it.isValid() }
        }
    }
}
