package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.*
import me.rerere.ai.provider.CustomHeader
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import org.junit.Assert.*
import org.junit.Test

class SettingsAgentPolicyTest {
    @Test
    fun redactsCredentialFieldsAndBothHeaderRepresentations() {
        val keys = listOf(
            "apiKey", "secretKey", "accessKey", "password", "proxyPassword", "webServerAccessPassword",
            "token", "accessToken", "refreshToken", "oauthToken", "privateKey", "clientSecret", "cookie",
            "authorization", "accessKeyId", "secretAccessKey",
        )
        val json = buildJsonObject {
            for (key in keys) put(key.uppercase(), "classified")
            put("headers", Json.parseToJsonElement("""{"X-Api-Key":"classified","Accept":"json"}"""))
            put("customHeaders", Json.parseToJsonElement("""[{"name":"X-Auth","value":"classified"},{"name":"X-Token","value":" "}]"""))
        }
        val redacted = redactJson(json).jsonObject
        keys.forEach { assertEquals(JsonPrimitive("__REDACTED__"), redacted[it.uppercase()]) }
        assertEquals(JsonPrimitive("json"), redacted.getValue("headers").jsonObject["Accept"])
        assertEquals(JsonPrimitive(""), redacted.getValue("customHeaders").jsonArray.last().jsonObject["value"])
        assertFalse(redacted.toString().contains("classified"))
    }

    @Test
    fun restoresSecretsByIdAcrossReorderingRemovalAndInsertion() {
        val old = Json.parseToJsonElement("""[{"id":"a","apiKey":"one"},{"id":"b","apiKey":"two"},{"id":"c","apiKey":"three"}]""")
        val patched = Json.parseToJsonElement("""[{"id":"c","apiKey":"__REDACTED__"},{"id":"new","apiKey":""},{"id":"a","apiKey":"__REDACTED__"}]""")
        val expected = Json.parseToJsonElement("""[{"id":"c","apiKey":"three"},{"id":"new","apiKey":""},{"id":"a","apiKey":"one"}]""")
        assertEquals(expected, restoreRedactedSecrets(old, patched))
        assertThrows(IllegalArgumentException::class.java) {
            restoreRedactedSecrets(old, Json.parseToJsonElement("""[{"id":"new","apiKey":"__REDACTED__"}]"""))
        }
    }

    @Test
    fun blocksSensitivePathsAndPayloadsWhenToggleIsOff() {
        val operations = listOf(
            SettingsPatchOperation("replace", "/providers[id=a]/name", JsonPrimitive("edited")),
            SettingsPatchOperation("replace", "/networkSetting/proxyUrl", JsonPrimitive("edited")),
            SettingsPatchOperation("merge", "/assistants/0", Json.parseToJsonElement("""{"customHeaders":[{"name":"X-Secret","value":"secret"}]}""")),
        )
        val store = SettingsAgentPolicyStore()
        operations.forEach { assertEquals(it.path, findBlockedSensitivePath(emptyList(), listOf(it), store.isAllowSensitiveWrites())) }
        store.setAllowSensitiveWrites(true)
        assertTrue(store.allowSensitiveWritesFlow.value)
        assertNull(findBlockedSensitivePath(emptyList(), operations, store.isAllowSensitiveWrites()))
    }

    @Test
    fun readsAndDiffsRedactDirectHeaderValuesAndPatchPreservesOtherSecrets() {
        val assistant = Assistant(customHeaders = listOf(CustomHeader("X-Auth", "classified")))
        val settings = Settings(assistants = listOf(assistant), webServerAccessPassword = "secret").normalized()
        val header = "/assistants/0/customHeaders/0/value"
        assertEquals(JsonPrimitive("__REDACTED__"), SettingsPathEngine.readPath(settings, header)["value"])
        assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(settings, listOf(SettingsPatchOperation("replace", header, JsonPrimitive("new"))), false)
        }
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            SettingsPatchOperation("replace", header, JsonPrimitive("__REDACTED__")),
            SettingsPatchOperation("replace", "/webServerAccessPassword", JsonPrimitive("new")),
        ), true)
        assertEquals("classified", result.settings.assistants.single().customHeaders.single().value)
        assertFalse(result.diff.toString().contains("classified"))
        assertFalse(result.diff.toString().contains("secret"))
        assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(settings, listOf(
                SettingsPatchOperation("replace", "/assistants/0/customHeaders/0/name", JsonPrimitive("Accept")),
            ), true)
        }
    }
}
