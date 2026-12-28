package me.rerere.rikkahub.enhancement.settingsagent

import me.rerere.ui.richtext.DiffDisplayRow
import me.rerere.ui.richtext.DiffRowKind
import org.junit.Assert.*
import org.junit.Test

class ExpandableTextDiffTest {
    @Test
    fun longSingleLineFocusAndExpansionPreserveBothSides() {
        val prefix = "前" + "🌙".repeat(980)
        val suffix = "故事结尾".repeat(300)
        val old = prefix + "🌄旧" + suffix
        val new = prefix + "🌅新内容" + suffix
        val doc = checkNotNull(buildExpandableTextDiff(old, new))
        val compact = doc.toDisplayRows(emptySet())
        val hidden = compact.filterIsInstance<DiffDisplayRow.CollapsedContext>().map { it.id }.toSet()
        assertEquals(2, hidden.size)
        val visible = compact.filterIsInstance<DiffDisplayRow.Line>()
        assertTrue(visible.single { it.kind == DiffRowKind.REMOVED }.text.contains("🌄旧"))
        assertTrue(visible.single { it.kind == DiffRowKind.ADDED }.text.contains("🌅新内容"))
        val expanded = doc.toDisplayRows(hidden).filterIsInstance<DiffDisplayRow.Line>()
        assertTrue(expanded.all { it.text.encodeToByteArray().decodeToString() == it.text })
        assertEquals(old, expanded.filterNot { it.kind == DiffRowKind.ADDED }.joinToString("") { it.text })
        assertEquals(new, expanded.filterNot { it.kind == DiffRowKind.REMOVED }.joinToString("") { it.text })
    }

    @Test
    fun unchangedContextFoldsIndependentlyAroundMultipleChanges() {
        val old = List(40) { "line $it" }
        val new = old.toMutableList().apply {
            this[8] = "first"
            this[29] = "second"
        }
        val doc = checkNotNull(buildExpandableTextDiff(old.joinToString("\r\n"), new.joinToString("\n")))
        assertEquals(2, doc.additions)
        assertEquals(2, doc.deletions)
        val ids = doc.toDisplayRows(emptySet()).filterIsInstance<DiffDisplayRow.CollapsedContext>().map { it.id }
        assertEquals(3, ids.size)
        assertEquals(2, doc.toDisplayRows(setOf(ids[1])).count { it is DiffDisplayRow.CollapsedContext })
        val rows = doc.toDisplayRows(ids.toSet()).filterIsInstance<DiffDisplayRow.Line>()
        assertEquals(old, rows.filterNot { it.kind == DiffRowKind.ADDED }.map { it.text })
        assertEquals(new, rows.filterNot { it.kind == DiffRowKind.REMOVED }.map { it.text })
    }

    @Test
    fun additionsRemovalsAndLargeReplacementsKeepAllChangedLines() {
        assertNull(buildExpandableTextDiff("same", "same"))
        assertNull(buildExpandableTextDiff(null, null))
        assertEquals(2, buildExpandableTextDiff(null, "a\nb\n")?.additions)
        assertEquals(2, buildExpandableTextDiff("a\nb\n", null)?.deletions)
        val old = List(450) { "old $it" }
        val new = List(470) { "new $it" }
        val doc = checkNotNull(buildExpandableTextDiff(old.joinToString("\n"), new.joinToString("\n")))
        val block = doc.blocks.single() as TextDiffBlock.Change
        assertEquals(old, block.removed)
        assertEquals(new, block.added)
    }
}
