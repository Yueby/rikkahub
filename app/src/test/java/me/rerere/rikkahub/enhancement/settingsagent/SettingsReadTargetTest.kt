package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.ModeInjection
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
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
    fun injectionFieldsUseLocalizedLabelsAndStableEntryOrModeNames() {
        val entry = RegexInjection(name = "山谷气候")
        val book = Lorebook(name = "地理", entries = listOf(entry))
        val mode = ModeInjection(name = "晨雾试写")
        val settings = Settings(lorebooks = listOf(book), modeInjections = listOf(mode))
        val entryPath = "/lorebooks/[id=${book.id}]/entries/[id=${entry.id}]"
        val modePath = "/modeInjections/[id=${mode.id}]"
        assertEquals(2, target("$entryPath/injectDepth", """{"value":2}""")?.injectionNumber)
        assertEquals(
            R.string.prompt_page_position_at_depth,
            target("$entryPath/position", """{"value":"at_depth"}""")?.valueLabel
        )
        assertEquals(
            R.string.media_creation_page_param_off,
            target("$modePath/enabled", """{"value":false}""")?.valueLabel
        )
        assertNull(target("$entryPath/role", """{"value":"unknown"}""")?.valueLabel)
        assertNull(target("$entryPath/scanDepth", """{"value":8,"redacted":true}""")?.injectionNumber)
        assertNull(target("/chatModelId", """{"value":"not-a-model-id"}""")?.modelId)
        assertEquals(book.id, target("/chatModelId", """{"value":"${book.id}"}""")?.modelId)

        for ((field, label) in mapOf(
            "injectDepth" to R.string.prompt_page_inject_depth,
            "position" to R.string.prompt_page_injection_position,
            "role" to R.string.prompt_page_injection_role,
            "priority" to R.string.prompt_page_priority_label,
        )) {
            for ((path, name) in listOf(entryPath to entry.name, modePath to mode.name)) {
                val read = requireNotNull(target("$path/$field", "{}", settings = settings))
                assertEquals(field, label, read.label)
                assertEquals(field, name, read.name)
            }
        }
        for ((field, label) in mapOf(
            "keywords" to R.string.ex_agent_path_keys,
            "secondaryKeywords" to R.string.ex_agent_path_secondary_keywords,
            "selectiveLogic" to R.string.ex_agent_path_selective_logic,
            "useRegex" to R.string.prompt_page_use_regex,
            "caseSensitive" to R.string.prompt_page_case_sensitive,
            "scanDepth" to R.string.prompt_page_scan_depth,
            "constantActive" to R.string.prompt_page_constant_active,
        )) {
            val read = requireNotNull(target("$entryPath/$field", "{}", settings = settings))
            assertEquals(field, label, read.label)
            assertEquals(field, entry.name, read.name)
            assertNull(field, target("$modePath/$field", "{}", settings = settings))
        }
    }

    @Test
    fun indexedEntryDepthReadOnlyRecoversNameFromMatchingStablePath() {
        val entry = RegexInjection(name = "历史条目")
        val book = Lorebook(entries = listOf(entry))
        val other = Lorebook(entries = listOf(RegexInjection(name = "当前首项")))
        val settings = Settings(lorebooks = listOf(other, book))
        val path = "/lorebooks/0/entries/0/injectDepth"
        val indexed = requireNotNull(target(path, """{"value":4}""", settings = settings))
        assertEquals(R.string.prompt_page_inject_depth, indexed.label)
        assertEquals(4, indexed.injectionNumber)
        assertEquals("#1 / #1", indexed.position)
        assertNull(indexed.name)

        val stable = "/lorebooks/[id=${book.id}]/entries/[id=${entry.id}]"
        val matching = """{"value":2,"editPath":"$stable/injectDepth"}"""
        val recovered = requireNotNull(target(path, matching, settings = settings))
        assertEquals(entry.name, recovered.name)
        assertEquals(2, recovered.injectionNumber)
        for (editPath in listOf(
            "$stable/scanDepth",
            "/lorebooks/[id=${other.id}]/entries/[id=${entry.id}]/injectDepth"
        )) {
            val read = requireNotNull(target(path, """{"value":2,"editPath":"$editPath"}""", settings = settings))
            assertNull(editPath, read.name)
        }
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

    @Test
    fun settingsReadExcerptSelectsKnownTextFieldsAcrossPathFormats() {
        val result = Json.parseToJsonElement("""{"value":"  山谷有雾。\n\t早上  出发。  "}""").jsonObject
        for (path in listOf(
            "/titlePrompt",
            "/assistants/[id=assistant]/systemPrompt",
            "/assistants/0/messageTemplate",
            "/assistants[id=assistant]/compressPrompt",
            "/quickMessages/0/content",
            "/modeInjections/0/content",
            "/lorebooks/[id=book]/entries/[id=entry]/content",
            "/lorebooks[id=book]/entries[id=entry]/content",
        )) {
            assertEquals(path, "山谷有雾。 早上 出发。", settingsReadExcerpt(path, result))
        }
    }

    @Test
    fun settingsReadExcerptTruncatesWithoutSplittingSurrogatePairs() {
        val prefix = "山".repeat(78)
        val result = buildJsonObject { put("value", "$prefix🌫还有后文") }
        assertEquals("$prefix…", settingsReadExcerpt("/titlePrompt", result))
    }

    @Test
    fun settingsReadExcerptRejectsMetadataAndNonPreviewResults() {
        val text = Json.parseToJsonElement("""{"value":"Example"}""").jsonObject
        for (path in listOf(
            "/chatModelId", "/networkSetting/proxyUrl", "/providers/0/apiKey", "/assistants/0/id",
            "/assistants/0/regexes/0/replaceString", "/quickMessages/0/title", "/quickMessages/00/content",
            "/lorebooks/0/entries/0/unknown", "/unknown/0/content",
        )) {
            assertNull(path, settingsReadExcerpt(path, text))
        }
        for (json in listOf(
            """{"length":50}""", """{"value":" \t"}""", """{"value":123}""",
            """{"value":{"content":"Hidden"}}""", """{"value":["Hidden"]}""",
            """{"value":"Search match","offset":0,"matchOffset":0,"hits":[]}""",
            """{"value":"Later page","offset":2}""", """{"value":"First page","hasMore":true}""",
            """{"value":"Redacted elsewhere","redacted":true}""",
        )) {
            assertNull(json, settingsReadExcerpt("/titlePrompt", Json.parseToJsonElement(json).jsonObject))
        }
    }

    @Test
    fun readExcerptsRejectSecretsAndMetadataBeforeTruncation() {
        for (raw in listOf(
            "${"山".repeat(90)} [REDACTED]", "Keep __REDACTED__ private", "${"山".repeat(90)} sk-exampletoken",
            "Authorization: Bearer example-token", "https://example.test/profile", "/storage/emulated/0/private.txt",
            "00000000-0000-0000-0000-000000000000", """{"private":"value"}""", """["private"]""",
        )) {
            val setting = buildJsonObject { put("value", raw) }
            val skill = buildJsonObject { put("content", buildJsonObject { put("text", raw) }) }
            assertNull(settingsReadExcerpt("/titlePrompt", setting))
            assertNull(agentPageExcerpt(skill, "content"))
        }
    }

    @Test
    fun agentPageExcerptReadsOnlyScriptOrSkillBodyAndShowsPageContinuation() {
        val script = Json.parseToJsonElement(
            """{"source":{"text":"function read() {\n  return 1;\n}","offset":0,"hasMore":true},"manifest":{"name":"Private"}}"""
        ).jsonObject
        assertEquals("function read() { return 1; }…", agentPageExcerpt(script, "source"))
        assertNull(agentPageExcerpt(script, "content"))
        val skill = Json.parseToJsonElement(
            """{"content":{"text":"# 使用步骤\n\n先检查输入。","offset":0},"relativePath":"SKILL.md","other":{"text":"Private"}}"""
        ).jsonObject
        assertEquals("# 使用步骤 先检查输入。", agentPageExcerpt(skill, "content"))
        assertNull(agentPageExcerpt(skill, "other"))

        val setting = Json.parseToJsonElement(
            """{"value":"Summarize the text.","offset":0,"hasMore":true,"editPath":"/titlePrompt"}"""
        ).jsonObject
        assertEquals("Summarize the text.…", settingsReadExcerpt("/titlePrompt", setting))
    }

    @Test
    fun agentPageExcerptRejectsRedactedSearchAndContinuationPages() {
        for (json in listOf(
            """{"redacted":true,"source":{"text":"An otherwise safe first page"}}""",
            """{"source":{"text":"An otherwise safe first page","redacted":true}}""",
            """{"source":{"text":"Search match","offset":0,"hits":[]}}""",
            """{"source":{"hits":[{"text":"Private"}]}}""",
            """{"source":{"text":"Tail of a credential","offset":12}}""",
            """{"source":{"text":{"body":"Private"}}}""",
            """{"source":"Private"}""",
        )) {
            assertNull(json, agentPageExcerpt(Json.parseToJsonElement(json).jsonObject, "source"))
        }
    }
}
