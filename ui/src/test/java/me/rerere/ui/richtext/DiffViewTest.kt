package me.rerere.ui.richtext

import org.junit.Assert.assertEquals
import org.junit.Test

class DiffViewTest {
    @Test
    fun `hides headers but retains lines that resemble file headers`() {
        val diff = "--- a\n+++ b\n@@ -1 +1 @@\n---old\n+++new"
        assertEquals(DiffStats(1, 1), parseDiffStats(diff))
        assertEquals(
            listOf(
                DiffDisplayRow.Line(DiffRowKind.REMOVED, "--old"),
                DiffDisplayRow.Line(DiffRowKind.ADDED, "++new"),
            ),
            parseUnifiedDiffRows(diff, showFileHeader = false),
        )
    }

    @Test
    fun `separate hunks retain context and a gap without raw coordinates`() {
        val diff = "@@ -1,2 +1,2 @@\n first\n-old\n+new\n@@ -8 +8 @@\n-last\n+end"
        val rows = parseUnifiedDiffRows(diff)
        assertEquals(6, rows.size)
        assertEquals(listOf("first", "old", "new", "last", "end"), rows.filterIsInstance<DiffDisplayRow.Line>().map { it.text })
        assertEquals(true, rows[3] is DiffDisplayRow.ContextSeparator)
    }

    @Test
    fun `line within limit is unchanged`() {
        val line = "+" + "a".repeat(DIFF_LINE_MAX_CHARS - 1)
        assertEquals(line, truncateDiffLine(line))
    }

    @Test
    fun `long line is truncated with omitted count`() {
        assertEquals("+abc… +3 chars", truncateDiffLine("+abcdef", maxChars = 4))
    }

    @Test
    fun `surrogate pair is not split`() {
        assertEquals("+a… +3 chars", truncateDiffLine("+a\uD83D\uDE00b", maxChars = 3))
    }
}
