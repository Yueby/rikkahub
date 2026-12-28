package me.rerere.rikkahub.data.ai.mcp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mcp4k.types.CallToolResult
import mcp4k.types.TextContent
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.validateMcpToolNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolCallTest {
    private fun call(block: suspend () -> CallToolResult): String = runBlocking {
        val parts = executeMcpCall({ error("Unexpected image") }, block)
        (parts.single() as UIMessagePart.Text).text
    }

    @Test
    fun `success passes through and server failures have bounded nonblank errors`() {
        assertEquals("ok", call { CallToolResult(content = listOf(TextContent("ok"))) })
        for (text in listOf("", "Bad path\n    at private.stack", "x".repeat(6000))) {
            val json = Json.parseToJsonElement(call {
                CallToolResult(content = listOf(TextContent(text)), isError = true)
            }).jsonObject
            val error = json.getValue("error").jsonPrimitive
            assertTrue(error.isString && error.content.isNotBlank() && error.content.length <= 512)
            assertFalse(error.content.contains("private.stack"))
            if (text.startsWith("Bad")) assertEquals("Bad path", error.content)
        }
    }

    @Test
    fun `structured errors take precedence and non-object details fall back to text`() {
        fun errorMessage(details: String): String {
            val result = call {
                CallToolResult(
                    content = listOf(TextContent("fallback")),
                    structuredContent = Json.parseToJsonElement(details),
                    isError = true,
                )
            }
            val json = Json.parseToJsonElement(result).jsonObject
            assertEquals("mcp_tool_error", json.getValue("code").jsonPrimitive.content)
            return json.getValue("error").jsonPrimitive.content
        }

        assertEquals("Bad path", errorMessage("""{"error":"Bad path"}"""))
        assertEquals("fallback", errorMessage("[]"))
    }

    @Test
    fun `unexpected call failures do not expose exception details`() {
        val result = call { error("private token") }
        assertEquals("mcp_call_failed", Json.parseToJsonElement(result).jsonObject.getValue("code").jsonPrimitive.content)
        assertFalse(result.contains("private token"))
    }

    @Test
    fun `credentials in a server error are not sent to the model`() {
        val result = call {
            CallToolResult(
                content = listOf(TextContent("Rejected https://example.com/?api_key=private-value")),
                isError = true
            )
        }
        assertTrue(result.contains("Rejected"))
        assertFalse(result.contains("private-value"))
    }

    @Test
    fun `unavailable server offers recovery without exception details and cancellation propagates`() {
        val result = call { throw McpClientUnavailableException("private server id") }
        val json = Json.parseToJsonElement(result).jsonObject
        assertEquals("mcp_unavailable", json.getValue("code").jsonPrimitive.content)
        assertTrue(json.getValue("error").jsonPrimitive.content.contains("Reconnect"))
        assertFalse(result.contains("private"))
        assertThrows(CancellationException::class.java) { call { throw CancellationException() } }
    }

    @Test
    fun `same tool name on distinct servers is valid but duplicate final names fail with recovery`() {
        validateMcpToolNames(listOf("mcp__a__read", "mcp__b__read"))
        val failure = assertThrows(IllegalStateException::class.java) {
            validateMcpToolNames(listOf("mcp__a__read", "mcp__a__read"))
        }
        assertTrue(failure.message.orEmpty().contains("mcp__a__read"))
        assertTrue(failure.message.orEmpty().contains("Rename"))
    }
}
