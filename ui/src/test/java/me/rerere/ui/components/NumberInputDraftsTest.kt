package me.rerere.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NumberInputDraftsTest {
    @Test
    fun incompleteOrRejectedInputRemainsVisibleUntilRestored() {
        val drafts = NumberInputDrafts()
        val threshold = NumberInputField(0.5f, drafts)
        val allowed = { value: Float -> value in 0f..1f }

        for (text in listOf("", "-", "0.", "1.1")) {
            assertNull(threshold.edit(text, allowed))
            assertEquals(text, threshold.text)
            assertTrue(drafts.hasErrors)
        }
        assertEquals(0.5f, threshold.edit("0.5", allowed))
        assertFalse(drafts.hasErrors)
    }

    @Test
    fun correctingOrRemovingOneFieldDoesNotClearAnotherError() {
        val drafts = NumberInputDrafts()
        val padding = NumberInputField(300, drafts)
        val silence = NumberInputField(500, drafts)
        assertNull(padding.edit("1.2") { it in 0..2000 })
        assertNull(silence.edit("99999999999") { it in 100..5000 })
        assertEquals(300, padding.edit("300") { it in 0..2000 })
        assertTrue(drafts.hasErrors)
        silence.dispose()
        assertFalse(drafts.hasErrors)
    }
}
