package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.PromptInjection.ModeInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.data.skills.SkillMetadata
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class AgentTextEditsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun edits(vararg pairs: Pair<String, String>) = buildJsonArray {
        for ((old, new) in pairs) add(buildJsonObject {
            put("oldText", old)
            put("newText", new)
        })
    }

    @Test
    fun editsOnlyStableWhitelistedFieldsAndValidatesRegex() {
        val regex = AssistantRegex(Uuid.random(), findRegex = "(old)", replaceString = "old")
        val assistant = Assistant(systemPrompt = "old", messageTemplate = "old", compressPrompt = "old", regexes = listOf(regex))
        val quick = QuickMessage(content = "old")
        val mode = ModeInjection(content = "old")
        val settings = Settings(
            assistants = listOf(assistant), quickMessages = listOf(quick), modeInjections = listOf(mode),
            titlePrompt = "old", translatePrompt = "old", ocrPrompt = "old", suggestionPrompt = "old",
        ).normalized()
        val owner = "/assistants[id=${assistant.id}]"
        val rule = "$owner/regexes[id=${regex.id}]"
        for (path in listOf(
            "/titlePrompt", "/translatePrompt", "/ocrPrompt", "/suggestionPrompt",
            "$owner/systemPrompt", "$owner/messageTemplate", "$owner/compressPrompt",
            "/quickMessages[id=${quick.id}]/content", "/modeInjections[id=${mode.id}]/content", "$rule/replaceString",
        )) {
            val page = SettingsPathEngine.readPath(settings, path, query = "old")
            assertEquals(JsonPrimitive(path), page["editPath"])
            assertEquals(1, page.getValue("hits").jsonArray.size)
            val revision = page.getValue("revision").jsonPrimitive.content
            val updated = prepareSettingsEdit(settings, path, revision, edits("old" to "$1"), false)
            assertEquals(JsonPrimitive("$1"), SettingsPathEngine.readPath(updated.settings, path)["value"])
            assertThrows(IllegalArgumentException::class.java) {
                prepareSettingsEdit(updated.settings, path, revision, edits("$1" to "old"), true)
            }
        }
        val pattern = "$rule/findRegex"
        assertThrows(IllegalArgumentException::class.java) {
            prepareSettingsEdit(settings, pattern, textRevision(pattern, "(old)"), edits("old" to "("), true)
        }
        for (path in listOf("/assistants/0/systemPrompt", "$owner/name", "/webServerAccessPassword", "/providers/0/apiKey")) {
            assertThrows(IllegalArgumentException::class.java) {
                prepareSettingsEdit(settings, path, textRevision(path, "old"), edits("old" to "new"), true)
            }
        }
    }

    @Test
    fun indexedReadSuppliesStableTargetForReorderedLongText() {
        val first = Assistant(systemPrompt = "中".repeat(9000) + "needle")
        val second = Assistant(systemPrompt = "untouched")
        val settings = Settings(assistants = listOf(first, second)).normalized()
        val result = SettingsPathEngine.readPath(settings, "/assistants/0/systemPrompt", limit = 8000, query = "needle")
        val path = result.getValue("editPath").jsonPrimitive.content
        assertEquals("/assistants[id=${first.id}]/systemPrompt", path)
        assertEquals(9000, result.getValue("matchOffset").jsonPrimitive.int)
        assertTrue(result.getValue("value").jsonPrimitive.content.endsWith("needle"))
        assertSame(result, boundedSettingsResult(result))
        val reordered = settings.copy(assistants = listOf(second, first))
        val updated = prepareSettingsEdit(
            reordered, path, result.getValue("revision").jsonPrimitive.content, edits("needle" to "updated"), false,
        ).settings
        assertEquals("untouched", updated.assistants.first().systemPrompt)
        assertTrue(updated.assistants.last().systemPrompt.endsWith("updated"))
    }

    @Test
    fun redactsBeforeSearchingAndBlocksMarkersAndEmbeddedCredentials() {
        val source = "public\napi_key=private-value"
        val settings = Settings(titlePrompt = source)
        val page = SettingsPathEngine.readPath(settings, "/titlePrompt", query = "private-value")
        assertFalse("revision" in page)
        assertEquals(JsonNull, page["matchOffset"])
        for (value in listOf(source, "[REDACTED]", "__REDACTED__")) {
            assertThrows(IllegalArgumentException::class.java) {
                applyAgentTextEdits("public", edits("public" to value), "settings_get")
            }
            assertThrows(IllegalArgumentException::class.java) {
                applyAgentTextEdits(value, edits(value to "public"), "settings_get")
            }
        }
    }

    @Test
    fun deletionAndSingleUnitPagesPreserveEmoji() {
        val source = "🙂移除🌧"
        val edit = applyAgentTextEdits(source, edits("移除" to ""), "settings_get")
        val result = edit.result("settings_edit", "revision", buildJsonObject {})
        assertEquals(source, applyAgentTextEdits(edit.text, result["inverseEdits"], "settings_get").text)
        val page = textPage(source, 0, 1, null)
        assertEquals(JsonPrimitive("🙂"), page["text"])
        assertEquals(JsonPrimitive(2), page["nextOffset"])
    }

    @Test
    fun inverseHandlesAdjacentDeletionsAndRepeatedSurroundings() {
        val source = "a".repeat(25) + "XYZ" + "a".repeat(25)
        val edit = applyAgentTextEdits(source, edits("Y" to "", "X" to "", "Z" to "a"), "skill_get")
        val result = edit.result("skill_edit", "revision", buildJsonObject {})
        assertEquals(source, applyAgentTextEdits(edit.text, result["inverseEdits"], "skill_get").text)
        val large = applyAgentTextEdits("old", edits("old" to "中".repeat(20000)), "skill_get")
        val compact = large.result("skill_edit", "revision", buildJsonObject {})
        assertEquals(JsonPrimitive("revision"), compact["revision"])
        assertFalse("inverseEdits" in compact)
        assertSame(compact, boundedSettingsResult(compact))
    }

    @Test
    fun exactMatchTakesPriorityAndCrLfBoundariesCannotBeSplit() {
        val source = "甲\r\n乙 | 甲\n乙"
        val edit = applyAgentTextEdits(source, edits("甲\n乙" to "已更新"), "settings_get")
        assertEquals("甲\r\n乙 | 已更新", edit.text)
        assertEquals(JsonPrimitive(source.lastIndexOf('\n')), textPage(source, 0, null, "\n")["matchOffset"])

        val crlfOnly = "甲\r\n乙"
        assertEquals(JsonPrimitive("\r\n"), textPage(crlfOnly, 2, 1, null)["text"])
        val hit = textPage(crlfOnly, 0, 2, "甲").getValue("hits").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("甲\r\n"), hit["text"])
        val fallback = applyAgentTextEdits(crlfOnly, edits("\n乙" to "\n丙\n丁"), "settings_get")
        assertEquals("甲\r\n丙\r\n丁", fallback.text)
        assertEquals("\r\n乙", fallback.changes.single().old)
        val inverse = fallback.result("settings_edit", "revision", buildJsonObject {}).getValue("inverseEdits")
        assertEquals(crlfOnly, applyAgentTextEdits(fallback.text, inverse, "settings_get").text)
        val offsetAtLf = Json.parseToJsonElement("""[{"oldText":"\n乙","newText":"已更新","matchOffset":2}]""")
        val error = assertThrows(AgentTextEditFailure::class.java) {
            applyAgentTextEdits(crlfOnly, offsetAtLf, "settings_get")
        }.result
        assertEquals(JsonPrimitive("OFFSET_MISMATCH"), error["errorCode"])
        val candidate = error.getValue("candidates").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(1), candidate["matchOffset"])
        assertEquals(JsonPrimitive("newline"), candidate["matchKind"])

        val crlfPart = assertThrows(AgentTextEditFailure::class.java) {
            applyAgentTextEdits(crlfOnly, edits("甲\r" to "新"), "settings_get")
        }.result
        assertEquals(JsonPrimitive("NO_MATCH"), crlfPart["errorCode"])
    }

    @Test
    fun reportsBoundedNewlineCandidatesAndKeepsMixedLineEndingsOnUndo() {
        val source = "甲\r\n乙\n😀丙"
        val patch = edits("甲\n乙\r\n😀丙" to "新甲\n新乙\n新丙\n新丁")
        val edit = applyAgentTextEdits(source, patch, "settings_get")
        assertEquals("新甲\r\n新乙\n新丙\n新丁", edit.text)
        val inverse = edit.result("settings_edit", "revision", buildJsonObject {}).getValue("inverseEdits")
        assertEquals(source, applyAgentTextEdits(edit.text, inverse, "settings_get").text)
        val repeated = ("!$source|").repeat(20)
        val failure = assertThrows(AgentTextEditFailure::class.java) {
            applyAgentTextEdits(repeated, patch, "settings_get")
        }.result
        assertEquals(JsonPrimitive("AMBIGUOUS_MATCH"), failure["errorCode"])
        assertEquals(JsonPrimitive(true), failure["hasMoreCandidates"])
        val candidates = failure.getValue("candidates").jsonArray.map { it.jsonObject }
        assertEquals(listOf(1, 1 + source.length + 2, 1 + 2 * (source.length + 2), 1 + 3 * (source.length + 2)),
            candidates.map { it.getValue("matchOffset").jsonPrimitive.int })
        assertTrue(candidates.all { it["matchKind"] == JsonPrimitive("newline") })
        assertFalse("新丙" in failure.toString())
    }

    @Test
    fun skillToolRejectsWrongOffsetAndUndoesANewlineFallback() = runBlocking {
        val root = folder.newFolder()
        val skill = SkillMetadata("demo", "test", skillDir = root.resolve("demo").apply { mkdir() })
        skill.skillFile.writeText("---\nname: demo\ndescription: test\n---\nHello")
        val source = "上文🙂\r\n标题\r\n正文\r\n"
        val file = skill.skillDir.resolve("notes.txt").apply { writeText(source) }
        val tool = createSkillEditTool({ name -> skill.also { check(name == it.name) } }, { root })
        val read = readAgentSkill(root, skill, file.name, buildJsonObject { put("query", "标题") })
        val offset = read.getValue("content").jsonObject.getValue("hits").jsonArray.single().jsonObject
            .getValue("matchOffsets").jsonArray.single()
        assertEquals(JsonPrimitive(source.indexOf("标题")), offset)
        suspend fun call(revision: JsonElement, changes: JsonElement): JsonObject {
            val input = buildJsonObject {
                put("name", skill.name)
                put("relativePath", file.name)
                put("revision", revision)
                put("edits", changes)
            }
            return Json.parseToJsonElement((tool.execute(input).single() as UIMessagePart.Text).text).jsonObject
        }
        val revision = read.getValue("revision")
        val diff = edits("标题\n正文" to "章节\n新正文")
        val anchored = JsonArray(listOf(JsonObject(diff.single().jsonObject + ("matchOffset" to offset))))
        val mismatch = call(revision, anchored)
        assertEquals(JsonPrimitive("OFFSET_MISMATCH"), mismatch["errorCode"])
        assertEquals(offset, mismatch.getValue("candidates").jsonArray.single().jsonObject["matchOffset"])
        assertEquals(source, file.readText())
        val result = call(revision, diff)
        assertEquals("上文🙂\r\n章节\r\n新正文\r\n", file.readText())
        assertEquals(JsonPrimitive("STALE_REVISION"), call(revision, diff)["errorCode"])
        assertFalse("error" in call(result.getValue("revision"), result.getValue("inverseEdits")))
        assertEquals(source, file.readText())
    }

    @Test
    fun fullSkillWriteRejectsMaskedDataButAllowsAnIntentionalCleanReplacement() {
        val dir = folder.newFolder()
        val skill = SkillMetadata("demo", "test", skillDir = dir)
        val file = dir.resolve("notes.txt")
        file.writeText("api_key=private-value")
        val page = readAgentSkill(dir.parentFile!!, skill, file.name, buildJsonObject {})
        assertEquals(JsonPrimitive(true), page["redacted"])
        assertFalse(page.toString().contains("private-value"))
        val masked = page.getValue("content").jsonObject.getValue("text").jsonPrimitive.content
        assertThrows(IllegalArgumentException::class.java) {
            validateAgentSkillWrite(dir, file, skill.name, masked.encodeToByteArray(), skill)
        }
        validateAgentSkillWrite(dir, file, skill.name, "clean".encodeToByteArray(), skill)
    }

    @Test
    fun userSkillSearchEditAndReverseCheckPathRevisionAndFrontmatter() {
        val root = folder.newFolder()
        val skill = SkillMetadata("demo", "test", skillDir = root.resolve("user-folder").apply { mkdir() })
        val original = "---\nname: demo\ndescription: test\n---\nHello world"
        skill.skillFile.writeText(original)
        val support = skill.skillDir.resolve("notes.txt").apply { writeText(original) }
        val executable = support.setExecutable(true) && support.canExecute()
        val query = buildJsonObject { put("query", "world") }
        val page = readAgentSkill(root, skill, support.name, query)
        assertEquals(1, page.getValue("content").jsonObject.getValue("hits").jsonArray.size)
        fun args(read: JsonObject, changes: JsonElement) = buildJsonObject {
            put("revision", read.getValue("revision"))
            put("edits", changes)
        }
        val request = args(page, edits("world" to "there"))
        val changed = editAgentSkill(root, skill, support.name, request)
        if (executable) assertTrue(support.canExecute())
        assertTrue(support.readText().endsWith("Hello there"))
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill, support.name, request) }
        editAgentSkill(root, skill, support.name, args(changed, changed.getValue("inverseEdits")))
        if (executable) assertTrue(support.canExecute())
        assertEquals(original, support.readText())
        val main = readAgentSkill(root, skill, "SKILL.md", query)
        val rename = args(main, edits("world" to "friend"))
        editAgentSkill(root, skill, "SKILL.md", rename)
        assertEquals(original.replace("world", "friend"), skill.skillFile.readText())
        skill.skillFile.writeText(original)
        val invalidName = args(main, edits("demo" to "other"))
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill, "SKILL.md", invalidName) }
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill, "SKILL.md", request) }
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill, "../notes.txt", request) }
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill.copy(builtin = true), support.name, request) }
        assertEquals(original, skill.skillFile.readText())
        support.writeBytes(byteArrayOf(-1))
        assertThrows(IllegalArgumentException::class.java) { readAgentSkill(root, skill, support.name, query) }
        val full = "x".repeat(256 * 1024 - 1) + "!"
        support.writeText(full)
        val metadata = readAgentSkill(root, skill, support.name, buildJsonObject { put("limit", 0) })
        val tooLarge = args(metadata, edits("!" to "中"))
        assertThrows(IllegalArgumentException::class.java) { editAgentSkill(root, skill, support.name, tooLarge) }
        assertEquals(full, support.readText())
        for (tool in listOf(SettingsAgentToolNames.SETTINGS_EDIT, SettingsAgentToolNames.SKILL_EDIT)) {
            assertTrue(tool in SettingsAgentToolNames.ALL)
            assertTrue(settingsAgentToolNeedsApproval(tool))
        }
    }
}
