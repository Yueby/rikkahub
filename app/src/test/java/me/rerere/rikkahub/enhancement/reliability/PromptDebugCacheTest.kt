package me.rerere.rikkahub.enhancement.reliability

import me.rerere.ai.provider.ToolDeclarationMetrics
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptDebugCacheTest {
    @After
    fun clear() = PromptDebugCache.clear()

    @Test
    fun declarationMetricsBelongOnlyToTheMatchingRequestAndLeaveMessageTotalsUnchanged() {
        val messages = listOf(UIMessage.user("12345678"))
        val first = checkNotNull(PromptDebugCache.record("chat", "model", messages, toolsFingerprint = "a"))
        val current = checkNotNull(PromptDebugCache.record("chat", "model", messages, toolsFingerprint = "a"))
        val before = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertNull(before.toolDeclarations)
        assertEquals(2, before.estimatedTotalTokens)
        assertEquals(2, before.estimatedPrefixTokens)
        val metrics = ToolDeclarationMetrics(2, 400, 100, 1)
        current(metrics)
        first(ToolDeclarationMetrics(0, 0, 0, 0))
        assertEquals(before.copy(toolDeclarations = metrics), PromptDebugCache.diagnose("chat"))

        PromptDebugCache.record("chat", "model", messages, toolsFingerprint = "b")
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, PromptDebugCache.diagnose("chat")?.divergenceKind)
        assertNull(PromptDebugCache.diagnose("chat")?.toolDeclarations)
        PromptDebugCache.clear("chat")
        current(metrics)
        assertNull(PromptDebugCache.diagnose("chat"))
    }

    @Test
    fun keepsTwelveTrendPointsAndAccumulatesReuseUntilCleared() {
        val prompt = listOf(UIMessage.user("12345678"))
        repeat(14) { PromptDebugCache.record("chat", "model", prompt) }
        PromptDebugCache.record("other", "model", prompt)
        PromptDebugCache.record("chat", "next-model", prompt)

        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(12, diagnosis.trend.size)
        assertTrue(diagnosis.trend.dropLast(1).all { it.hitRatePercent == 100 })
        val last = diagnosis.trend.last()
        assertEquals("next-model", last.modelId)
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, last.divergenceKind)
        assertEquals(0, last.hitRatePercent)
        assertEquals(0, last.estimatedPrefixTokens)
        assertEquals(2, last.estimatedTotalTokens)
        assertEquals(diagnosis.recordedAt, last.recordedAt)
        assertEquals(26L, diagnosis.cumulativeSavedTokens)

        PromptDebugCache.clear("chat")
        assertNull(PromptDebugCache.diagnose("chat"))
        assertEquals(1, PromptDebugCache.diagnose("other")?.trend?.size)
        PromptDebugCache.record("chat", "next-model", prompt)
        val fresh = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.FIRST_REQUEST, fresh.trend.single().divergenceKind)
        assertEquals(0L, fresh.cumulativeSavedTokens)
        PromptDebugCache.clear()
        assertNull(PromptDebugCache.diagnose("other"))
    }

    @Test
    fun masksToolArgumentsWhileTrackingTheirChanges() {
        fun message(token: String) = UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("1", "test", """{"nested":{"apiKey":"$token"}}"""),
        ))
        PromptDebugCache.record("chat", "model", listOf(message("fixture-first")))
        PromptDebugCache.record("chat", "model", listOf(message("fixture-second")))
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, diagnosis.divergenceKind)
        assertTrue("apiKey" in diagnosis.messages.single().message.fullText)
        assertTrue("fixture-" !in diagnosis.messages.single().message.fullText)
        assertTrue("fixture-" !in diagnosis.beforeSnippet.orEmpty())
    }

    @Test
    fun replacingAnImageAndGrowingTrailingTextChangesThePrefix() {
        fun message(url: String, text: String) = UIMessage.user("").copy(
            parts = listOf(UIMessagePart.Image(url), UIMessagePart.Text(text)),
        )
        PromptDebugCache.record("chat", "model", listOf(message("file:///one.png", "fixture")))
        PromptDebugCache.record("chat", "model", listOf(message("file:///two.png", "fixture continued")))
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, PromptDebugCache.diagnose("chat")?.divergenceKind)
        PromptDebugCache.record("chat", "model", listOf(message("file:///two.png", "fixture continued again")))
        assertEquals(PrefixDivergenceKind.PREFIX_APPENDED, PromptDebugCache.diagnose("chat")?.divergenceKind)
    }

    @Test
    fun boundsRetainedTextAndPreservesFullMessageCounts() {
        PromptDebugCache.record("chat", "model", List(12) { UIMessage.user("a".repeat(20_000)) })
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        val messages = diagnosis.messages.map { it.message }
        assertEquals(16_000, messages.first().fullText.length)
        assertTrue(messages.first().fullText.endsWith("[truncated]"))
        assertTrue(messages.all { it.fullText.length <= 16_000 })
        assertTrue(messages.sumOf { it.fullText.length + it.preview.length } <= 128_000)
        assertTrue(messages.last().fullText.isEmpty())
        assertTrue(messages.all { it.charCount == 20_000 && it.estimatedTokens == 5_000 })
        assertEquals(60_000, diagnosis.estimatedTotalTokens)
    }

    @Test
    fun attributesFullPromptBeforeTruncation() {
        val system = "s".repeat(20_000)
        val memory = "<memory_system>profile</memory_system>" +
            "<memory_format>format</memory_format>" +
            "<memory_pre_recall>recall</memory_pre_recall>"
        val document = "<UploadFile name=\"a\">contents</UploadFile><image_file_ocr>ocr</image_file_ocr>"
        val lorebook = "<lorebook_context>world facts</lorebook_context>"
        val extension = "<extension_context>plugin output</extension_context>"
        val messages =
            listOf(UIMessage.system(system + memory + lorebook)) +
                List(8) { UIMessage.user("h".repeat(20_000)) } +
                UIMessage.user(document + extension + "user").let {
                    it.copy(parts = it.parts + UIMessagePart.Document("file:///a", "a"))
                } +
                UIMessage.assistant("").copy(
                    parts = listOf(UIMessagePart.Tool("1", "lookup", "{}"), UIMessagePart.Reasoning("think")),
                )
        PromptDebugCache.record("chat", "model", messages)
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertTrue(diagnosis.messages.first().message.fullText.endsWith("[truncated]"))
        assertTrue(diagnosis.messages.last().message.fullText.isEmpty())
        fun tokens(text: String) = (text.length + 3) / 4
        val expected = PromptTokenBreakdown(
            systemTokens = tokens(system),
            memoryTokens = tokens(memory),
            documentTokens = tokens(document + "[document: a]"),
            toolTokens = tokens("[lookup:1] {}\n"),
            historyTokens = tokens("h".repeat(160_000) + "userthink"),
            lorebookTokens = tokens(lorebook),
            extensionTokens = tokens(extension),
        )
        val actual = diagnosis.tokenBreakdown
        assertTrue(kotlin.math.abs(expected.systemTokens - actual.systemTokens) <= 2)
        assertTrue(kotlin.math.abs(expected.memoryTokens - actual.memoryTokens) <= 1)
        assertTrue(kotlin.math.abs(expected.documentTokens - actual.documentTokens) <= 1)
        assertTrue(kotlin.math.abs(expected.toolTokens - actual.toolTokens) <= 1)
        assertTrue(kotlin.math.abs(expected.historyTokens - actual.historyTokens) <= 1)
        assertTrue(kotlin.math.abs(expected.lorebookTokens - actual.lorebookTokens) <= 1)
        assertTrue(kotlin.math.abs(expected.extensionTokens - actual.extensionTokens) <= 1)
        assertEquals(diagnosis.estimatedTotalTokens, actual.totalTokens)
    }

    @Test
    fun reconcilesRoundingForManyTinyMessagesAndMultipartMessages() {
        val tiny = List(100) { UIMessage.user("a") }
        val multipart = UIMessage.user("").copy(parts = List(5) { UIMessagePart.Text("b") })
        PromptDebugCache.record("chat", "model", tiny + multipart)
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(103, diagnosis.estimatedTotalTokens)
        assertEquals(diagnosis.estimatedTotalTokens, diagnosis.tokenBreakdown.totalTokens)
        assertEquals(103, diagnosis.tokenBreakdown.historyTokens)
    }

    @Test
    fun clearsOneConversationOrAllDiagnostics() {
        PromptDebugCache.record("first", "model", emptyList())
        PromptDebugCache.record("second", "model", emptyList())
        PromptDebugCache.clear("first")
        assertNull(PromptDebugCache.diagnose("first"))
        checkNotNull(PromptDebugCache.diagnose("second"))
        PromptDebugCache.clear()
        assertNull(PromptDebugCache.diagnose("second"))
    }

    @Test
    fun reportsFirstRequestAndFullHitWhenMessagesAreAppended() {
        val first = listOf(UIMessage.system("system"), UIMessage.user("你好"))
        PromptDebugCache.record("chat", "model", first)
        val initial = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.FIRST_REQUEST, initial.divergenceKind)
        assertEquals(2, initial.messages.last().message.estimatedTokens)
        PromptDebugCache.record("chat", "model", first + UIMessage.assistant("answer"))
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.APPEND_ONLY, diagnosis.divergenceKind)
        assertEquals(100, diagnosis.hitRatePercent)
        assertEquals(2, diagnosis.commonPrefixMessages)
    }

    @Test
    fun flagsPrefixInvalidationWhenToolDefinitionsChange() {
        val messages = listOf(UIMessage.system("system"), UIMessage.user("hello"))
        PromptDebugCache.record("chat", "model", messages, toolsFingerprint = "tool_a|desc|schema1")
        PromptDebugCache.record(
            "chat",
            "model",
            messages + UIMessage.assistant("hi"),
            toolsFingerprint = "tool_a|desc|schema1\ntool_b|desc|schema2",
        )
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, diagnosis.divergenceKind)
        assertEquals(0, diagnosis.hitRatePercent)
        assertEquals("工具定义发生变化，前缀缓存重新计算", diagnosis.divergenceSummary)
        assertNull(diagnosis.beforeSnippet)
        assertNull(diagnosis.afterSnippet)
    }

    @Test
    fun locatesMidConversationChangeAndMasksBinary() {
        val before = listOf(UIMessage.system("system"), UIMessage.user("price 10"), UIMessage.assistant("answer"))
        PromptDebugCache.record("chat", "model", before)
        PromptDebugCache.record("chat", "model", before.toMutableList().apply {
            this[1] = UIMessage.user("price 20")
            add(UIMessage.user("data:application/octet-stream;base64,QUJD").let {
                it.copy(parts = it.parts + UIMessagePart.Image("data:image/png;base64,AABB"))
            })
        })
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, diagnosis.divergenceKind)
        assertEquals(1, diagnosis.divergenceIndex)
        assertEquals("第 2 条消息在第 6 字处发生内容变化", diagnosis.divergenceSummary)
        assertEquals("price 10", diagnosis.beforeSnippet)
        assertEquals("price 20", diagnosis.afterSnippet)
        assertEquals("[binary]\n[image]", diagnosis.messages.last().message.fullText)
    }

    @Test
    fun evictsLeastRecentlyUsedConversation() {
        repeat(8) { PromptDebugCache.record("$it", "model", emptyList()) }
        checkNotNull(PromptDebugCache.diagnose("0"))
        PromptDebugCache.record("8", "model", emptyList())
        assertNull(PromptDebugCache.diagnose("1"))
        checkNotNull(PromptDebugCache.diagnose("0"))
    }

    @Test
    fun detectsAppendedTextAndRedactedImageReplacement() {
        fun imageMessage(payload: String) = UIMessage.user("").copy(
            parts = listOf(UIMessagePart.Image("data:image/png;base64,$payload")),
        )
        val first = imageMessage("AAA")
        PromptDebugCache.record("chat", "model", listOf(first, UIMessage.user("question")))
        PromptDebugCache.record("chat", "model", listOf(first, UIMessage.user("question continued")))
        assertEquals(PrefixDivergenceKind.PREFIX_APPENDED, PromptDebugCache.diagnose("chat")?.divergenceKind)
        PromptDebugCache.record("chat", "model", listOf(imageMessage("BBB"), UIMessage.user("question continued")))
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, diagnosis.divergenceKind)
        assertEquals(0, diagnosis.commonPrefixMessages)
    }

    @Test
    fun detectsToolPartAppendedToTruncatedMessage() {
        val before = UIMessage.assistant("").copy(parts = listOf(
            UIMessagePart.Tool("1", "settings_get", "{}", output = listOf(UIMessagePart.Text("a".repeat(20_000)))),
        ))
        val after = before.copy(parts = before.parts + UIMessagePart.Tool("2", "settings_update", "{}"))
        PromptDebugCache.record("chat", "model", listOf(before))
        val previous = checkNotNull(PromptDebugCache.diagnose("chat"))
        PromptDebugCache.record("chat", "model", listOf(after))
        val diagnosis = checkNotNull(PromptDebugCache.diagnose("chat"))
        assertEquals(PrefixDivergenceKind.PREFIX_APPENDED, diagnosis.divergenceKind)
        assertEquals(previous.estimatedTotalTokens, diagnosis.estimatedPrefixTokens)
        assertEquals(100, diagnosis.hitRatePercent)
        assertNull(diagnosis.beforeSnippet)
        assertNull(diagnosis.afterSnippet)
    }

    @Test
    fun detectsToolOutputReplacementEvenWhenNewPartsAreAppended() {
        val tool = UIMessagePart.Tool(
            "1",
            "settings_get",
            "{}",
            output = listOf(UIMessagePart.Text("a".repeat(20_000)))
        )
        val before = UIMessage.assistant("").copy(parts = listOf(tool))
        val appended = UIMessagePart.Tool("2", "settings_update", "{}")
        PromptDebugCache.record("chat", "model", listOf(before))

        for (position in listOf(10, 19_999)) {
            val changedText = "a".repeat(position) + "b" + "a".repeat(19_999 - position)
            val changedTool = tool.copy(output = listOf(UIMessagePart.Text(changedText)))
            PromptDebugCache.record("chat", "model", listOf(before.copy(parts = listOf(changedTool, appended))))
            assertEquals(PrefixDivergenceKind.CONTENT_CHANGED, PromptDebugCache.diagnose("chat")?.divergenceKind)
            PromptDebugCache.record("chat", "model", listOf(before))
        }
    }
}
