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
}
