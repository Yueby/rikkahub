package me.rerere.rikkahub.ui.pages.assistant.detail

import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomBodyDraftsTest {
    @Test
    fun invalidTextFollowsItsRowAndRestoringTheOriginalValueClearsTheError() {
        val drafts = CustomBodyDrafts()
        val original = JsonPrimitive(1)
        assertNull(drafts.edit(1, original, "{"))
        assertTrue(drafts.hasErrors)
        assertEquals("{", drafts.get(1, original)?.text)

        drafts.removeAt(0)
        assertEquals("{", drafts.get(0, original)?.text)
        assertNull(drafts.get(1, original))
        assertEquals(original, drafts.edit(0, original, "1"))
        assertFalse(drafts.hasErrors)

        assertNull(drafts.edit(0, original, "["))
        drafts.removeAt(0)
        assertFalse(drafts.hasErrors)
    }
}
