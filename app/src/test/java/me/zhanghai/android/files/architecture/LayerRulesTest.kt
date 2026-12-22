/*
 * Copyright (c) 2026 WackEarl
 * All Rights Reserved.
 */

package me.zhanghai.android.files.architecture

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Ratchet for the layers (review #217, A-3): `provider` and `util` sit below the feature packages
 * and must not import from them. Today's violations are listed below, each with its reason or the
 * ticket that removes it. The test fails both ways: for a violation that is not listed, and for a
 * listed entry that no longer occurs (delete it then, so the list only shrinks).
 *
 * Entries read `<file relative to the app package> -> <imported name relative to the app package>`.
 * Imports straight from the root package (`R`, `BuildConfig`) are allowed in both rules.
 */
class LayerRulesTest {
    @Test
    fun providerImportsOnlyFromBelow() {
        val violations = importsIn("provider/").filter { (_, name) ->
            firstSegment(name) !in PROVIDER_MAY_IMPORT
        }
        assertRatchet("provider", violations, ALLOWED_PROVIDER_VIOLATIONS)
    }

    @Test
    fun utilImportsNeitherFeaturesNorProtocolClients() {
        val violations = importsIn("util/").filter { (_, name) ->
            firstSegment(name) in UTIL_MUST_NOT_IMPORT ||
                UTIL_MUST_NOT_IMPORT_PREFIXES.any { name.startsWith(it) }
        }
        assertRatchet("util", violations, ALLOWED_UTIL_VIOLATIONS)
    }

    private fun assertRatchet(
        rule: String,
        violations: List<Pair<String, String>>,
        allowed: Map<String, String>
    ) {
        val found = violations.map { (file, name) -> "$file -> $name" }.toSortedSet()
        val unlisted = found - allowed.keys
        val stale = allowed.keys - found
        val problems = unlisted.map { "Neue Verletzung (Regel $rule): $it" } +
            stale.map { "Eintrag streichen (Regel $rule, kommt nicht mehr vor): $it" }
        assertTrue(problems.joinToString("\n", prefix = "\n"), problems.isEmpty())
    }

    /** All `import me.zhanghai.android.files.<name>` of the Kotlin files below [directory]. */
    private fun importsIn(directory: String): List<Pair<String, String>> {
        val sourceRoot = File("src/main/java")
        assertTrue("source root not found from ${File("").absolutePath}", sourceRoot.isDirectory)
        val appRoot = File(sourceRoot, "me/zhanghai/android/files")
        val start = File(appRoot, directory)
        assertTrue("$start not found", start.isDirectory)
        return start.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .flatMap { file ->
                val relative = file.relativeTo(appRoot).invariantSeparatorsPath
                file.readLines().mapNotNull { line -> importedName(line)?.let { relative to it } }
            }
            .filter { (_, name) -> name.first().isLowerCase() }
            .toList()
    }

    /**
     * The imported name behind the app package, or null for other lines. An import straight from
     * the root package starts with a capital letter (`R`, `BuildConfig`); callers skip those,
     * package names are lower case.
     */
    private fun importedName(line: String): String? {
        val match = IMPORT.matchEntire(line.trim()) ?: return null
        return match.groupValues[1]
    }

    private fun firstSegment(name: String): String = name.substringBefore('.')

    private companion object {
        val IMPORT = Regex("""import me\.zhanghai\.android\.files\.(\S+?)(?:\s+as\s+\w+)?""")

        val PROVIDER_MAY_IMPORT = setOf(
            "provider", "util", "compat", "file", "app", "fileaction", "debuglog"
        )

        val UTIL_MUST_NOT_IMPORT = setOf(
            "viewer", "storage", "filelist", "filejob", "trash", "settings", "ui", "navigation",
            "fileproperties", "batchrename", "ftpserver", "coil", "theme", "fileaction", "about",
            "colorpicker", "terminal"
        )

        val UTIL_MUST_NOT_IMPORT_PREFIXES = listOf(
            "provider.nfs.client.", "provider.sftp.client.", "provider.smb.client.",
            "provider.ftp.client.", "provider.webdav.client."
        )

        val ALLOWED_PROVIDER_VIOLATIONS = mapOf(
            // Removed by #476 step 2; this entry is dropped in step 3.
            "provider/common/LocalWatchService.kt -> filelist.FolderPreviewLoader" to
                "#476: the preview cache listens to path changes instead",
            "provider/common/WalkFileTreeSearchable.kt -> trash.TrashLocations" to "#477",
            "provider/common/RemoteConnectionInvalidator.kt -> settings.Settings" to "#477",
            "provider/common/RemoteConnectionInvalidator.kt -> storage.Storage" to "#477",
            "provider/root/RootablePath.kt -> settings.Settings" to "#477",
            "provider/archive/archiver/ArchiveReader.kt -> settings.Settings" to "#477",
            "provider/linux/LinuxPath.kt -> storage.StorageVolumeListLiveData" to "#477"
        )

        val ALLOWED_UTIL_VIOLATIONS = mapOf(
            "util/IntentExtensions.kt -> viewer.image.ImageViewerActivity" to
                "builds intents to the own viewers; own ticket if needed",
            "util/IntentExtensions.kt -> viewer.video.VideoPlayerActivity" to
                "builds intents to the own viewers; own ticket if needed",
            "util/IntentExtensions.kt -> viewer.pdf.PdfViewerActivity" to
                "builds intents to the own viewers; own ticket if needed",
            "util/IntentPathExtensions.kt -> storage.createOrLog" to
                "as IntentExtensions.kt; own ticket if needed",
            "util/IntentPathExtensions.kt -> viewer.media.isMediaUriAllowedFromOtherApp" to
                "as IntentExtensions.kt; own ticket if needed",
            "util/ThrowableExtensions.kt -> provider.nfs.client.ClientException" to "#480",
            "util/ThrowableExtensions.kt -> provider.nfs.client.nfsErrorKindOf" to "#480",
            "util/FailureLog.kt -> provider.nfs.client.ClientException" to "#480"
        )
    }
}
