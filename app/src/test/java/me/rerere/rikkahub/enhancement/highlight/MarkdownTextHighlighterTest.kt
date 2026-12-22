package me.rerere.rikkahub.enhancement.highlight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextHighlighterTest {
    private val enabledConfig = TextHighlightConfig(enabled = true)

    @Test
    fun enablesChatHighlightingOnlyForConversationMessagesAndAllowedAssistants() {
        val restricted = enabledConfig.copy(assistantIds = setOf("allowed"))
        assertFalse(enabledConfig.isActiveInChat(inConversation = false, assistantId = null))
        assertFalse(restricted.isActiveInChat(inConversation = false, assistantId = "allowed"))
        assertFalse(restricted.isActiveInChat(inConversation = true, assistantId = "other"))
        assertTrue(restricted.isActiveInChat(inConversation = true, assistantId = "allowed"))
    }

    @Test
    fun preservesSlashDelimitedMathAndHighlightsSurroundingProse() {
        val inline = """\(【inline】\)"""
        val display = """\[【first】
            |【second】\]""".trimMargin()
        val output = MarkdownTextHighlighter.highlight("【before】 $inline $display 【after】", enabledConfig, dark = false)
        assertTrue(output.contains(inline))
        assertTrue(output.contains(display))
        assertTrue(output.contains("【before】</span>"))
        assertTrue(output.contains("【after】</span>"))
    }

    @Test(timeout = 2000)
    fun repeatedUnclosedDestinationsDoNotPreventHighlightingOrHideValidLinks() {
        val malformed = "x](".repeat(30_000)
        val valid = """[link](uri/(x)/"【title】 )")"""
        val output = MarkdownTextHighlighter.highlight("$malformed $valid 【prose】", enabledConfig, dark = false)
        assertTrue(output.contains(valid))
        assertTrue(output.endsWith("【prose】</span>"))
    }

    @Test
    fun returnsOriginalTextWhenDisabled() {
        val raw = "“台词”【系统】（动作）《书名》〔特殊〕"
        assertEquals(raw, MarkdownTextHighlighter.highlight(raw, TextHighlightConfig(enabled = false), dark = false))
    }

    @Test
    fun highlightsAllFiveDefaultPunctuationGroupsWithLightAndDarkColors() {
        val raw = "“台词”【系统】（动作）《书名》〔特殊〕"
        val light = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = false)
        val dark = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = true)

        assertTrue(light.contains("<span style=\"color:#9A5D10\">“台词”</span>"))
        assertTrue(light.contains("<span style=\"color:#A83B74\">【系统】</span>"))
        assertTrue(light.contains("<span style=\"color:#1D6FA5\">（动作）</span>"))
        assertTrue(light.contains("<span style=\"color:#4965B5\">《书名》</span>"))
        assertTrue(light.contains("<span style=\"color:#267B5A\">〔特殊〕</span>"))

        assertTrue(dark.contains("<span style=\"color:#EFC06E\">“台词”</span>"))
        assertTrue(dark.contains("<span style=\"color:#F08CC0\">【系统】</span>"))
        assertTrue(dark.contains("<span style=\"color:#74BEEF\">（动作）</span>"))
        assertTrue(dark.contains("<span style=\"color:#9BB4FF\">《书名》</span>"))
        assertTrue(dark.contains("<span style=\"color:#6FD6A8\">〔特殊〕</span>"))
    }

    @Test
    fun supportsBalancedNestedHighlighting() {
        val raw = "“快看【系统公告】和（她的笑意）！”"
        val rendered = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = false)
        assertEquals(
            "<span style=\"color:#9A5D10\">“快看<span style=\"color:#A83B74\">【系统公告】</span>和" +
                "<span style=\"color:#1D6FA5\">（她的笑意）</span>！”</span>",
            rendered,
        )
    }

    @Test
    fun skipsCodeBlocksInlineCodeMathHtmlTagsAndLinkUrls() {
        val raw = """
            ```kotlin
            val s = "不要着色" // 【不要着色】
            ```
            行内代码 `【不要着色】("也不要")` 和公式 ${'$'}f("x") = 【1】${'$'} 与 [链接](https://ex.com/【a】/("b"))。
            <span style="color:#FF0000">保留原标签</span> 和 “真正要着色的台词”。
        """.trimIndent()
        val rendered = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = false)

        assertTrue(rendered.contains("val s = \"不要着色\" // 【不要着色】"))
        assertTrue(rendered.contains("`【不要着色】(\"也不要\")`"))
        assertTrue(rendered.contains("${'$'}f(\"x\") = 【1】${'$'}"))
        assertTrue(rendered.contains("[链接](https://ex.com/【a】/(\"b\"))"))
        assertTrue(rendered.contains("<span style=\"color:#FF0000\">保留原标签</span>"))
        assertTrue(rendered.contains("<span style=\"color:#9A5D10\">“真正要着色的台词”</span>"))
    }

    @Test
    fun streamingModeHighlightsUnclosedTrailingCjkQuoteOnlyOnLastLine() {
        val raw = "第一行有未闭合的“半句\n第二行正在流式“输出台词"
        val streaming = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = true, streaming = true)
        val completed = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = true, streaming = false)

        assertTrue(streaming.startsWith("第一行有未闭合的“半句\n"))
        assertTrue(streaming.endsWith("<span style=\"color:#EFC06E\">“输出台词</span>"))
        assertFalse(completed.contains("<span"))
    }

    @Test
    fun customRulesSupportBoldItalicExcludeSymbolsAndMultiCharPairs() {
        val config = TextHighlightConfig(
            enabled = true,
            rules = listOf(
                TextHighlightRule(
                    id = "custom",
                    name = "提示",
                    pairs = parseSymbolPairsInput("<<|>>"),
                    lightColorHex = "#B8423A",
                    darkColorHex = "#FF8A80",
                    bold = true,
                    italic = true,
                    includeSymbols = false,
                ),
            ),
        )
        val rendered = MarkdownTextHighlighter.highlight("前面<<重要提示>>后面", config, dark = false)
        assertEquals("前面<<<span style=\"color:#B8423A;font-weight:bold;font-style:italic\">重要提示</span>>>后面", rendered)
    }

    @Test
    fun parsesAndFormatsSymbolPairInputs() {
        val pairs = parseSymbolPairsInput("【】 「」 “” <<|>>")
        assertEquals(
            listOf(
                SymbolPair("【", "】"),
                SymbolPair("「", "」"),
                SymbolPair("“", "”"),
                SymbolPair("<<", ">>"),
            ),
            pairs,
        )
        assertEquals("【】 「」 “” <<>>", formatSymbolPairs(pairs))
    }

    @Test
    fun angleBracketsAroundProseAreNotMistakenForHtmlTags() {
        val raw = "比较 a<b “真正台词” c>d 正常显示"
        val rendered = MarkdownTextHighlighter.highlight(raw, enabledConfig, dark = false)
        assertTrue(rendered.contains("<span style=\"color:#9A5D10\">“真正台词”</span>"))
    }

    @Test
    fun assistantScopeFiltersHighlightingCleanly() {
        val global = TextHighlightConfig(enabled = true, assistantIds = emptySet())
        assertTrue(global.isActiveForAssistant(null))
        assertTrue(global.isActiveForAssistant("novel"))

        val scoped = TextHighlightConfig(enabled = true, assistantIds = setOf("novel"))
        assertTrue(scoped.isActiveForAssistant("novel"))
        assertFalse(scoped.isActiveForAssistant("chat"))
        assertFalse(scoped.isActiveForAssistant(null))

        val disabled = scoped.copy(enabled = false)
        assertFalse(disabled.isActiveForAssistant("novel"))
    }
}
