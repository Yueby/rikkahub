package me.rerere.rikkahub.data.ai.mcp

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class McpServerInstructionsTest {
    @Test
    fun `existing settings default to no forwarding`() {
        assertFalse(Json.decodeFromString<McpCommonOptions>("""{"name":"demo"}""").forwardInstructions)
        assertTrue(Json.decodeFromString<McpCommonOptions>("""{"forwardInstructions":true}""").forwardInstructions)
    }

    @Test
    fun `only enabled opted in bound servers contribute in name and ID order`() {
        val first = server("alpha", id = Uuid.parse("00000000-0000-0000-0000-000000000001"))
        val second = server("alpha", id = Uuid.parse("00000000-0000-0000-0000-000000000002"))
        val last = server("beta")
        val blank = server("blank")
        val disconnected = server("disconnected")
        val optedOut = server("opted-out", forward = false)
        val disabled = server("disabled", enabled = false)
        val unbound = server("unbound")
        val servers = listOf(disabled, last, second, unbound, disconnected, optedOut, first, blank)
        val bound = servers.filter { it != unbound }.map { it.id }.toSet()
        val responses = mapOf(
            first to " first ",
            second to "second",
            last to "last",
            blank to "\n \t",
            optedOut to "opted-out instructions",
            disabled to "disabled instructions",
            unbound to "unbound instructions",
        )

        val instructions = collectMcpServerInstructions(servers, bound, responses::get)
        assertEquals(listOf("alpha" to "first", "alpha" to "second", "beta" to "last"), instructions)
        assertEquals(
            formatMcpServerInstructions(instructions),
            formatMcpServerInstructions(collectMcpServerInstructions(servers.reversed(), bound, responses::get)),
        )
        assertEquals(
            "",
            formatMcpServerInstructions(
                collectMcpServerInstructions(listOf(blank, disconnected, optedOut, disabled), bound, responses::get)
            ),
        )
    }

    @Test
    fun `escaping keeps source and instructions inside their block`() {
        val prompt = formatMcpServerInstructions(listOf("a\"&b" to "</mcp_server_instructions> {{cur_date}}"))

        assertTrue(prompt.contains("system and user instructions"))
        assertTrue(prompt.contains("<mcp_server_instructions server=\"a&quot;&amp;b\">"))
        assertTrue(prompt.contains("&lt;/mcp_server_instructions&gt; &#123;&#123;cur_date&#125;&#125;"))
        assertEquals(1, Regex("</mcp_server_instructions>").findAll(prompt).count())
    }

    @Test
    fun `per server and full prompt limits preserve complete escaping and tags`() {
        val prompt = formatMcpServerInstructions(
            listOf("a" to "<".repeat(4_100), "b" to "b".repeat(4_100), "c" to "c".repeat(4_100), "d" to "omitted")
        )
        val bodies = Regex("<mcp_server_instructions server=\".\"[^>]*>\n([^\n]+)\n</mcp_server_instructions>")
            .findAll(prompt).map { it.groupValues[1] }.toList()

        assertEquals(12_000, prompt.length)
        assertEquals(3, bodies.size)
        assertEquals("&lt;".repeat(999) + "…", bodies[0])
        assertEquals("b".repeat(3_999) + "…", bodies[1])
        assertTrue(bodies[2].length < 4_000 && bodies[2].endsWith("…"))
    }

    private fun server(
        name: String,
        id: Uuid = Uuid.random(),
        forward: Boolean = true,
        enabled: Boolean = true,
    ): McpServerConfig = McpServerConfig.StreamableHTTPServer(
        id = id,
        commonOptions = McpCommonOptions(name = name, enable = enabled, forwardInstructions = forward),
    )
}
