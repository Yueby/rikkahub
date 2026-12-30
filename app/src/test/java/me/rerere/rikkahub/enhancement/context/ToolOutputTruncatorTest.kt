package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolOutputTruncatorTest {
    @Test
    fun boundsAllExecutionPathsWithoutMixingTheirResults() = runBlocking {
        val long = "x".repeat(5_000)
        val tool = Tool(
            name = "workspace_edit_file",
            description = "",
            executeAuto = { listOf(UIMessagePart.Text("auto$long")) },
            executeReviewed = { _, allowed ->
                check(allowed())
                listOf(UIMessagePart.Text("reviewed$long"))
            },
        ) { listOf(UIMessagePart.Text("approved$long")) }
        val wrapped = wrapToolWithInlineTruncation(tool)
        assertEquals(
            UIMessagePart.Text(truncateToolText("auto$long")),
            checkNotNull(wrapped.executeAuto)(JsonNull).single()
        )
        assertEquals(UIMessagePart.Text(truncateToolText("approved$long")), wrapped.execute(JsonNull).single())
        assertEquals(
            UIMessagePart.Text(truncateToolText("reviewed$long")),
            checkNotNull(wrapped.executeReviewed)(JsonNull) { true }.single(),
        )
    }

    @Test
    fun keepsStructuredToolEnvelopesIntact() = runBlocking {
        val json = """{"contents":"${"x".repeat(24_000)}"}"""
        val array = "[$json]"
        assertEquals(json, truncateToolText(json))
        assertEquals(array, truncateToolText(array))
        val raw = ("x".repeat(1_000) + "\n").repeat(30)
        val tool = Tool("scrape_web", "") { listOf(UIMessagePart.Text(json), UIMessagePart.Text(raw)) }
        val output = wrapToolWithInlineTruncation(tool).execute(JsonNull)
        assertEquals(UIMessagePart.Text(json), output.first())
        assertEquals(UIMessagePart.Text(truncateToolText(raw)), output.last())
    }

    @Test
    fun capsLongLinesAndKeepsBothEnds() {
        val text = "head" + "a".repeat(5_000) + "tail"
        val result = truncateToolText(text)
        assertTrue(result.length <= 2_000)
        assertTrue(result.startsWith("head"))
        assertTrue(result.endsWith("tail"))
        val marker = checkNotNull(Regex("""\[\.\.\. 已截断 (\d+) 字符 \.\.\.\]""").find(result))
        assertEquals(text.length, result.length - marker.value.length + marker.groupValues[1].toInt())
    }

    @Test
    fun capsTotalLengthAndPreservesSearchOutput() = runBlocking {
        val text = "head\n" + "a".repeat(1_000).plus("\n").repeat(30) + "tail"
        val result = truncateToolText(text)
        assertTrue(result.length <= 20_000)
        assertTrue(result.startsWith("head"))
        assertTrue(result.endsWith("tail"))
        assertTrue("\n\n[... 已截断" in result)
        val search = Tool("search_web", "") { listOf(UIMessagePart.Text(text)) }
        assertSame(search, wrapToolWithInlineTruncation(search))
        val scrape = wrapToolWithInlineTruncation(search.copy(name = "scrape_web"))
        assertEquals(result, (scrape.execute(JsonNull).single() as UIMessagePart.Text).text)
    }
}
