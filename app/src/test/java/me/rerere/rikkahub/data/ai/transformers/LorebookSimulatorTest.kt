package me.rerere.rikkahub.data.ai.transformers

import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import me.rerere.rikkahub.ui.pages.extensions.LorebookEntryFilter
import me.rerere.rikkahub.ui.pages.extensions.filterLorebookEntries
import me.rerere.rikkahub.ui.pages.extensions.simulateLorebookTriggers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LorebookSimulatorTest {
    @Test
    fun searchMatchesNameKeywordsAndContentIgnoringCase() {
        val byName = RegexInjection(name = "Dragon")
        val byKeyword = RegexInjection(keywords = listOf("dragon lord"), enabled = false)
        val byContent = RegexInjection(content = "A DRAGON returns.", constantActive = true)
        val unrelated = RegexInjection()
        val entries = listOf(byName, byKeyword, byContent, unrelated)

        assertEquals(
            listOf(byName, byKeyword, byContent),
            filterLorebookEntries(entries, " DrAgOn ", LorebookEntryFilter.ALL)
        )
        assertEquals(listOf(byName, byContent), filterLorebookEntries(entries, "dragon", LorebookEntryFilter.ENABLED))
        assertEquals(listOf(byContent), filterLorebookEntries(entries, "", LorebookEntryFilter.CONSTANT))
        assertEquals(listOf(byKeyword), filterLorebookEntries(entries, "", LorebookEntryFilter.KEYWORD))
        assertEquals(entries, filterLorebookEntries(entries, " ", LorebookEntryFilter.ALL))
    }

    @Test
    fun previewsDisabledBookAndReportsReasonsInPriorityOrder() {
        val constant = RegexInjection(content = "Always", constantActive = true, priority = 2)
        val keyword = RegexInjection(
            content = "Keyword",
            keywords = listOf("dragon", "forest", "missing"),
            position = InjectionPosition.AT_DEPTH,
            injectDepth = 2,
            priority = 5,
        )
        val disabled = RegexInjection(content = "Disabled", constantActive = true, enabled = false)
        val book = Lorebook(enabled = false, entries = listOf(constant, keyword, disabled))

        val result = simulateLorebookTriggers(book, "A DRAGON enters the forest.")

        assertEquals(listOf(keyword, constant), result.matches.map { it.entry })
        assertEquals(listOf("dragon", "forest"), result.matches.first().matchedKeywords)
        assertTrue(result.matches.last().matchedKeywords.isEmpty())
        assertEquals(7, result.matches.first().characterCount)
        assertEquals(13, result.totalCharacters)
    }

    @Test
    fun respectsScanDepthCaseSensitivityAndInvalidRegex() {
        val regex = RegexInjection(keywords = listOf("[", "forest\\s+path"), useRegex = true, scanDepth = 2)
        val recentOnly = regex.copy(scanDepth = 1)
        val caseSensitive = regex.copy(caseSensitive = true)
        val invalidOnly = regex.copy(keywords = listOf("["))
        val book = Lorebook(entries = listOf(regex, recentOnly, caseSensitive, invalidOnly))

        val result = simulateLorebookTriggers(book, "FOREST path\n\nThe trail ends.")

        assertEquals(listOf(regex), result.matches.map { it.entry })
        assertEquals(listOf("forest\\s+path"), result.matches.single().matchedKeywords)
    }

    @Test
    fun treatsNegativeScanDepthLikeZero() {
        val legacy = RegexInjection(keywords = listOf("forest"), scanDepth = -4)
        val zero = legacy.copy(scanDepth = 0)
        val constant = legacy.copy(scanDepth = -1, constantActive = true)
        val result = simulateLorebookTriggers(Lorebook(entries = listOf(legacy, zero, constant)), "forest")

        assertEquals(listOf(constant), result.matches.map { it.entry })
    }

    @Test
    fun appliesAllSelectiveModesAfterMatchingThePrimaryKeyword() {
        val entry = RegexInjection(keywords = listOf("forest"), secondaryKeywords = listOf("river", "path"))
        val entries = (0..3).map { entry.copy(selectiveLogic = it) }
        val book = Lorebook(entries = entries)

        fun modes(input: String) = simulateLorebookTriggers(book, input).matches.map { it.entry.selectiveLogic }

        assertEquals(emptyList<Int>(), modes("river path"))
        assertEquals(listOf(1, 2), modes("forest"))
        assertEquals(listOf(0, 1), modes("forest river"))
        assertEquals(listOf(0, 3), modes("forest river path"))
        assertEquals(
            listOf("forest", "river"),
            simulateLorebookTriggers(book, "forest river").matches.first().matchedKeywords,
        )
    }

    @Test
    fun blankInputStillPreviewsConstantEntries() {
        val constant = RegexInjection(constantActive = true)
        val keyword = RegexInjection(keywords = listOf("forest"))
        val result = simulateLorebookTriggers(Lorebook(entries = listOf(constant, keyword)), " \n")

        assertEquals(listOf(constant), result.matches.map { it.entry })
        assertEquals(0, result.totalCharacters)
    }
}
