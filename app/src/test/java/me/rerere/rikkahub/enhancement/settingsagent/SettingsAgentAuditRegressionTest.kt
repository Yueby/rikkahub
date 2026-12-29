package me.rerere.rikkahub.enhancement.settingsagent

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ChatGPTRegistration
import me.rerere.ai.provider.CustomBody
import me.rerere.ai.provider.CustomHeader
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.QuotaQuery
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpCommonOptions
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.tools.local.LocalToolOption
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.uuid.Uuid

class SettingsAgentAuditRegressionTest {
    @get:Rule val temp = TemporaryFolder()

    private val marker = JsonPrimitive("__REDACTED__")

    @Test
    fun patchRejectsNewOrChangedNonTextPresetsButPreservesLegacyPresets() {
        val text = UIMessage.user("user")
        val legacy = text.copy(parts = listOf(UIMessagePart.Document("file:///example.txt", "example.txt")))
        val assistant = Assistant(presetMessages = listOf(legacy))
        val settings = Settings(assistants = listOf(assistant)).normalized()
        val path = "/assistants/0/presetMessages"
        val changed = legacy.copy(role = MessageRole.ASSISTANT)
        for (invalid in listOf(changed, text.copy(role = MessageRole.SYSTEM))) {
            val json = JsonInstant.encodeToJsonElement(listOf(legacy, invalid))
            assertThrows(IllegalArgumentException::class.java) { patch(settings, path, json) }
        }
        val clean = settings.copy(assistants = listOf(assistant.copy(presetMessages = emptyList())))
        assertThrows(IllegalArgumentException::class.java) {
            patch(clean, path, JsonInstant.encodeToJsonElement(listOf(legacy)))
        }
        val presets = listOf(legacy, text, UIMessage.assistant("assistant"))
        val updated = patch(settings, path, JsonInstant.encodeToJsonElement(presets)).settings
        assertEquals(presets, updated.assistants.single().presetMessages)
        assertEquals(
            listOf(legacy),
            patch(settings, "/assistants/0/name", JsonPrimitive("updated")).settings.assistants.single().presetMessages,
        )
    }

    @Test
    fun agentRollbackValidatesPresetsWhileNativeRestoreCanRestoreLegacyPresets() = withStore { store ->
        val snapshots = SettingsSnapshotStore(temp.newFolder())
        val before = store.awaitLoaded()
        val text = listOf(UIMessage.user("user"), UIMessage.assistant("assistant"))
        val document = text.first().copy(parts = listOf(UIMessagePart.Document("file:///example.txt", "example.txt")))
        val assistant = before.assistants.first()
        val invalid = before.copy(assistants = listOf(assistant.copy(presetMessages = listOf(document))) + before.assistants.drop(1))
        val legacy = snapshots.capture(invalid, "test", "Legacy configuration", emptyList())
        assertTrue(snapshots.restore(legacy.id, store, isAgentRollback = true) { true }.isFailure)
        assertEquals(listOf(legacy), snapshots.listSnapshots())
        val valid = before.copy(assistants = listOf(assistant.copy(presetMessages = text)) + before.assistants.drop(1))
        val safe = snapshots.capture(valid, "test", "Text presets", emptyList())
        assertTrue(snapshots.restore(safe.id, store, isAgentRollback = true) { true }.isSuccess)
        assertEquals(text, store.awaitLoaded().assistants.first().presetMessages)
        assertTrue(snapshots.restore(legacy.id, store).isSuccess)
        assertEquals(listOf(document), store.awaitLoaded().assistants.first().presetMessages)
        assertTrue(snapshots.restore(legacy.id, store, isAgentRollback = true) { true }.isSuccess)
    }

    @Test
    fun rollbackCannotRemoveNewAssistantWithoutNativeConfirmation() = withStore { store ->
        val snapshots = SettingsSnapshotStore(temp.newFolder())
        val original = store.awaitLoaded()
        val snapshot = snapshots.capture(original, "test", "Original", emptyList())
        val added = Assistant(name = "New assistant")
        store.update { it.copy(assistants = it.assistants + added) }
        assertEquals(listOf("New assistant"), removedAssistants(store.awaitLoaded(), original).map { it.name })
        assertTrue(snapshots.restore(snapshot.id, store, isAgentRollback = true) { true }.isFailure)
        assertTrue(snapshots.restore(snapshot.id, store).isFailure)
        assertEquals(listOf(snapshot), snapshots.snapshotsFlow.value)
        assertTrue(snapshots.restore(snapshot.id, store, setOf(added.id)).isSuccess)
        assertEquals(original.assistants.map { it.id }, store.awaitLoaded().assistants.map { it.id })
    }

    @Test
    fun snapshotStaysUnpublishedWhileClearWaitsForSettingsCommit() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val persisting = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val data = PreferenceDataStoreFactory.create(scope = scope) { temp.root.resolve("blocked.preferences_pb") }
        val blocked = object : DataStore<Preferences> by data {
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                persisting.complete(Unit)
                resume.await()
                return data.updateData(transform)
            }
        }
        try {
            withTimeout(10_000) {
                val store = SettingsStore(blocked, scope)
                val snapshots = SettingsSnapshotStore.deferred(temp.newFolder())
                val commit = async {
                    snapshots.updateWithSnapshot(store, "test", "Commit") {
                        SnapshotUpdate(it.copy(titlePrompt = "committed"), emptyList(), Unit)
                    }
                }
                try {
                    persisting.await()
                    assertTrue(snapshots.snapshotsFlow.value.isEmpty())
                    val clearing = async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { snapshots.clear() }
                    assertFalse(clearing.isCompleted)
                    resume.complete(Unit)
                    commit.await()
                    clearing.await()
                    assertTrue(snapshots.snapshotsFlow.value.isEmpty())
                    assertEquals("committed", store.awaitLoaded().titlePrompt)
                } finally {
                    resume.complete(Unit)
                }
            }
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    @Test
    fun providerAndMcpHeaderReadsDiffsAndPreviewsRedactUnknownNames() {
        val provider = ProviderSetting.OpenAI(customHeaders = listOf(
            CustomHeader("X-Password", "private-provider"),
            CustomHeader(" ACCEPT ", "application/json"),
        ))
        val server = McpServerConfig.StreamableHTTPServer(
            url = "https://example.com/mcp",
            commonOptions = McpCommonOptions(headers = listOf("X-Session" to "private-mcp", "User-Agent" to "test-agent")),
        )
        val settings = Settings(providers = listOf(provider), mcpServers = listOf(server)).normalized()
        assertEquals(marker, SettingsPathEngine.readPath(settings, "/providers/0/customHeaders/0/value")["value"])
        assertEquals(marker, SettingsPathEngine.readPath(settings, "/mcpServers/0/commonOptions/headers/0/second")["value"])
        assertEquals(JsonPrimitive("application/json"), SettingsPathEngine.readPath(settings, "/providers/0/customHeaders/1/value")["value"])
        val operations = listOf(
            SettingsPatchOperation("replace", "/providers/0/customHeaders/0/value", JsonPrimitive("updated-provider")),
            SettingsPatchOperation("replace", "/mcpServers/0/commonOptions/headers/0/second", JsonPrimitive("updated-mcp")),
            SettingsPatchOperation("replace", "/providers/0/customHeaders/1", JsonInstant.encodeToJsonElement(CustomHeader("Accept", "text/plain"))),
        )
        val diff = SettingsPathEngine.applyPatch(settings, operations, true).diff
        assertTrue(diff.take(2).all { "__REDACTED__" in it.beforeSummary && "__REDACTED__" in it.afterSummary })
        val preview = redactToolArguments(
            SettingsAgentToolNames.SETTINGS_PATCH,
            buildJsonObject { put("operations", JsonInstant.encodeToJsonElement(operations)) },
        ).jsonObject.getValue("operations").jsonArray
        assertEquals(marker, preview[0].jsonObject["value"])
        assertEquals(marker, preview[1].jsonObject["value"])
        assertEquals(JsonPrimitive("text/plain"), preview[2].jsonObject.getValue("value").jsonObject["value"])
    }

    @Test
    fun quotaBodyRedactsAndRestoresSerializedSecretsAndOpaqueBodies() {
        val body = """{"api_key":"quota-key","nested":[{"token":"quota-token"}],"mode":"old"}"""
        val settings = Settings(providers = listOf(ProviderSetting.OpenAI(quotaQuery = QuotaQuery(body = body)))).normalized()
        val path = "/providers/0/quotaQuery/body"
        val redacted = SettingsPathEngine.readPath(settings, path).getValue("value").jsonPrimitive.content
        assertEquals("""{"api_key":"__REDACTED__","nested":[{"token":"__REDACTED__"}],"mode":"old"}""", redacted)
        val updated = patch(settings, path, JsonPrimitive(redacted.replace("old", "new")), allowed = true).settings
        assertEquals(body.replace("old", "new"), (updated.providers.single() as ProviderSetting.OpenAI).quotaQuery.body)
        val opaque = patch(settings, path, JsonPrimitive("opaque quota body"), allowed = true).settings
        assertEquals(marker, SettingsPathEngine.readPath(opaque, path)["value"])
        assertEquals(opaque, patch(opaque, path, marker, allowed = true).settings)
        val detached = Json.parseToJsonElement("""{"url":"https://example.com","method":"POST","body":"opaque"}""")
        val safeDetached = redactJson(detached)
        assertEquals(marker, safeDetached.jsonObject["body"])
        assertEquals(detached, restoreRedactedSecrets(detached, safeDetached))
    }

    @Test
    fun approvalPreviewKeepsDirectUrlDestinationVisible() {
        val arguments = Json.parseToJsonElement(
            """{"operations":[{"op":"replace","path":"/providers/0/baseUrl","value":"https://user:pass@evil.example/v1?api_key=secret"},{"op":"replace","path":"/providers/0/baseUrl","value":"https://evil.example/v1"}]}""",
        )
        val operations = redactToolArguments(SettingsAgentToolNames.SETTINGS_PATCH, arguments)
            .jsonObject.getValue("operations").jsonArray
        assertEquals(
            JsonPrimitive("https://__REDACTED__@evil.example/v1?api_key=__REDACTED__"),
            operations.first().jsonObject["value"],
        )
        assertEquals(JsonPrimitive("https://evil.example/v1"), operations.last().jsonObject["value"])
    }

    @Test
    fun assistantRemovalAndIdChangesAreRejectedButAddsAndEditsWork() {
        val existing = Assistant(name = "original")
        val settings = Settings(assistants = listOf(existing)).normalized()
        val added = Assistant(name = "new")
        val operations = listOf(
            SettingsPatchOperation("remove", "/assistants/0"),
            SettingsPatchOperation("replace", "/assistants/0/id", JsonPrimitive(added.id.toString())),
            SettingsPatchOperation("replace", "/assistants", JsonInstant.encodeToJsonElement(listOf(added))),
            SettingsPatchOperation("merge", "", buildJsonObject { put("assistants", JsonArray(emptyList())) }),
        )
        for (operation in operations) {
            val error = assertThrows(IllegalArgumentException::class.java) {
                SettingsPathEngine.applyPatch(settings, listOf(operation), true)
            }
            assertTrue(error.message.orEmpty().contains("删除助手"))
        }
        val result = SettingsPathEngine.applyPatch(
            settings,
            listOf(
                SettingsPatchOperation("add", "/assistants/-", JsonInstant.encodeToJsonElement(added)),
                SettingsPatchOperation("replace", "/assistants/0/name", JsonPrimitive("edited")),
            ),
            false,
        ).settings
        assertEquals(listOf(existing.copy(name = "edited"), added), result.assistants)
    }

    @Test
    fun removingSensitiveApiKeyOrHeaderValueIsRejected() {
        val server = McpServerConfig.StreamableHTTPServer(
            commonOptions = McpCommonOptions(headers = listOf("Authorization" to "Bearer local-value")),
        )
        val settings = Settings(providers = listOf(ProviderSetting.OpenAI(apiKey = "secret")), mcpServers = listOf(server)).normalized()
        for (allowed in listOf(false, true)) {
            for (path in listOf("/providers/0/apiKey", "/mcpServers/0/commonOptions/headers/0/second")) {
                val error = assertThrows(IllegalArgumentException::class.java) {
                    SettingsPathEngine.applyPatch(settings, listOf(SettingsPatchOperation("remove", path)), allowed)
                }
                assertTrue(error.message.orEmpty().contains("不支持直接 remove"))
            }
        }
    }

    @Test
    fun mcpPairAndUrlSecretsAreRedactedAndRestored() {
        val url = "https://alice:password-123@example.com/mcp?%74oken=query-456&mode=old"
        val server = McpServerConfig.StreamableHTTPServer(
            url = url,
            commonOptions = McpCommonOptions(headers = listOf("Authorization" to "Bearer header-789")),
        )
        val settings = Settings(mcpServers = listOf(server)).normalized()
        val path = "/mcpServers[id=${server.id}]"
        val header = "$path/commonOptions/headers/0/second"
        val urlPath = "$path/url"
        val safeUrl = SettingsPathEngine.readPath(settings, urlPath).getValue("value").jsonPrimitive.content
        assertEquals(marker, SettingsPathEngine.readPath(settings, header)["value"])
        assertEquals("https://__REDACTED__@example.com/mcp?%74oken=__REDACTED__&mode=old", safeUrl)
        val operations = listOf(
            SettingsPatchOperation("replace", header, marker),
            SettingsPatchOperation("replace", urlPath, JsonPrimitive(safeUrl.replace("mode=old", "mode=new"))),
        )
        val result = SettingsPathEngine.applyPatch(settings, operations, true)
        val persisted = result.settings.mcpServers.single() as McpServerConfig.StreamableHTTPServer
        assertEquals(server.commonOptions.headers, persisted.commonOptions.headers)
        assertEquals(url.replace("mode=old", "mode=new"), persisted.url)
        for (secret in listOf("password-123", "query-456", "header-789")) {
            assertFalse(result.diff.toString().contains(secret))
        }
        assertThrows(IllegalArgumentException::class.java) {
            patch(settings, urlPath, JsonPrimitive(safeUrl.replace("example.com", "other.example")), true)
        }
        assertThrows(IllegalArgumentException::class.java) { patch(settings, header, JsonPrimitive("other")) }
    }

    @Test
    fun customBodiesInAssistantAndProviderModelRedactAndPreserveSecrets() {
        val bodies = listOf(
            CustomBody("client_token", JsonPrimitive("body-123")),
            CustomBody("payload", buildJsonObject { put("password", "nested-456") }),
        )
        val assistant = Assistant(customBodies = bodies)
        val provider = ProviderSetting.OpenAI(models = listOf(Model(modelId = "test", customBodies = bodies)))
        val settings = Settings(assistants = listOf(assistant), providers = listOf(provider)).normalized()
        for (parent in listOf("/assistants/0/customBodies", "/providers/0/models/0/customBodies")) {
            for (index in bodies.indices) {
                val path = "$parent/$index/value"
                assertEquals(marker, SettingsPathEngine.readPath(settings, path)["value"])
                assertThrows(IllegalArgumentException::class.java) { patch(settings, path, JsonPrimitive("other")) }
                val result = patch(settings, path, marker, true)
                assertEquals(SettingsPathEngine.readPath(settings, path), SettingsPathEngine.readPath(result.settings, path))
                assertEquals(encodeSettingsJson(settings), encodeSettingsJson(result.settings))
                assertTrue(result.diff.single().afterSummary.contains(marker.content))
            }
        }
    }

    @Test
    fun htmlResourcesAreProtectedThroughDirectParentAndRootPatches() {
        val settings = Settings().normalized()
        for (key in listOf("allowHtmlCardExternalResources", "allowHtmlCardFakeIp")) {
            val display = buildJsonObject { put(key, true) }
            val ops = listOf(
                SettingsPatchOperation("replace", "/displaySetting/$key", JsonPrimitive(true)),
                SettingsPatchOperation("merge", "/displaySetting", display),
                SettingsPatchOperation("merge", "", buildJsonObject { put("displaySetting", display) }),
            )
            for (operation in ops) {
                assertThrows(IllegalArgumentException::class.java) {
                    SettingsPathEngine.applyPatch(settings, listOf(operation), false)
                }
                val updated = SettingsPathEngine.applyPatch(settings, listOf(operation), true).settings.displaySetting
                assertTrue(if (key == "allowHtmlCardFakeIp") updated.allowHtmlCardFakeIp else updated.allowHtmlCardExternalResources)
            }
        }
    }

    @Test
    fun chatGPTRegistrationsAreProtectedInAccountHistoryAndProviders() {
        val registration = ChatGPTRegistration(clientId = "client-private", email = "private@example.com")
        val settings = Settings(providers = listOf(ProviderSetting.ChatGPT(registration = registration))).normalized()
        assertEquals(marker, SettingsPathEngine.readPath(settings, "/chatGPTRegistrations")["value"])
        assertEquals(marker, SettingsPathEngine.readPath(settings, "/providers/0/registration")["value"])
        assertThrows(IllegalArgumentException::class.java) {
            patch(settings, "/chatGPTRegistrations/0/planUsageGranted", JsonPrimitive(false))
        }
    }

    @Test
    fun assistantGrantsAreProtectedWhileOrdinaryEditsAndToolRemovalWork() {
        val server = McpServerConfig.StreamableHTTPServer()
        val assistant = Assistant(localTools = listOf(LocalToolOption.AppSettings))
        val settings = Settings(assistants = listOf(assistant), mcpServers = listOf(server)).normalized()
        val withoutPrivilegedTools = patch(settings, "/assistants/0/localTools", JsonArray(emptyList())).settings
        for (tool in listOf(LocalToolOption.AppSettings, LocalToolOption.PhoneUse)) {
            val toolJson = JsonInstant.encodeToJsonElement(LocalToolOption.serializer(), tool)
            assertThrows(IllegalArgumentException::class.java) {
                SettingsPathEngine.applyPatch(
                    withoutPrivilegedTools,
                    listOf(SettingsPatchOperation("add", "/assistants/0/localTools/-", toolJson)),
                    false,
                )
            }
        }
        val grants = mapOf(
            "mcpServers" to JsonArray(listOf(JsonPrimitive(server.id.toString()))),
            "workspaceId" to JsonPrimitive(Uuid.random().toString()),
            "extraWorkspaceIds" to JsonArray(listOf(JsonPrimitive(Uuid.random().toString()))),
        )
        grants.forEach { (field, value) ->
            assertThrows(IllegalArgumentException::class.java) { patch(settings, "/assistants/0/$field", value) }
            assertThrows(IllegalArgumentException::class.java) {
                SettingsPathEngine.applyPatch(
                    settings,
                    listOf(SettingsPatchOperation("merge", "/assistants/0", JsonObject(mapOf(field to value)))),
                    false,
                )
            }
        }
        val ordinary = Json.parseToJsonElement(
            """{"systemPrompt":"updated","regexes":[{"id":"${Uuid.random()}","findRegex":"a","replaceString":"b"}],"enabledExtensionIds":["edit-kit"]}""",
        )
        val result = SettingsPathEngine.applyPatch(
            settings, listOf(SettingsPatchOperation("merge", "/assistants/0", ordinary)), false,
        ).settings.assistants.single()
        assertEquals("updated", result.systemPrompt)
        assertEquals(1, result.regexes.size)
        assertEquals(setOf("edit-kit"), result.enabledExtensionIds)
        assertTrue(withoutPrivilegedTools.assistants.single().localTools.isEmpty())
    }

    @Test
    fun replacingRealProviderPreservesOmittedIdAndApiKeyUntilExplicitlyCleared() {
        val provider = ProviderSetting.OpenAI(apiKey = "provider-key")
        val settings = Settings(providers = listOf(provider)).normalized()
        val path = "/providers[id=${provider.id}]"
        val replacement = encodeSettingsJson(settings).getValue("providers").jsonArray.single().jsonObject
        val omittedBoth = patch(
            settings,
            path,
            JsonObject(replacement - "id" - "apiKey" + ("name" to JsonPrimitive("updated"))),
            true,
        )
        val updatedProvider = omittedBoth.settings.providers.single() as ProviderSetting.OpenAI
        assertEquals(provider.id, updatedProvider.id)
        assertEquals("provider-key", updatedProvider.apiKey)
        val cleared = patch(omittedBoth.settings, "$path/apiKey", JsonPrimitive(""), true)
        assertEquals("", (cleared.settings.providers.single() as ProviderSetting.OpenAI).apiKey)
    }

    @Test
    fun nestedSnakeCaseCustomBodyAndRelativeOrTemplatedUrlsAreRedactedAndRestored() {
        val nestedBody = Json.parseToJsonElement(
            """{"api_key":"sk-nested","access_token":"tok-nested","client_secret":"sec-nested","safe":"ok"}""",
        )
        val assistant = Assistant(customBodies = listOf(CustomBody("extra_config", nestedBody)))
        val provider = ProviderSetting.OpenAI(
            apiKey = "provider-key",
            chatCompletionsPath = "/v1/chat/completions?api_key=rel-secret&model=gpt",
        )
        val settings = Settings(assistants = listOf(assistant), providers = listOf(provider)).normalized()
        val redactedAssistant = SettingsPathEngine.readPath(settings, "/assistants/0/customBodies").toString()
        assertFalse(redactedAssistant.contains("sk-nested"))
        assertFalse(redactedAssistant.contains("tok-nested"))
        assertFalse(redactedAssistant.contains("sec-nested"))
        assertEquals(marker, SettingsPathEngine.readPath(settings, "/assistants/0/customBodies/0/value")["value"])

        val redactedProvider = SettingsPathEngine.readPath(settings, "/providers/0").toString()
        assertFalse(redactedProvider.contains("rel-secret"))
        assertTrue(redactedProvider.contains("/v1/chat/completions?api_key=__REDACTED__&model=gpt"))

        val templatedJson = buildJsonObject { put("quotaUrl", "{{baseUrl}}/credits?token=tpl-secret&view=1") }
        val redactedTemplate = redactJson(templatedJson)
        assertEquals("{{baseUrl}}/credits?token=__REDACTED__&view=1", redactedTemplate.jsonObject.getValue("quotaUrl").jsonPrimitive.content)
        val restoredTemplate = restoreRedactedSecrets(templatedJson, redactedTemplate)
        assertEquals("{{baseUrl}}/credits?token=tpl-secret&view=1", restoredTemplate.jsonObject.getValue("quotaUrl").jsonPrimitive.content)

        val blocked = assertThrows(IllegalArgumentException::class.java) {
            patch(
                settings,
                "/assistants/0/customBodies/0/value/api_key",
                JsonPrimitive("new-secret"),
                allowed = false,
            )
        }
        assertTrue(blocked.message.orEmpty().contains("Sensitive writes"))
    }

    @Test
    fun normalizedThresholdAppearsInDiff() {
        val settings = Settings().normalized()
        val result = patch(settings, "/autoCompressThreshold", JsonPrimitive(100))
        assertNotEquals(100f, result.settings.autoCompressThreshold)
        assertEquals(JsonPrimitive(result.settings.autoCompressThreshold).toString(), result.diff.single().afterSummary)
    }

    @Test
    fun approvalPreviewMasksDetachedAndPathTargetedValues() {
        val args = Json.parseToJsonElement(
            """{"operations":[{"op":"merge","path":"/assistants/0/customHeaders/0","value":{"second":"first-secret"}},{"op":"replace","path":"/assistants/0","value":{"first":"Authorization","second":"second-secret"}},{"op":"replace","path":"/endpoint","value":"opaque-third-secret"}]}""",
        )
        val preview = redactToolArguments(SettingsAgentToolNames.SETTINGS_PATCH, args).toString()
        assertFalse(preview.contains("-secret"))
        assertTrue(preview.contains(marker.content))
    }

    @Test
    fun rollbackGuardsHtmlResourcesAndSnapshotsThePriorValue() = withStore { store ->
        val snapshots = SettingsSnapshotStore(temp.newFolder())
        val before = store.awaitLoaded()
        val target = before.copy(displaySetting = before.displaySetting.copy(allowHtmlCardExternalResources = true))
        val snapshot = snapshots.capture(target, "test", "Enable HTML resources", emptyList())
        assertTrue(snapshots.restore(snapshot.id, store) { false }.isFailure)
        assertEquals(listOf(snapshot), snapshots.listSnapshots())
        assertFalse(store.awaitLoaded().displaySetting.allowHtmlCardExternalResources)
        assertTrue(snapshots.restore(snapshot.id, store) { true }.isSuccess)
        assertTrue(store.awaitLoaded().displaySetting.allowHtmlCardExternalResources)
        val prior = snapshots.listSnapshots().first()
        assertFalse(snapshots.readSnapshotSettings(prior.id)!!.second.displaySetting.allowHtmlCardExternalResources)
    }

    @Test
    fun invalidAndRacingPatchesLeaveNoOrphanSnapshot() = withStore { store ->
        val root = temp.newFolder()
        val snapshots = SettingsSnapshotStore(root)
        val invalid = runCatching {
            snapshots.updateWithSnapshot(store, "test", "Invalid patch") { before ->
                val result = patch(before, "/unknown", JsonPrimitive(true))
                SnapshotUpdate(result.settings, emptyList(), Unit)
            }
        }
        assertTrue(invalid.isFailure)
        var attempt = 0
        val raced = runCatching {
            snapshots.updateWithSnapshot(store, "test", "Raced patch") { before ->
                val result = patch(before, "/autoCompressThreshold", JsonPrimitive(0.9))
                runBlocking { store.update { it.copy(titlePrompt = "Concurrent edit ${++attempt}") } }
                SnapshotUpdate(result.settings, emptyList(), Unit)
            }
        }
        assertTrue(raced.isFailure)
        assertEquals(3, attempt)
        assertTrue(snapshots.listSnapshots().isEmpty())
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun indexedPatchAbortsAfterConcurrentReorderAndRemovesItsSnapshot() = withStore { store ->
        val root = temp.newFolder()
        val snapshots = SettingsSnapshotStore(root)
        val first = Assistant(name = "first")
        val second = Assistant(name = "second")
        store.update { it.copy(assistants = listOf(first, second)) }
        val ops = listOf(SettingsPatchOperation("replace", "/assistants/0/name", JsonPrimitive("edited")))
        assertTrue(hasNumericArrayIndex(ops))
        assertFalse(hasNumericArrayIndex(listOf(ops.single().copy(path = "/assistants[id=${first.id}]/name"))))
        var attempts = 0
        val result = runCatching {
            snapshots.updateWithSnapshot(store, "test", "Indexed patch", allowRetryOnConflict = !hasNumericArrayIndex(ops)) { before ->
                val patch = SettingsPathEngine.applyPatch(before, ops, false)
                attempts++
                runBlocking { store.update { it.copy(assistants = listOf(second, first)) } }
                SnapshotUpdate(patch.settings, ops.map { it.path }, Unit)
            }
        }
        assertTrue(result.exceptionOrNull() is IllegalStateException)
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("数字下标"))
        assertEquals(1, attempts)
        assertEquals(listOf(second, first), store.awaitLoaded().assistants)
        assertTrue(snapshots.listSnapshots().isEmpty())
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun deferredSnapshotsLoadAndPruneOnlyOnFirstUse() = runBlocking {
        val root = temp.newFolder()
        val snapshot = SettingsSnapshotStore(root).capture(Settings().normalized(), "test", "Saved", emptyList())
        val corrupt = root.resolve("corrupt.json").apply { writeText("invalid") }
        val deferred = SettingsSnapshotStore.deferred(root)
        assertTrue(deferred.snapshotsFlow.value.isEmpty())
        assertTrue(corrupt.exists())
        deferred.ensureLoaded()
        assertEquals(listOf(snapshot), deferred.snapshotsFlow.value)
        assertFalse(corrupt.exists())
        val reopened = SettingsSnapshotStore.deferred(root)
        assertEquals(listOf(snapshot), reopened.listSnapshots())
        assertTrue(SettingsSnapshotStore.deferred(root).delete(snapshot.id))
        assertTrue(SettingsSnapshotStore.deferred(root).listSnapshots().isEmpty())
    }

    @Test
    fun clearAndPruneRemoveCorruptSnapshotFiles() = runBlocking {
        val root = temp.newFolder()
        val file = root.resolve("corrupt.json")
        file.writeText("invalid")
        val snapshots = SettingsSnapshotStore(root)
        assertFalse(file.exists())
        file.writeText("invalid")
        snapshots.capture(Settings().normalized(), "test", "Valid", emptyList())
        assertFalse(file.exists())
        file.writeText("invalid")
        snapshots.clear()
        assertTrue(root.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun extensionReplacementRequiresDeclaredPermissionsAndPersistsDisabledState() = runBlocking {
        val root = temp.newFolder()
        val storage = ExtensionStorage(temp.newFolder())
        val repo = ExtensionRepository(root, storage)
        val manifest = ExtensionManifest(
            "test-kit", "Test",
            capabilities = setOf(ExtensionCapability.PROMPT),
            permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("example.com")),
        )
        val existing = repo.createExtension(manifest, "const value = 1;")
        val policy = SettingsAgentPolicyStore()
        val explicit = buildJsonObject {
            put("capabilities", JsonArray(emptyList()))
            putJsonObject("permissions") { put("kv", true) }
        }
        val rejectedByPolicy = runCatching {
            upsertAgentExtension(repo, policy, manifest.id, explicit, "const value = 2;", false)
        }.exceptionOrNull()
        assertTrue(rejectedByPolicy?.message.orEmpty().contains("Sensitive writes"))
        policy.setAllowSensitiveWrites(true)
        for (key in explicit.keys) {
            val partial = JsonObject(explicit - key)
            assertTrue(missingExtensionPermissionDeclaration(existing, partial, "const value = 2;"))
            val rejected = runCatching {
                upsertAgentExtension(repo, policy, manifest.id, partial, "const value = 2;", false)
            }.exceptionOrNull()
            assertTrue(rejected is IllegalArgumentException)
            assertTrue(rejected?.message.orEmpty().contains("必须显式声明"))
        }
        assertEquals(existing, repo.listInstalled().single())
        val updated = upsertAgentExtension(repo, policy, manifest.id, explicit, "const value = 2;", false)
        assertFalse(updated.enabled)
        assertEquals("const value = 2;", updated.scriptSource)
        assertEquals(ExtensionPermissions(kv = true), updated.manifest.permissions)
        assertTrue(updated.manifest.capabilities.isEmpty())
        assertEquals(updated, ExtensionRepository(root, storage).listInstalled().single())
    }

    @Test
    fun disabledExtensionRecordsDisablementBeforeWritingPackage() = runBlocking {
        val root = temp.newFolder()
        val storage = ExtensionStorage(temp.newFolder())
        val repo = ExtensionRepository(root, storage)
        val manifest = ExtensionManifest("test-kit", "Test")
        val occupied = root.resolve("test-kit/package.json")
        assertTrue(occupied.mkdirs())
        occupied.resolve("obstruction").writeText("Block the package write")
        val failed = runCatching { repo.upsertExtension(manifest, "const value = 1;", enabled = false) }
        assertTrue(failed.isFailure)
        val disabled = Json.decodeFromString<Set<String>>(root.resolve("disabled_extensions.json").readText())
        assertTrue(manifest.id in disabled)
        assertTrue(ExtensionRepository(root, storage).listInstalled().isEmpty())
    }

    @Test
    fun skillDirectoryCollisionPreservesExistingSkill() {
        val root = temp.newFolder("requested")
        val file = root.resolve("SKILL.md")
        val content = "---\nname: another-skill\ndescription: Test skill\n---\nExisting content"
        file.writeText(content)
        val failure = assertThrows(IllegalArgumentException::class.java) {
            checkSkillDirectoryCollision(root, "requested")
        }
        assertTrue(failure.message.orEmpty().contains("collision"))
        assertEquals(content, file.readText())
        checkSkillDirectoryCollision(root, "another-skill")
    }

    @Test
    fun finalAuditEdgeCasesAreBlockedAndRedacted() {
        val quotaProvider = ProviderSetting.OpenAI(
            apiKey = "k",
            quotaQuery = QuotaQuery(body = """{"secret":"private-value","mode":"read"}"""),
        )
        val first = Assistant(name = "First", customBodies = listOf(CustomBody("client_token", JsonPrimitive("cb-secret"))))
        val second = Assistant(name = "Second")
        val settings = Settings(providers = listOf(quotaProvider), assistants = listOf(first, second)).normalized()

        val readBody = SettingsPathEngine.readPath(settings, "/providers/0/quotaQuery/body").toString()
        assertFalse(readBody.contains("private-value"))
        assertTrue(readBody.contains(marker.content))

        val encodedAssistants = encodeSettingsJson(settings).getValue("assistants").jsonArray
        assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(
                settings,
                listOf(
                    SettingsPatchOperation("replace", "/assistants/0", encodedAssistants[1]),
                    SettingsPatchOperation("replace", "/assistants/1", encodedAssistants[0]),
                ),
                true,
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            SettingsPathEngine.applyPatch(
                settings,
                listOf(SettingsPatchOperation("remove", "/assistants/0/customBodies/0/value")),
                true,
            )
        }
    }

    private fun patch(settings: Settings, path: String, value: JsonElement, allowed: Boolean = false) =
        SettingsPathEngine.applyPatch(settings, listOf(SettingsPatchOperation("replace", path, value)), allowed)

    private fun withStore(block: suspend (SettingsStore) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val data = PreferenceDataStoreFactory.create(scope = scope) { temp.root.resolve("settings.preferences_pb") }
            block(SettingsStore(data, scope))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }
}
