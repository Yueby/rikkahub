package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.*
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.*
import org.junit.Test
import kotlin.uuid.Uuid

class SettingsPathEngineTest {
    private val settings = Settings().normalized()

    @Test
    fun strictRoundTrip() {
        val json = encodeSettingsJson(Settings())
        assertEquals(json, encodeSettingsJson(decodeSettingsStrict(json)))
        assertThrows(IllegalArgumentException::class.java) {
            decodeSettingsStrict(JsonObject(json + ("init" to JsonPrimitive(true))))
        }
    }

    @Test
    fun overviewAndSchemaExposeSettingsShape() {
        val overview = SettingsPathEngine.buildOverview(settings, emptyList(), emptyList(), emptyList())
        assertEquals(encodeSettingsJson(settings).keys, overview.getValue("sections").jsonObject.keys)
        assertTrue(overview.getValue("assistants").jsonArray.isNotEmpty())
        val provider = SettingsPathEngine.describeSchema("/providers[id=any]")
        assertEquals(JsonPrimitive("type"), provider["discriminator"])
        assertTrue("openai" in provider.getValue("variants").jsonObject)
        assertTrue(SettingsPathEngine.describeSchema("/displaySetting/chainOfThoughtStyle").getValue("values").jsonArray.isNotEmpty())
        assertTrue("fontSizeRatio" in SettingsPathEngine.describeSchema("/displaySetting").getValue("properties").jsonObject)
        assertNotNull(SettingsPathEngine.describeSchema("/providers/0/models/0/id")["kind"])
    }

    @Test
    fun readsPointersAndSelectorsWithPagination() {
        val assistants = listOf(Assistant(name = "first"), Assistant(name = "second"))
        val settings = settings.copy(assistants = assistants)
        assertEquals(JsonPrimitive("second"), SettingsPathEngine.readPath(settings, "/assistants/1/name")["value"])
        val path = "/assistants[id=${assistants.first().id}]/name"
        assertEquals(JsonPrimitive("first"), SettingsPathEngine.readPath(settings, path)["value"])
        val page = SettingsPathEngine.readPath(settings, "/assistants", offset = 1, limit = 1)
        assertEquals(JsonPrimitive(2), page["total"])
        assertEquals(JsonPrimitive("second"), page.getValue("value").jsonArray.single().jsonObject["name"])
        assertEquals(listOf(PathSegment.Key("a/b~")), parseSettingsPath("/a~1b~0"))
        assertThrows(IllegalArgumentException::class.java) { parseSettingsPath("/a~2") }
        val text = SettingsPathEngine.readPath(settings.copy(titlePrompt = "x".repeat(40_000)), "/titlePrompt", limit = 3000)
        assertEquals(JsonPrimitive(40_000), text["length"])
        assertEquals(3000, text.getValue("value").jsonPrimitive.content.length)
        assertTrue(text.toString().encodeToByteArray().size < 24_000)
    }

    @Test
    fun appliesOperationsAndGeneratesUuid() {
        val assistant = settings.assistants.first()
        val model = Uuid.random()
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            SettingsPatchOperation("replace", "/displaySetting/fontSizeRatio", JsonPrimitive(1.3)),
            SettingsPatchOperation("add", "/quickMessages/-", JsonObject(mapOf("title" to JsonPrimitive("Hello")))),
            SettingsPatchOperation("merge", "/assistants[id=${assistant.id}]", JsonObject(mapOf(
                "name" to JsonPrimitive("Merged"), "chatModelId" to JsonPrimitive(model.toString()),
            ))),
        ), false)
        assertEquals(1.3f, result.settings.displaySetting.fontSizeRatio)
        assertEquals(model, result.settings.assistants.first().chatModelId)
        assertEquals("Merged", result.settings.assistants.first().name)
        assertTrue(result.affectsConversationDefaults)
        val message = result.settings.quickMessages.single()
        assertEquals("Hello", message.title)
        val removed = SettingsPathEngine.applyPatch(result.settings, listOf(
            SettingsPatchOperation("remove", "/quickMessages[id=${message.id}]"),
        ), false)
        assertTrue(removed.settings.quickMessages.isEmpty())
    }

    @Test
    fun rejectsUnknownFieldsAndInvalidTypes() {
        val badOperations = listOf(
            SettingsPatchOperation("add", "/unknown", JsonPrimitive(1)),
            SettingsPatchOperation("replace", "/dynamicColor", JsonObject(emptyMap())),
            SettingsPatchOperation("remove", "/assistants/999"),
        )
        for (operation in badOperations) {
            assertThrows(IllegalArgumentException::class.java) {
                SettingsPathEngine.applyPatch(settings, listOf(operation), false)
            }
        }
    }

    @Test
    fun genericPatchCannotChangeNativeFontPathEvenWithSensitiveWrites() {
        val path = JsonPrimitive("fonts/custom.ttf")
        val display = buildJsonObject { put("chatCustomFontPath", path) }
        for (operation in listOf(
            SettingsPatchOperation("replace", "/displaySetting/chatCustomFontPath", path),
            SettingsPatchOperation("add", "/chatCustomFontPath", path),
            SettingsPatchOperation("merge", "/displaySetting", display),
            SettingsPatchOperation("merge", "", buildJsonObject { put("displaySetting", display) }),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                SettingsPathEngine.applyPatch(settings, listOf(operation), true)
            }
        }
        val customFont = settings.copy(displaySetting = settings.displaySetting.copy(chatCustomFontPath = path.content))
        assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(
                customFont,
                listOf(SettingsPatchOperation("merge", "", buildJsonObject {
                    put("displaySetting", buildJsonObject { put("fontSizeRatio", JsonPrimitive(1.2)) })
                })),
                true,
            )
        }
    }

    @Test
    fun readPathIncludesIdentifyingObjectSummariesAndFitsLargeStructuredPayloads() {
        val assistants = (1..12).map { index ->
            Assistant(
                name = "助手$index",
                systemPrompt = "这是一段很长的设定正文".repeat(300),
            )
        }
        val largeSettings = settings.copy(assistants = assistants)

        val shallow = SettingsPathEngine.readPath(largeSettings, "/assistants", maxDepth = 1, limit = 12)
        val firstSummary = shallow.getValue("value").jsonArray.first().jsonPrimitive.content
        assertTrue(firstSummary.contains("name=助手1"))

        val fullFit = SettingsPathEngine.readPath(largeSettings, "/assistants", maxDepth = 3, limit = 12)
        assertNull(fullFit["truncated"])
        assertEquals(JsonPrimitive(true), fullFit["nestedStringsPreviewed"])
        assertEquals(12, fullFit.getValue("value").jsonArray.size)
        assertTrue(fullFit.toString().encodeToByteArray().size < 24_000)

        val clampedText = SettingsPathEngine.readPath(
            largeSettings.copy(titlePrompt = "a".repeat(12_000)),
            "/titlePrompt",
            limit = 50_000,
        )
        assertEquals(8000, clampedText.getValue("value").jsonPrimitive.content.length)
        assertEquals(JsonPrimitive(true), clampedText["hasMore"])
        assertEquals(JsonPrimitive(8000), clampedText["nextOffset"])
    }

    @Test
    fun formatsSnapshotSummariesAndReadablePaths() {
        assertEquals("修改 3 项配置", formatSnapshotSummary("Before applying 3 settings operations"))
        assertEquals("还原快照 #7939d705 前自动备份", formatSnapshotSummary("Before restoring snapshot 7939d705-1111-2222-3333-444444444444"))
        assertEquals("为小说助手开启扩展", formatSnapshotSummary("为小说助手开启扩展"))
        assertEquals(
            "提供商 #ca40e0 · 模型列表",
            formatReadableSnapshotPath("/providers/[id=ca40e000-4444-4c00-9a01-000000000000]/models"),
        )
        assertEquals(
            "助手 #123456 · 扩展脚本",
            formatReadableSnapshotPath("/assistants/[id=12345678-aaaa-bbbb-cccc-ddddeeeeffff]/enabledExtensionIds"),
        )
        assertEquals(
            "修改世界书（2 项）",
            buildFallbackPatchSummary(
                listOf(
                    SettingsPatchOperation("replace", "/lorebooks/[id=abc]/entries/0/content", JsonPrimitive("x")),
                    SettingsPatchOperation("replace", "/lorebooks/[id=abc]/entries/1/content", JsonPrimitive("y")),
                ),
            ),
        )
    }
}
