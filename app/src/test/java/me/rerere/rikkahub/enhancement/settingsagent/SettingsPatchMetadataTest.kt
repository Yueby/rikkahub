package me.rerere.rikkahub.enhancement.settingsagent

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.ModeInjection
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import me.rerere.rikkahub.data.model.QuickMessage
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionStorage
import me.rerere.rikkahub.utils.JsonInstant
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsPatchMetadataTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test
    fun capturesFourFieldsByOperationOrdinalWithUnicodeAndTailOnlyEdits() {
        val prefix = "角色设定 🌙\n\"第一段\"\\原样\n".repeat(30)
        val assistant = Assistant(systemPrompt = prefix + "旧")
        val mode = ModeInjection(content = "旧模式")
        val entry = RegexInjection(content = "旧条目")
        val lorebook = Lorebook(entries = listOf(entry))
        val settings = Settings(
            assistants = listOf(assistant), modeInjections = listOf(mode), lorebooks = listOf(lorebook),
            titlePrompt = "旧标题",
        ).normalized()
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            replace("/assistants[id=${assistant.id}]/systemPrompt", prefix + "新"),
            replace("/modeInjections/0/content", "新模式"),
            replace("/lorebooks[id=${lorebook.id}]/entries/[id=${entry.id}]/content", "新条目"),
            replace("/titlePrompt", "新标题"),
        ), false)

        assertEquals(160, result.diff[0].beforeSummary.length)
        assertEquals(result.diff[0].beforeSummary, result.diff[0].afterSummary)
        assertEquals(
            listOf(
                PatchTextChange(prefix + "旧", prefix + "新"), PatchTextChange("旧模式", "新模式"),
                PatchTextChange("旧条目", "新条目"), PatchTextChange("旧标题", "新标题"),
            ),
            result.diff.mapIndexed { index, diff -> result.asTool().patchTextChange(index, diff) },
        )
    }

    @Test
    fun localEditsCanSkipFullTextCaptureWithoutChangingTheResult() {
        val settings = Settings(titlePrompt = "原文".repeat(200)).normalized()
        val edits = listOf(replace("/titlePrompt", settings.titlePrompt + "新增结尾"))
        val withMetadata = SettingsPathEngine.applyPatch(settings, edits, false)
        val localEdit = SettingsPathEngine.applyPatch(settings, edits, false, captureTextChanges = false)

        assertNotNull(withMetadata.patchDisplayMetadata())
        assertNull(localEdit.patchDisplayMetadata())
        assertEquals(withMetadata.copy(displayMetadata = null), localEdit)
    }

    @Test
    fun reflectsEffectiveValuesForAddAndRemove() {
        val message = QuickMessage(content = "原文")
        val path = "/quickMessages[id=${message.id}]/content"
        val settings = Settings(quickMessages = listOf(message)).normalized()
        val added = SettingsPathEngine.applyPatch(settings, listOf(SettingsPatchOperation("add", path, JsonPrimitive("新文"))), false)
        val removed = SettingsPathEngine.applyPatch(added.settings, listOf(SettingsPatchOperation("remove", path)), false)

        assertEquals(PatchTextChange("原文", "新文"), added.asTool().patchTextChange(0, added.diff.single()))
        assertEquals("", removed.settings.quickMessages.single().content)
        assertEquals(PatchTextChange("新文", ""), removed.asTool().patchTextChange(0, removed.diff.single()))
    }

    @Test
    fun encodesAnAbsentSideOnlyForAddOrRemove() {
        val path = "/titlePrompt"
        val diffs = listOf(SettingDiffItem(path, "add", "", ""), SettingDiffItem(path, "remove", "", ""))
        val changes = listOf(
            safePatchTextChange("add", null, JsonPrimitive("")),
            safePatchTextChange("remove", JsonPrimitive(""), null),
        )
        val metadata = buildSettingsPatchMetadata(diffs) { index, _ -> changes[index] }
        val tool = outputTool(listOf(UIMessagePart.Text("{}", metadata)))

        assertEquals(PatchTextChange(null, ""), tool.patchTextChange(0, diffs[0]))
        assertEquals(PatchTextChange("", null), tool.patchTextChange(1, diffs[1]))
        assertNull(safePatchTextChange("replace", null, JsonPrimitive("")))
        assertNull(safePatchTextChange("add", JsonNull, JsonPrimitive("")))
        assertNull(safePatchTextChange("replace", JsonArray(emptyList()), JsonPrimitive("")))
        assertNull(safePatchTextChange("replace", JsonPrimitive(""), JsonObject(emptyMap())))
    }

    @Test
    fun redactsBothTextSidesAndSkipsSensitiveAndUnlistedPaths() {
        val assistant = Assistant(name = "旧名字", systemPrompt = "Bearer before-credential\n旧提示词")
        val settings = Settings(assistants = listOf(assistant), webServerAccessPassword = "old-private").normalized()
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            replace("/webServerAccessPassword", "new-private"),
            replace("/assistants/0/name", "不在白名单的名字"),
            replace("/assistants/0/systemPrompt", "api_key=sk-example-secret\n新提示词"),
            replace("/titlePrompt", "__REDACTED__"),
        ), true)
        val tool = result.asTool()
        val metadata = result.patchDisplayMetadata()!!

        assertEquals(setOf("2"), metadata.getValue("settingsPatch").jsonObject.keys)
        assertEquals(
            PatchTextChange("Bearer [REDACTED]\n旧提示词", "api_key=[REDACTED]\n新提示词"),
            tool.patchTextChange(2, result.diff[2]),
        )
        for (secret in listOf("before-credential", "sk-example-secret", "old-private", "new-private")) {
            assertFalse(metadata.toString().contains(secret))
        }
    }

    @Test
    fun skipsShiftedIndexesButKeepsAStableIdSelector() {
        val first = QuickMessage(content = "第一条")
        val second = QuickMessage(content = "第二条")
        val settings = Settings(quickMessages = listOf(first, second)).normalized()
        val remove = SettingsPatchOperation("remove", "/quickMessages/0")
        val shifted = SettingsPathEngine.applyPatch(settings, listOf(remove, replace("/quickMessages/0/content", "已修改")), false)
        assertNull(shifted.patchDisplayMetadata())

        val stable = SettingsPathEngine.applyPatch(
            settings, listOf(remove, replace("/quickMessages[id=${second.id}]/content", "已修改")), false,
        )
        assertEquals(PatchTextChange("第二条", "已修改"), stable.asTool().patchTextChange(1, stable.diff[1]))
    }

    @Test
    fun skipsDuplicateEditsAndAmbiguousItemIds() {
        val assistant = Assistant(systemPrompt = "原提示词")
        val entry = RegexInjection(content = "原条目")
        val lorebook = Lorebook(entries = listOf(entry, entry.copy(content = "重复 ID")))
        val settings = Settings(assistants = listOf(assistant), lorebooks = listOf(lorebook)).normalized()
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            replace("/assistants/0/systemPrompt", "过渡"),
            replace("/assistants/[id=${assistant.id}]/systemPrompt", "最终"),
            replace("/lorebooks/0/entries/0/content", "已修改"),
        ), false)

        assertEquals("最终", result.settings.assistants.single().systemPrompt)
        assertEquals("已修改", result.settings.lorebooks.single().entries.first().content)
        assertNull(result.patchDisplayMetadata())
    }

    @Test
    fun marksUnchangedWithoutCopyingTextAndLimitsTotalUtf8Bytes() {
        val large = "🌙".repeat(19_000)
        val huge = "🌙".repeat(70_000)
        val settings = Settings(titlePrompt = large, translatePrompt = large, ocrPrompt = huge, suggestionPrompt = huge).normalized()
        val result = SettingsPathEngine.applyPatch(settings, listOf(
            replace("/ocrPrompt", huge),
            replace("/suggestionPrompt", "太大，跳过完整对比"),
            replace("/titlePrompt", large + "新"),
            replace("/translatePrompt", large + "新"),
            replace("/assistants/0/systemPrompt", "仍能记录短文本"),
        ), false)
        val metadata = result.patchDisplayMetadata()!!
        val tool = result.asTool()

        assertTrue(metadata.toString().encodeToByteArray().size <= 256 * 1024)
        assertEquals(setOf("0", "2", "4"), metadata.getValue("settingsPatch").jsonObject.keys)
        assertEquals(PatchTextChange.Unchanged, tool.patchTextChange(0, result.diff[0]))
        assertFalse(metadata.toString().contains(huge))
        assertEquals(PatchTextChange(large, large + "新"), tool.patchTextChange(2, result.diff[2]))
        assertEquals("仍能记录短文本", tool.patchTextChange(4, result.diff[4])?.after)
    }

    @Test
    fun ignoresLegacyAndMismatchedRecords() {
        val result = SettingsPathEngine.applyPatch(Settings().normalized(), listOf(replace("/titlePrompt", "新标题")), false)
        val diff = result.diff.single()
        val tool = result.asTool()

        assertNull(outputTool(listOf(UIMessagePart.Text("{}"))).patchTextChange(0, diff))
        assertNull(tool.patchTextChange(1, diff))
        assertNull(tool.patchTextChange(-1, diff))
        assertNull(tool.patchTextChange(0, diff.copy(op = "add")))
        assertNull(tool.patchTextChange(0, diff.copy(path = "/translatePrompt")))
        assertNull(tool.copy(toolName = "settings_edit").patchTextChange(0, diff))
        assertNotNull(tool.patchTextChange(0, diff.copy(beforeSummary = "", afterSummary = "")))
    }

    @Test
    fun rootMergeChecksBindingsAgainstInstalledScripts() = withStore { store, snapshots ->
        val extensions = ExtensionRepository(temporary.newFolder(), ExtensionStorage(temporary.newFolder()))
        val manifest = ExtensionManifest("local-script", "Local script")
        extensions.createExtension(manifest, "const label = 'demo';")
        val assistants = store.awaitLoaded().assistants
        val target = assistants.first().copy(enabledExtensionIds = setOf(manifest.id))
        val value = buildJsonObject {
            put("assistants", JsonInstant.encodeToJsonElement(listOf(target) + assistants.drop(1)))
        }
        val tool = createSettingsPatchTool(store, SettingsAgentPolicyStore(), snapshots, extensions = extensions)
        tool.execute(buildInput(listOf(SettingsPatchOperation("merge", "", value))))
        assertEquals(setOf(manifest.id), store.awaitLoaded().assistants.first().enabledExtensionIds)
    }

    @Test
    fun attachesMetadataToExecutedOutputAndPersistsThroughMessageSerialization() = withStore { store, snapshots ->
        val before = "正文\n🌙".repeat(100) + "旧"
        val after = before.dropLast(1) + "新"
        store.update { it.copy(titlePrompt = before) }
        val settings = store.awaitLoaded()
        val operations = listOf(replace("/titlePrompt", after))
        val input = buildInput(operations)
        val output = createSettingsPatchTool(store, SettingsAgentPolicyStore(), snapshots).execute(input)
        val text = output.single() as UIMessagePart.Text
        val expected = SettingsPathEngine.applyPatch(settings, operations, false)
        val snapshot = snapshots.listSnapshots().single()
        val expectedJson = buildJsonObject {
            put("snapshotId", snapshot.id)
            put("summary", snapshot.summary)
            put("diff", JsonInstant.encodeToJsonElement(expected.diff))
        }

        assertEquals(expectedJson.toString(), text.text)
        assertEquals(expected.patchDisplayMetadata(), text.metadata)
        assertFalse(text.text.contains("settingsPatch"))
        assertEquals(after, store.awaitLoaded().titlePrompt)

        val message = UIMessage.assistant("").copy(parts = listOf(outputTool(output, input)))
        val restored = JsonInstant.decodeFromString<UIMessage>(JsonInstant.encodeToString(message))
        val tool = restored.parts.single() as UIMessagePart.Tool
        assertEquals(PatchTextChange(before, after), tool.patchTextChange(0, expected.diff.single()))
    }

    @Test
    fun keepsMetadataWhenTheModelResultIsTruncatedAndOmitsItOnAnAtomicFailure() = withStore { store, snapshots ->
        val before = "旧".repeat(180)
        val after = "新".repeat(180)
        store.update { settings ->
            settings.copy(titlePrompt = before, assistants = listOf(settings.assistants.first().copy(name = before)))
        }
        val tool = createSettingsPatchTool(store, SettingsAgentPolicyStore(), snapshots)
        val failed = tool.execute(buildInput(listOf(replace("/titlePrompt", after), replace("/unknown", "错误"))))
        val failure = failed.single() as UIMessagePart.Text
        assertNull(failure.metadata)
        assertTrue("error" in Json.parseToJsonElement(failure.text).jsonObject)
        assertEquals(before, store.awaitLoaded().titlePrompt)
        assertTrue(snapshots.listSnapshots().isEmpty())

        val operations = listOf(replace("/titlePrompt", after)) + List(70) { replace("/assistants/0/name", after) }
        val input = buildInput(operations)
        val output = tool.execute(input)
        val payload = Json.parseToJsonElement((output.single() as UIMessagePart.Text).text).jsonObject
        val diffs = executedPatchDiffs(payload, input)

        assertEquals(JsonPrimitive(true), payload["truncated"])
        assertFalse("diff" in payload)
        assertEquals(operations.size, diffs.size)
        assertEquals("", diffs[0].beforeSummary)
        assertEquals(PatchTextChange(before, after), outputTool(output, input).patchTextChange(0, diffs[0]))
    }

    private fun withStore(block: suspend (SettingsStore, SettingsSnapshotStore) -> Unit) = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val data = PreferenceDataStoreFactory.create(scope = scope) { temporary.root.resolve("settings.preferences_pb") }
            block(SettingsStore(data, scope), SettingsSnapshotStore(temporary.newFolder()))
        } finally {
            scope.coroutineContext.job.cancelAndJoin()
        }
    }

    private fun replace(path: String, value: String) = SettingsPatchOperation("replace", path, JsonPrimitive(value))

    private fun buildInput(operations: List<SettingsPatchOperation>) = buildJsonObject {
        put("operations", JsonInstant.encodeToJsonElement(operations))
        put("reason", "修改测试提示词")
    }

    private fun SettingsPatchResult.asTool() = outputTool(listOf(UIMessagePart.Text("{}", patchDisplayMetadata())))

    private fun outputTool(output: List<UIMessagePart>, input: JsonObject = JsonObject(emptyMap())) = UIMessagePart.Tool(
        toolCallId = "patch",
        toolName = SettingsAgentToolNames.SETTINGS_PATCH,
        input = input.toString(),
        output = output,
    )
}
