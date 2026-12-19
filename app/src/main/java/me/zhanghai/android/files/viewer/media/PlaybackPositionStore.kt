/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.media

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.core.content.edit
import java8.nio.file.Path
import me.zhanghai.android.files.file.isFileProviderUri
import me.zhanghai.android.files.settings.PathSettingsKeys

/**
 * Persists per-file playback resume positions keyed only by the SHA-256 hash of the file's
 * canonical path or URI (via [PathSettingsKeys]), so no plaintext paths are stored. The key is a
 * hash of the path, not of the content: a file that is moved or renamed starts from the
 * beginning, and a file replaced at the same path inherits the old position, which is then
 * dropped if it lies beyond the new duration.
 *
 * Positions live in a dedicated [SharedPreferences] file outside the exported app settings and
 * are bounded by an LRU limit. An in-memory index mirrors the file, so a save does not copy the
 * whole preferences map. All methods are thread-safe. Shared by the video player and future
 * media players; use [getInstance] and call [preload] off the main thread early.
 */
class PlaybackPositionStore internal constructor(
    private val preferences: SharedPreferences,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    // Access-ordered, so the first entry is the least recently used one.
    private var index: LinkedHashMap<String, Entry>? = null
    private var lastOrder = 0L

    init {
        require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
    }

    /** Loads the preferences file and builds the index; call off the main thread. */
    @Synchronized
    fun preload() {
        ensureIndex()
    }

    /**
     * The saved position for [key], or null to start from the beginning. An entry that is not
     * before the finished zone of its saved duration is dropped.
     */
    @Synchronized
    fun get(key: String): Long? {
        val index = ensureIndex()
        val entry = index[key]
        return when {
            entry == null -> null
            !isValid(entry.positionMs, entry.durationMs) -> {
                removeLocked(key)
                null
            }
            else -> {
                val touched = entry.copy(order = ++lastOrder)
                index[key] = touched
                preferences.edit { putString(key, touched.format()) }
                touched.positionMs
            }
        }
    }

    /**
     * Drops the entry for [key] if [positionMs] is not before the finished zone of the actual
     * [durationMs], for example when the file was replaced by a shorter one. Returns whether the
     * position is still usable.
     */
    @Synchronized
    fun validate(key: String, positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L || positionMs < durationMs - durationMs / FINISHED_TAIL_DIVISOR) {
            return true
        }
        removeLocked(key)
        return false
    }

    @Synchronized
    fun save(key: String, positionMs: Long, durationMs: Long) {
        if (durationMs <= 0L) {
            return
        }
        if (!shouldStore(positionMs, durationMs)) {
            removeLocked(key)
            return
        }
        val index = ensureIndex()
        val entry = Entry(positionMs, durationMs, ++lastOrder)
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
        removeLocked(key)
    }

    @Synchronized
    fun clear() {
        preferences.edit { clear() }
        index = LinkedHashMap(INITIAL_CAPACITY, LOAD_FACTOR, true)
        lastOrder = 0L
    }

    private fun removeLocked(key: String) {
        val index = ensureIndex()
        if (index.remove(key) != null || preferences.contains(key)) {
            preferences.edit { remove(key) }
        }
    }

    private fun ensureIndex(): LinkedHashMap<String, Entry> {
        index?.let { return it }
        val loaded = mutableListOf<Pair<String, Entry>>()
        val invalid = mutableListOf<String>()
        for ((key, value) in preferences.all) {
            val entry = parseEntry(value as? String)
            if (entry == null) invalid += key else loaded += key to entry
        }
        loaded.sortBy { it.second.order }
        val built = LinkedHashMap<String, Entry>(INITIAL_CAPACITY, LOAD_FACTOR, true)
        for ((key, entry) in loaded) {
            built[key] = entry
        }
        lastOrder = loaded.lastOrNull()?.second?.order ?: 0L
        index = built
        val excess = (built.size - maxEntries).coerceAtLeast(0)
        val evicted = built.keys.take(excess)
        evicted.forEach { built.remove(it) }
        if (invalid.isNotEmpty() || evicted.isNotEmpty()) {
            preferences.edit { (invalid + evicted).forEach { remove(it) } }
        }
        return built
    }

    private data class Entry(val positionMs: Long, val durationMs: Long, val order: Long) {
        fun format(): String = "$positionMs$SEPARATOR$order$SEPARATOR$durationMs"
    }

    companion object {
        const val MIN_DURATION_MS = 5 * 60 * 1000L
        const val MIN_POSITION_MS = 10 * 1000L
        const val DEFAULT_MAX_ENTRIES = 500
        internal const val PREFS_NAME = "playback_positions"

        private const val FINISHED_TAIL_DIVISOR = 20L
        private const val SEPARATOR = ':'
        private const val FIELDS_V1 = 2
        private const val FIELDS_V2 = 3
        private const val INITIAL_CAPACITY = 16
        private const val LOAD_FACTOR = 0.75f

        @Volatile
        private var instance: PlaybackPositionStore? = null

        fun getInstance(context: Context): PlaybackPositionStore =
            instance ?: synchronized(this) {
                instance ?: PlaybackPositionStore(
                    context.applicationContext.getSharedPreferences(
                        PREFS_NAME, Context.MODE_PRIVATE
                    )
                ).also { instance = it }
            }

        @androidx.annotation.VisibleForTesting
        internal fun resetInstanceForTesting() {
            synchronized(this) { instance = null }
        }

        /** Key for a file, the SHA-256 of its canonical path URI (not of its content). */
        fun keyFor(path: Path): String = PathSettingsKeys.suffixFor(path)

        /**
         * Key for a URI. A URI of this app's file provider maps to the same key as its path;
         * any other URI, or a provider URI without a path, is hashed as a whole.
         */
        fun keyFor(uri: Uri): String {
            val canonical = if (uri.isFileProviderUri) {
                uri.path?.let { Uri.decode(it).removePrefix("/") }?.takeIf { it.isNotEmpty() }
                    ?: uri.toString()
            } else {
                uri.toString()
            }
            return PathSettingsKeys.sha256Hex(canonical)
        }

        fun isFinished(positionMs: Long, durationMs: Long): Boolean =
            durationMs > 0L && positionMs >= durationMs - durationMs / FINISHED_TAIL_DIVISOR

        fun shouldStore(positionMs: Long, durationMs: Long): Boolean =
            durationMs >= MIN_DURATION_MS &&
                positionMs >= MIN_POSITION_MS &&
                !isFinished(positionMs, durationMs)

        private fun isValid(positionMs: Long, durationMs: Long): Boolean =
            positionMs >= MIN_POSITION_MS &&
                (durationMs <= 0L || !isFinished(positionMs, durationMs))

        private fun parseEntry(raw: String?): Entry? {
            val parts = raw?.split(SEPARATOR)?.map { it.toLongOrNull() }
            // Entries of the first version have no duration.
            val fields = when (parts?.size) {
                FIELDS_V1 -> parts + 0L
                FIELDS_V2 -> parts
                else -> null
            }
            val values = fields?.takeIf { list -> list.all { it != null } }?.map { it!! }
            return values?.takeIf { it[0] >= 0L }?.let { (positionMs, order, durationMs) ->
                Entry(positionMs, durationMs, order)
            }
        }
    }
}
