/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java.util.Locale

data class FolderPreviewCandidate<T>(
    val name: String,
    val isDirectory: Boolean,
    val isHidden: Boolean = name.startsWith("."),
    val payload: T
)

/** The base names of cover artwork, in ranking order. Shared with the audio player's cover. */
internal val NAMED_ARTWORK_BASES = listOf(
    "cover",
    "folder",
    "poster",
    "front",
    "album",
    "albumart",
    "thumb"
)

private val NUMBERED_PREVIEW_BASES = listOf("1", "01", "001")

/**
 * Named artwork looked up directly when a folder has more entries than a preview scan reads, in
 * ranking order. Kept short on purpose: each name costs one attribute lookup.
 */
internal val KNOWN_COVER_FILE_NAMES: List<String> =
    NAMED_ARTWORK_BASES.flatMap { base -> listOf("$base.jpg", "$base.png") } +
        listOf("Cover.jpg", "Folder.jpg")

internal val FOLDER_PREVIEW_IMAGE_EXTENSIONS = setOf(
    "jpg",
    "jpeg",
    "png",
    "webp",
    "gif",
    "bmp",
    "heic",
    "avif"
)

internal val FOLDER_PREVIEW_VIDEO_EXTENSIONS = setOf(
    "mp4",
    "m4v",
    "mkv",
    "webm",
    "mov",
    "avi",
    "3gp",
    "3gpp",
    "ts",
    "mts",
    "m2ts",
    "mpeg",
    "mpg",
    "wmv",
    "flv",
    "ogv"
)

/**
 * Audio files that commonly carry an embedded cover picture. Formats where tags with a picture are
 * unusual (wav, aac, wma) are left out. Only a last resort: they rank after every video.
 */
internal val FOLDER_PREVIEW_AUDIO_EXTENSIONS = setOf(
    "mp3",
    "m4a",
    "m4b",
    "flac",
    "ogg",
    "oga",
    "opus",
    "mka"
)

/**
 * How many folders and how many files of a folder are counted, each on its own. Counters show at
 * most one less, so a type at or above the limit reads "99+" and never shows a number the scan
 * could not confirm.
 */
const val FOLDER_PREVIEW_COUNT_LIMIT = 100
const val DEFAULT_FOLDER_PREVIEW_COUNT_CAP = FOLDER_PREVIEW_COUNT_LIMIT - 1

/** Hard limit of entries read for one folder preview, whatever the counts are. */
const val FOLDER_PREVIEW_MAX_SCAN_ENTRIES = 200

/** Time budget of the direct lookup of known cover names, separate from the listing. */
const val FOLDER_PREVIEW_COVER_LOOKUP_BUDGET_MILLIS = 2_000L
const val DEFAULT_MAX_PREVIEW_CANDIDATES = 3
private const val TIER_NAMED_ARTWORK = 0
private const val TIER_NUMBERED = 1
private const val TIER_IMAGE = 2

// Audio shares the video tier: the media kind (image < video < audio) orders it after video.
private const val TIER_VIDEO = 3

private enum class MediaKind {
    IMAGE,
    VIDEO,
    AUDIO
}

private data class ClassifiedCandidate<T>(
    val name: String,
    val baseNameLower: String,
    val kind: MediaKind,
    val payload: T
)

private fun <T> classifyCandidate(
    entry: FolderPreviewCandidate<T>,
    includeAudio: Boolean
): ClassifiedCandidate<T>? {
    if (entry.isDirectory || entry.isHidden || entry.name.startsWith(".")) {
        return null
    }
    val dotIndex = entry.name.lastIndexOf('.')
    val validDot = dotIndex > 0 && dotIndex < entry.name.lastIndex
    val ext = if (validDot) entry.name.substring(dotIndex + 1).lowercase(Locale.ROOT) else ""
    val kind = when (ext) {
        in FOLDER_PREVIEW_IMAGE_EXTENSIONS -> MediaKind.IMAGE
        in FOLDER_PREVIEW_VIDEO_EXTENSIONS -> MediaKind.VIDEO
        in FOLDER_PREVIEW_AUDIO_EXTENSIONS -> MediaKind.AUDIO.takeIf { includeAudio }
        else -> null
    }
    return kind?.let {
        ClassifiedCandidate(
            name = entry.name,
            baseNameLower = entry.name.substring(0, dotIndex).lowercase(Locale.ROOT),
            kind = it,
            payload = entry.payload
        )
    }
}

private fun <T> rankComparator(folderName: String): Comparator<ClassifiedCandidate<T>> {
    val folderNameLower = folderName.trim().lowercase(Locale.ROOT)
    val artworkPriority = if (folderNameLower.isNotEmpty() && folderNameLower !in NAMED_ARTWORK_BASES) {
        NAMED_ARTWORK_BASES + folderNameLower
    } else {
        NAMED_ARTWORK_BASES
    }
    val artworkOrder = artworkPriority.withIndex().associate { (index, name) -> name to index }
    val numberedOrder = NUMBERED_PREVIEW_BASES.withIndex().associate { (index, name) -> name to index }

    return compareBy<ClassifiedCandidate<T>>(
        { tierOf(it, artworkOrder, numberedOrder) },
        { subRankOf(it, artworkOrder, numberedOrder) },
        { it.kind.ordinal }
    ).thenBy(NaturalOrderComparator) { it.name }
}

private fun <T> tierOf(
    candidate: ClassifiedCandidate<T>,
    artworkOrder: Map<String, Int>,
    numberedOrder: Map<String, Int>
): Int = when {
    candidate.kind == MediaKind.IMAGE && candidate.baseNameLower in artworkOrder -> TIER_NAMED_ARTWORK
    candidate.isNumbered(numberedOrder) -> TIER_NUMBERED
    candidate.kind == MediaKind.IMAGE -> TIER_IMAGE
    else -> TIER_VIDEO
}

private fun <T> subRankOf(
    candidate: ClassifiedCandidate<T>,
    artworkOrder: Map<String, Int>,
    numberedOrder: Map<String, Int>
): Int = when {
    candidate.kind == MediaKind.IMAGE && candidate.baseNameLower in artworkOrder ->
        artworkOrder.getValue(candidate.baseNameLower)
    candidate.isNumbered(numberedOrder) -> numberedOrder.getValue(candidate.baseNameLower)
    else -> 0
}

/** The numbered tier is for images and videos only: `01.mp3` must not beat a plain image. */
private fun <T> ClassifiedCandidate<T>.isNumbered(numberedOrder: Map<String, Int>): Boolean =
    kind != MediaKind.AUDIO && baseNameLower in numberedOrder

/**
 * Returns up to [maxCandidates] preview files ordered by media-library ranking priority so that
 * callers can fall back to the next candidate if the top choice fails to decode.
 *
 * Priority (first match wins, case-insensitive; hidden files and directories are ignored):
 * 1. Named artwork with an image extension: `cover`, `folder`, `poster`, `front`, `album`,
 *    `albumart`, `thumb`, `<folderName>`.
 * 2. Numbered media (image or video): `1`, `01`, `001` (images preferred over videos on tie).
 * 3. Images in natural sort order.
 * 4. Videos in natural sort order.
 * 5. Audio files in natural sort order, only if [includeAudio] is set (their embedded cover is read
 *    by the thumbnail fetch). Audio never counts as numbered.
 */
fun <T> rankFolderPreviews(
    entries: Iterable<FolderPreviewCandidate<T>>,
    folderName: String,
    maxCandidates: Int = DEFAULT_MAX_PREVIEW_CANDIDATES,
    includeAudio: Boolean = false
): List<T> = if (maxCandidates <= 0) {
    emptyList()
} else {
    entries.mapNotNull { classifyCandidate(it, includeAudio) }
        .sortedWith(rankComparator(folderName))
        .take(maxCandidates)
        .map { it.payload }
}

/**
 * Picks the single best preview file for a folder in grid view.
 */
fun <T> selectFolderPreview(
    entries: Iterable<FolderPreviewCandidate<T>>,
    folderName: String
): T? = rankFolderPreviews(entries, folderName, maxCandidates = 1).firstOrNull()

/**
 * Formats a folder item counter, capping at [cap] and appending `+` when the count exceeds [cap]
 * or is not [complete] because the scan stopped before the end of the folder.
 */
/**
 * Whether a counter is shown at all: an incomplete zero means the scan stopped before it saw an
 * entry of that type, so it is left out like a missing number instead of reading "0+".
 */
fun isFolderCountShown(count: Int, complete: Boolean): Boolean = count > 0 || complete

fun formatFolderCount(
    count: Int,
    complete: Boolean,
    cap: Int = DEFAULT_FOLDER_PREVIEW_COUNT_CAP
): String {
    val safeCount = count.coerceAtLeast(0)
    return when {
        safeCount > cap -> "$cap+"
        !complete -> "$safeCount+"
        else -> safeCount.toString()
    }
}

private data class NumericSpan(val text: String, val start: Int, val end: Int)

/**
 * Case-insensitive natural sort comparator for file names (e.g. "img2.jpg" < "img10.jpg").
 */
object NaturalOrderComparator : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        var i = 0
        var j = 0
        var diff = 0
        while (diff == 0 && i < a.length && j < b.length) {
            if (a[i].isDigit() && b[j].isDigit()) {
                val endA = findNumberEnd(a, i)
                val endB = findNumberEnd(b, j)
                diff = compareUnsignedNumericRuns(NumericSpan(a, i, endA), NumericSpan(b, j, endB))
                i = endA
                j = endB
            } else {
                diff = a[i].lowercaseChar().compareTo(b[j].lowercaseChar())
                i++
                j++
            }
        }
        return when {
            diff != 0 -> diff
            i != a.length -> 1
            j != b.length -> -1
            else -> a.compareTo(b)
        }
    }

    private fun findNumberEnd(s: String, start: Int): Int {
        var idx = start
        while (idx < s.length && s[idx].isDigit()) {
            idx++
        }
        return idx
    }

    private fun compareUnsignedNumericRuns(spanA: NumericSpan, spanB: NumericSpan): Int {
        var nzA = spanA.start
        while (nzA < spanA.end && spanA.text[nzA] == '0') {
            nzA++
        }
        var nzB = spanB.start
        while (nzB < spanB.end && spanB.text[nzB] == '0') {
            nzB++
        }
        val sigLenA = spanA.end - nzA
        val sigLenB = spanB.end - nzB
        var diff = sigLenA.compareTo(sigLenB)
        var offset = 0
        while (diff == 0 && offset < sigLenA) {
            diff = spanA.text[nzA + offset].compareTo(spanB.text[nzB + offset])
            offset++
        }
        // Same numeric value: prefer more leading zeros first ("01" < "1") for determinism.
        return if (diff != 0) diff else (spanB.end - spanB.start).compareTo(spanA.end - spanA.start)
    }
}
