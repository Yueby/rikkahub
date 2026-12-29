package me.rerere.rikkahub.data.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantLorebookRegexTest {
    @Test
    fun matchingFailureDoesNotPreventOtherKeywordsFromMatching() {
        val context = object : CharSequence by "a" {
            override fun get(index: Int): Char = throw StackOverflowError("simulated matcher failure")
        }
        val entry = PromptInjection.RegexInjection(keywords = listOf("a"), useRegex = true)
        assertFalse(entry.matchesKeyword("a", context))
        assertTrue(entry.isTriggered("a"))
    }
}
