package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsReadPreviewTest {
    @Test
    fun matchesUseWindowRelativeOffsetsAndKeepUnicodeIntact() {
        val text = "未改动的内容".repeat(100) + "🌫渡船靠岸"
        val page = textPage(text, offset = 300, requestedLimit = 64, query = "渡船")
        val hit = parseReadTextHits(page, "渡船").single()
        assertTrue(hit.windowOffset > 0)
        assertEquals("渡船", hit.text.substring(hit.matchRanges.single()))
        assertEquals(text.indexOf("渡船"), hit.windowOffset + hit.matchRanges.single().first)
    }

    @Test
    fun redactedSearchResultsDoNotExposeOriginalCredentials() {
        val page = textPage("password=classified\n渡船靠岸", 0, 100, "渡船")
        val hit = parseReadTextHits(page, "渡船").single()
        assertFalse(hit.text.contains("classified"))
        assertEquals("渡船", hit.text.substring(hit.matchRanges.single()))
    }

    @Test
    fun credentialsStayHiddenForLeafAndObjectReads() {
        val value = JsonPrimitive("classified")
        assertTrue(isSensitiveSettingsLeaf("/providers/0/apiKey", value))
        assertTrue(isSensitiveSettingsLeaf("/assistants/0/customHeaders/0/value", value))
        assertFalse(isSensitiveSettingsLeaf("/lorebooks/0/entries/0/content", value))
        val obj = Json.parseToJsonElement("""{"name":"渡口","apiKey":"classified","description":"password=private-marker"}""")
        val display = redactElementForReadPreview(obj).toString()
        assertTrue(display.contains("渡口"))
        assertFalse(display.contains("classified"))
        assertFalse(display.contains("private-marker"))
    }
}
