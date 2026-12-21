package me.rerere.rikkahub.enhancement.cards

import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.replaceRegexes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class AssistantRegexDepthTest {
    private val scope = AssistantAffectScope.ASSISTANT
    private val rule = AssistantRegex(
        id = Uuid.random(),
        findRegex = "visible",
        replaceString = "filtered",
        affectingScope = setOf(scope),
        visualOnly = true,
    )

    @Test
    fun boundsAreInclusiveAndIndependent() {
        fun apply(min: Int?, max: Int?, depth: Int): String = "visible".replaceRegexes(
            Assistant(regexes = listOf(rule.copy(minDepth = min, maxDepth = max))),
            scope,
            visual = true,
            messageDepth = depth,
        )
        assertEquals("filtered", apply(1, 2, 1))
        assertEquals("filtered", apply(1, 2, 2))
        assertEquals("visible", apply(1, null, 0))
        assertEquals("visible", apply(null, 2, 3))
        assertEquals("filtered", apply(null, 0, 0))
        assertEquals("filtered", apply(null, null, 99))
    }

    @Test
    fun permanentTransformsIgnoreVisualDepthBounds() {
        val assistant = Assistant(regexes = listOf(rule.copy(visualOnly = false, minDepth = 1, maxDepth = 2)))
        assertEquals("filtered", "visible".replaceRegexes(assistant, scope, visual = false, messageDepth = 0))
        assertEquals("filtered", "visible".replaceRegexes(assistant, scope, visual = false, messageDepth = 3))
    }

    @Test
    fun olderBackupsDecodeWithoutDepthOrCardMode() {
        val old = Json.decodeFromString<AssistantRegex>("""{"id":"00000000-0000-0000-0000-000000000000"}""")
        assertNull(old.minDepth)
        assertNull(old.maxDepth)
        assertEquals(AssistantHtmlCardMode.FOLLOW_GLOBAL, Json.decodeFromString<Assistant>("{}").htmlCardMode)
        assertEquals("filtered", "visible".replaceRegexes(Assistant(regexes = listOf(rule)), scope, visual = true))
    }
}
