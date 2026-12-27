package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Lorebook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SettingsReadTargetTest {
    private fun target(path: String, json: String, query: String? = null, settings: Settings? = null) =
        resolveSettingsReadTarget(path, Json.parseToJsonElement(json).jsonObject, query, settings)

    @Test
    fun historicalNamesTakePrecedenceOverCurrentSettings() {
        val book = Lorebook(name = "已重命名")
        val settings = Settings(lorebooks = listOf(book))
        val result = """{"value":{"name":"生态｜真实活人感","entries":[]}}"""
        for (path in listOf("/lorebooks/[id=${book.id}]", "/lorebooks[id=${book.id}]", "/lorebooks/0")) {
            val read = requireNotNull(target(path, result, settings = settings))
            assertEquals(R.string.ex_agent_read_lorebook, read.action)
            assertNull(read.label)
            assertEquals("生态｜真实活人感", read.name)
        }
        assertNull(target("/lorebooks/0", """{"value":{}}""", settings = settings)?.name)
        assertEquals("#1", target("/lorebooks/0", """{"value":{}}""", settings = settings)?.position)
        assertEquals("#2 / #3", target("/lorebooks/1/entries/2/content", "{}")?.position)
        assertNull(target("/lorebooks[id=private]/entries[id=entry]/content", "{}")?.position)
    }

    @Test
    fun onlyNamedItemsUseTheirDesignatedStringField() {
        val result = """{"value":{"name":"角色","title":"问候","content":"私密内容"}}"""
        for ((path, label) in mapOf(
            "/lorebooks/1/entries[id=e]" to R.string.ex_agent_path_entries,
            "/assistants/[id=a]" to R.string.ex_agent_path_assistants,
            "/assistants[id=a]/regexes/0" to R.string.ex_agent_path_regexes,
            "/modeInjections/0" to R.string.ex_agent_path_mode_injections,
            "/quickMessages/3" to R.string.ex_agent_path_quick_messages,
        )) {
            val read = requireNotNull(target(path, result))
            assertEquals(label, read.label)
            assertEquals(if (path == "/quickMessages/3") "问候" else "角色", read.name)
        }
        assertNull(target("/assistants", result)?.name)
        assertNull(target("/assistants/0", """{"value":{"name":123}}""")?.name)
        assertNull(target("/assistants[id=private]", """{"value":{"name":"private"}}""")?.name)
        assertEquals("A [REDACTED]", target("/assistants/0", """{"value":{"name":"A  sk-abcdefg"}}""")?.name)
    }

    @Test
    fun unknownSensitiveAndMalformedPathsHaveNoDisplayTarget() {
        for (path in listOf(
            "/private", "/private/0/name", "/providers/0", "/providers/0/apiKey", "/entries/0",
            "/assistants/0/customHeaders/0/name", "/assistants/0/unknown", "/lorebooks/01",
            "/lorebooks/not-an-index", "/lorebooks/0/unknown/0", "/lorebooks/0/entries/0/name/0",
        )) {
            assertNull(path, target(path, """{"value":{"name":"private"},"length":99}""", "private"))
        }
        val field = requireNotNull(target("/assistants[id=private]/temperature", """{"value":0.8123}"""))
        assertEquals(R.string.ex_agent_path_temperature, field.label)
        assertNull(field.name)
    }

    @Test
    fun pageMetadataKeepsTheTargetAndUsesTotalInsteadOfPageSize() {
        val page = requireNotNull(target("/lorebooks/0/entries", """{"total":20,"value":[{}]}"""))
        assertEquals(R.string.ex_agent_path_entries, page.label)
        assertEquals(20, page.total)
        val text = requireNotNull(
            target(
                "/lorebooks/[id=book]/entries/1/content",
                """{"value":"private","length":240,"hits":[{"matchOffsets":[4,11]}]}""",
                "天气",
            )
        )
        assertEquals(R.string.ex_agent_path_content, text.label)
        assertEquals(240, text.length)
        assertEquals(2, text.matches)
        assertEquals("天气", text.query)
        assertNull(text.name)
    }
}
