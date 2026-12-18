/*
 * Copyright (c) 2026 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.batchrename

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchRenamePlannerTest {
    private val zone = ZoneId.of("UTC")
    private val date = LocalDate.of(2026, 12, 18).atStartOfDay(zone).plusHours(10).toInstant()
        .toEpochMilli()

    private fun file(name: String) = BatchRenameItem(name, false, date)
    private fun folder(name: String) = BatchRenameItem(name, true, date)

    private fun preview(items: List<BatchRenameItem>, rules: BatchRenameRules) =
        BatchRenamePlanner.preview(items, List(items.size) { "/dir" }, rules, zone)

    private fun names(items: List<BatchRenameItem>, rules: BatchRenameRules) =
        preview(items, rules).map { it.newName }

    @Test
    fun patternExpandsNameExtensionAndDate() {
        val items = listOf(file("a.jpg"), file("b.png"))
        assertEquals(
            listOf("a.jpg", "b.png"),
            names(items, BatchRenameRules(pattern = "{name}.{ext}"))
        )
        assertEquals(
            listOf("2026-12-18_a.jpg", "2026-12-18_b.png"),
            names(items, BatchRenameRules(pattern = "{date}_{name}.{ext}"))
        )
        assertEquals(
            listOf("x-a", "x-b"),
            names(items, BatchRenameRules(pattern = "x-{name}"))
        )
    }

    @Test
    fun counterUsesStartNumberAndPadding() {
        val items = listOf(file("a.jpg"), file("b.jpg"), file("c.jpg"))
        assertEquals(
            listOf("1.jpg", "2.jpg", "3.jpg"),
            names(items, BatchRenameRules(pattern = "{n}.{ext}"))
        )
        assertEquals(
            listOf("05.jpg", "06.jpg", "07.jpg"),
            names(items, BatchRenameRules(pattern = "{n}.{ext}", startNumber = 5, padding = 2))
        )
        assertEquals(
            listOf("img_010.jpg", "img_011.jpg", "img_012.jpg"),
            names(items, BatchRenameRules(pattern = "img_{n:3}.{ext}", startNumber = 10))
        )
        // {n:3} overrides the digits field.
        assertEquals(
            listOf("001", "002", "003"),
            names(items, BatchRenameRules(pattern = "{n:3}", padding = 5))
        )
        assertEquals(
            listOf("n-1", "n0", "n1"),
            names(items, BatchRenameRules(pattern = "n{n}", startNumber = -1))
        )
    }

    @Test
    fun foldersDotfilesAndFilesWithoutExtension() {
        assertEquals("Photos" to "", BatchRenamePlanner.splitName(folder("Photos")))
        assertEquals(".config" to "", BatchRenamePlanner.splitName(folder(".config")))
        assertEquals(".bashrc" to "", BatchRenamePlanner.splitName(file(".bashrc")))
        assertEquals("README" to "", BatchRenamePlanner.splitName(file("README")))
        assertEquals("a.tar" to "gz", BatchRenamePlanner.splitName(file("a.tar.gz")))
        assertEquals(".hidden" to "txt", BatchRenamePlanner.splitName(file(".hidden.txt")))
        val items = listOf(folder("Photos.old"), file(".bashrc"), file("README"), file("a.jpg"))
        assertEquals(
            listOf("Photos.old", ".bashrc", "README", "a.jpg"),
            names(items, BatchRenameRules(pattern = "{name}.{ext}"))
        )
        assertEquals(
            listOf("1-Photos.old", "2-.bashrc", "3-README", "4-a.jpg"),
            names(items, BatchRenameRules(pattern = "{n}-{name}.{ext}"))
        )
    }

    @Test
    fun invalidPatternIsReported() {
        val items = listOf(file("a.jpg"), file("b.jpg"))
        for (pattern in listOf("{foo}", "{name", "a}", "{n:}")) {
            assertFalse(pattern, BatchRenamePlanner.isPatternValid(pattern))
            assertTrue(preview(items, BatchRenameRules(pattern = pattern)).all {
                it.problem == BatchRenameProblem.INVALID_PATTERN
            })
        }
        assertTrue(BatchRenamePlanner.isPatternValid("{name}{n:12}.{ext}"))
    }

    private fun search(
        search: String,
        replacement: String,
        regex: Boolean = false,
        ignoreCase: Boolean = false,
        fullName: Boolean = false
    ) = BatchRenameRules(
        mode = BatchRenameMode.SEARCH_REPLACE, search = search, replacement = replacement,
        regex = regex, ignoreCase = ignoreCase, searchFullName = fullName
    )

    @Test
    fun plainSearchReplaceOnBaseNameKeepsExtension() {
        val items = listOf(file("IMG_cat.jpg"), file("dog.img"), file("cat"))
        assertEquals(
            listOf("IMG_dog.jpg", "dog.img", "dog"),
            names(items, search("cat", "dog"))
        )
        assertEquals(
            listOf("cat_cat.jpg", "dog.img", "cat"),
            names(items, search("img", "cat", ignoreCase = true))
        )
        assertEquals(
            listOf("IMG_cat.jpg", "dog.img", "cat"),
            names(items, search("img", "cat"))
        )
        assertEquals(
            listOf("cat_cat.jpg", "dog.cat", "cat"),
            names(items, search("img", "cat", ignoreCase = true, fullName = true))
        )
    }

    @Test
    fun searchReplaceInFullName() {
        val items = listOf(file("photo.jpeg"), folder("my.jpeg"))
        assertEquals(
            listOf("photo.jpg", "my.jpg"),
            names(items, search(".jpeg", ".jpg", fullName = true))
        )
        assertEquals(
            listOf("photo.jpeg", "my.jpg"),
            names(items, search(".jpeg", ".jpg"))
        )
    }

    @Test
    fun regexSearchReplaceWithGroups() {
        val items = listOf(file("2026-12-18 report.txt"), file("notes.txt"))
        assertEquals(
            listOf("18.12.2026 report.txt", "notes.txt"),
            names(items, search("(\\d{4})-(\\d{2})-(\\d{2})", "$3.$2.$1", regex = true))
        )
        assertEquals(
            listOf("report.txt", "notes.txt"),
            names(items, search("^\\d{4}-\\d{2}-\\d{2} ", "", regex = true))
        )
        assertEquals(
            listOf("2026-12-18 x.txt", "x.txt"),
            names(items, search("notes|report", "x", regex = true, ignoreCase = true))
        )
    }

    @Test
    fun regexReplacementCanInsertMatchedText() {
        val items = listOf(file("ab.txt"))
        assertEquals(listOf("[ab].txt"), names(items, search("a.", "[$0]", regex = true)))
        assertEquals(listOf("[ab].txt"), names(items, search("A.", "[$0]", regex = true,
            ignoreCase = true)))
    }

    @Test
    fun invalidRegexIsReported() {
        val items = listOf(file("a.txt"), file("b.txt"))
        val previews = preview(items, search("(", "x", regex = true))
        assertTrue(previews.all { it.problem == BatchRenameProblem.INVALID_REGEX })
        assertEquals(listOf("a.txt", "b.txt"), previews.map { it.newName })
        // Without the regex toggle the same text is searched literally.
        assertEquals(listOf("a.txt", "b.txt"), names(items, search("(", "x")))
    }

    @Test
    fun invalidRegexReplacementIsReportedInsteadOfCrashing() {
        val items = listOf(file("a.txt"), file("b.txt"))
        for (replacement in listOf("$", "$5", "x$")) {
            val previews = preview(items, search("a", replacement, regex = true))
            assertEquals(replacement, BatchRenameProblem.INVALID, previews[0].problem)
        }
    }

    @Test
    fun emptySearchLeavesNamesUnchanged() {
        val items = listOf(file("a.txt"), file("b.txt"))
        val previews = preview(items, search("", "x"))
        assertEquals(listOf("a.txt", "b.txt"), previews.map { it.newName })
        assertTrue(previews.none { it.isChanged })
    }

    @Test
    fun invalidNamesAreReported() {
        assertEquals(BatchRenameProblem.EMPTY, BatchRenamePlanner.problemOf(""))
        assertEquals(BatchRenameProblem.INVALID, BatchRenamePlanner.problemOf("."))
        assertEquals(BatchRenameProblem.INVALID, BatchRenamePlanner.problemOf(".."))
        assertEquals(BatchRenameProblem.INVALID, BatchRenamePlanner.problemOf("a/b"))
        assertEquals(BatchRenameProblem.INVALID, BatchRenamePlanner.problemOf("a\u0000b"))
        assertNull(BatchRenamePlanner.problemOf(".bashrc"))
        assertNull(BatchRenamePlanner.problemOf("a b.txt"))
        val items = listOf(file("a.txt"), file("b.txt"), file("c.txt"))
        assertEquals(
            listOf(null, BatchRenameProblem.INVALID, null),
            preview(items, search("b", "b/")).map { it.problem }
        )
        assertEquals(
            listOf(BatchRenameProblem.EMPTY, null, null),
            preview(items, search("a.txt", "", fullName = true)).map { it.problem }
        )
        assertTrue(preview(items, BatchRenameRules(pattern = "")).all {
            it.problem == BatchRenameProblem.EMPTY
        })
        assertTrue(preview(items, BatchRenameRules(pattern = "..")).all {
            it.problem == BatchRenameProblem.INVALID
        })
    }

    @Test
    fun duplicateTargetsInsideBatchAreReported() {
        val items = listOf(file("a.txt"), file("b.txt"), file("c.txt"))
        val previews = preview(items, BatchRenameRules(pattern = "same.txt"))
        assertTrue(previews.all { it.problem == BatchRenameProblem.DUPLICATE })
        // Taking the name of another selected item that keeps it is a duplicate too.
        val swapLike = preview(items, search("a", "b"))
        assertEquals(BatchRenameProblem.DUPLICATE, swapLike[0].problem)
        // A real swap is fine: b moves away.
        val swap = preview(
            items, BatchRenameRules(mode = BatchRenameMode.SEARCH_REPLACE, search = "x")
        )
        assertTrue(swap.all { it.problem == null })
    }

    // M-11: a real swap a -> b, b -> a produced by the rules is not a duplicate.
    @Test
    fun swapIsNotADuplicate() {
        val items = listOf(file("ab.txt"), file("ba.txt"))
        val previews = preview(
            items,
            BatchRenameRules(
                mode = BatchRenameMode.SEARCH_REPLACE, search = "^(.)(.)\\.txt$", regex = true,
                replacement = "$2$1.txt", searchFullName = true
            )
        )
        assertEquals(listOf("ba.txt", "ab.txt"), previews.map { it.newName })
        assertTrue(previews.all { it.problem == null })
    }

    @Test
    fun duplicatesOnlyCountWithinTheSameFolder() {
        val items = listOf(file("a.txt"), file("b.txt"))
        val sameFolder = BatchRenamePlanner.preview(
            items, listOf("/x", "/x"), BatchRenameRules(pattern = "c.txt"), zone
        )
        assertTrue(sameFolder.all { it.problem == BatchRenameProblem.DUPLICATE })
        val differentFolders = BatchRenamePlanner.preview(
            items, listOf("/x", "/y"), BatchRenameRules(pattern = "c.txt"), zone
        )
        assertTrue(differentFolders.all { it.problem == null })
    }

    // M-5: on case-insensitive storages names that differ only in case are duplicates.
    @Test
    fun duplicatesDifferingOnlyInCaseAreReportedOnCaseInsensitiveStorage() {
        val items = listOf(file("x.txt"), file("y.txt"))
        val rules = search("x", "A")
        val sensitive = BatchRenamePlanner.preview(
            items, listOf("/dir", "/dir"), rules, zone, caseInsensitiveDuplicates = false
        )
        // x -> A.txt, y keeps y.txt: no duplicate on a case-sensitive storage.
        val items2 = listOf(file("x.txt"), file("a.txt"))
        val insensitive = BatchRenamePlanner.preview(
            items2, listOf("/dir", "/dir"), rules, zone, caseInsensitiveDuplicates = true
        )
        assertEquals(BatchRenameProblem.DUPLICATE, insensitive[0].problem)
        val exact = BatchRenamePlanner.preview(
            items2, listOf("/dir", "/dir"), rules, zone, caseInsensitiveDuplicates = false
        )
        assertNull(exact[0].problem)
        assertEquals(2, sensitive.size)
    }

    @Test
    fun caseInsensitiveSwapIsNotADuplicate() {
        val items = listOf(file("A.txt"), file("b.txt"))
        val previews = BatchRenamePlanner.preview(
            items, listOf("/dir", "/dir"),
            BatchRenameRules(
                mode = BatchRenameMode.SEARCH_REPLACE, search = "^(.)\\.txt$", regex = true,
                replacement = "$1.txt", searchFullName = true
            ),
            zone, caseInsensitiveDuplicates = true
        )
        assertTrue(previews.all { it.problem == null })
        val swap = BatchRenamePlanner.preview(
            listOf(file("Ab.txt"), file("ba.txt")), listOf("/dir", "/dir"),
            BatchRenameRules(
                mode = BatchRenameMode.SEARCH_REPLACE, search = "^(.)(.)\\.txt$", regex = true,
                replacement = "$2$1.txt", searchFullName = true
            ),
            zone, caseInsensitiveDuplicates = true
        )
        assertEquals(listOf("bA.txt", "ab.txt"), swap.map { it.newName })
        assertTrue(swap.all { it.problem == null })
    }

    // M-7: names the storage cannot take are reported in the preview.
    @Test
    fun tooLongNamesAreReported() {
        val items = listOf(file("a.txt"))
        val long = "x".repeat(252)
        assertEquals(
            BatchRenameProblem.TOO_LONG,
            preview(items, search("a", long)).single().problem
        )
        // 255 bytes are fine, also with multi-byte characters counted as bytes.
        assertNull(preview(items, search("a", "x".repeat(251))).single().problem)
        assertEquals(
            BatchRenameProblem.TOO_LONG,
            preview(items, search("a", "\u00e4".repeat(126))).single().problem
        )
    }

    @Test
    fun restrictedCharactersAndTrailingDotOrSpaceAreReported() {
        val items = listOf(file("a.txt"))
        fun problem(newBase: String, restricted: Boolean) = BatchRenamePlanner.preview(
            items, listOf("/dir"), search("a.txt", newBase, fullName = true), zone,
            restrictedCharacters = restricted
        ).single().problem
        for (name in listOf("a:b", "a?b", "a*b", "a|b", "a<b", "a>b", "a\"b", "a\\\\b", "a.", "a ")) {
            assertEquals(name, BatchRenameProblem.INVALID, problem(name, true))
            assertNull(name, problem(name, false))
        }
        assertNull(problem("a-b_c.txt", true))
    }
}
