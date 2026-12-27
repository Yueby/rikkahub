package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.*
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
