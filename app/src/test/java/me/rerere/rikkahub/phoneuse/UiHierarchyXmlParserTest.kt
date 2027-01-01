package me.rerere.rikkahub.phoneuse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiHierarchyXmlParserTest {
    @Test
    fun `clips bounds and skips elements that are outside the display or belong to this app`() {
        val screen = parse(
            """
            <node package="own" text="overlay" bounds="[0,0][10,10]" />
            <node package="demo" class="android.widget.Button" clickable="true" resource-id="demo:id/action" bounds="[-10,5][400,25]" />
            <node package="demo" text="outside" bounds="[0,400][10,450]" />
            <node package="demo" text="bad" bounds="[0,0][9999999999999,20]" />
            """.trimIndent()
        )
        val element = screen.elements.single()
        assertEquals(setOf("demo"), screen.packages)
        assertEquals("demo", screen.packageName)
        assertEquals("Button", element.className)
        assertEquals("action", element.resourceId)
        assertEquals(listOf(0, 5, 100, 25), listOf(element.left, element.top, element.right, element.bottom))
    }

    @Test
    fun `merges three descendant labels and still lists interactive children`() {
        val screen = parse(
            """
            <node clickable="true" bounds="[0,0][50,50]">
              <node text="A" bounds="[0,0][30,30]" />
              <node content-desc="B" bounds="[0,0][30,30]" />
              <node text="C" bounds="[0,0][30,30]" />
              <node text="D" bounds="[0,0][30,30]" />
              <node text="Next" clickable="true" bounds="[0,0][30,30]" />
            </node>
            """.trimIndent()
        )
        assertEquals(listOf("A B C", "Next"), screen.elements.map { it.label })
    }

    @Test
    fun `reads editable checked scrollable and focused flags and omits password text`() {
        val screen = parse(
            """
            <node class="android.widget.AutoCompleteTextView" focused="true" text="value" password="true" bounds="[0,0][50,50]" />
            <node checkable="true" checked="false" scrollable="true" bounds="[0,0][50,50]" />
            """.trimIndent()
        )
        val (input, checkbox) = screen.elements
        assertTrue(input.editable)
        assertTrue(input.focused)
        assertEquals("", input.label)
        assertNull(input.checked)
        assertEquals(false, checkbox.checked)
        assertTrue(checkbox.scrollable)
    }

    @Test
    fun `caps the elements at 150 while collecting packages beyond the cap`() {
        val node = "<node package=\"demo\" text=\"${"a".repeat(100)}\" bounds=\"[0,0][50,50]\" />"
        val withinLimit = parse(node.repeat(150))
        assertFalse(withinLimit.truncated)
        assertEquals(81, withinLimit.elements.first().label.length)

        val beyondLimit = parse(node.repeat(150) + node.replace("demo", "another.app"))
        assertTrue(beyondLimit.truncated)
        assertEquals((0..149).toList(), beyondLimit.elements.map { it.index })
        assertEquals(setOf("demo", "another.app"), beyondLimit.packages)
    }

    @Test
    fun `malformed XML and document types are ignored`() {
        assertTrue(parse("<node>").elements.isEmpty())
        val screen = UiHierarchyXmlParser.parse(
            """<!DOCTYPE hierarchy [<!ENTITY value SYSTEM "file:///dev/null">]><hierarchy><node text="&value;" bounds="[0,0][10,10]" /></hierarchy>""",
            "own",
            100,
            200,
        )
        assertTrue(screen.elements.isEmpty())
    }

    private fun parse(nodes: String) = UiHierarchyXmlParser.parse("<hierarchy>$nodes</hierarchy>", "own", 100, 200)
}
