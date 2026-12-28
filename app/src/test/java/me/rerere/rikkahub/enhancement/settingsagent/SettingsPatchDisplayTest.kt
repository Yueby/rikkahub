package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.ModeInjection
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class SettingsPatchDisplayTest {
    private val modelPath = "/assistants/[id=a]/chatModelId"
    private val current = Model(modelId = "current-model")
    private val past = Model(modelId = "old-model", displayName = "Old Model")
    private val settings = Settings(
        chatModelId = current.id,
        providers = listOf(ProviderSetting.OpenAI(models = listOf(current, past))),
    )

    private fun display(path: String, summary: String, source: Settings = settings) =
        formatPatchValue(source, path, summary) { id, count ->
            if (count == null) id.toString() else "$id/$count"
        }

    private fun quoted(value: Any) = JsonPrimitive(value.toString()).toString()

    private fun title(path: String, source: Settings = settings, compact: Boolean = true) =
        settingsPatchTargetTitle(path, source, compact) { it.toString() }

    @Test
    fun lorebookEntryDepthPatchKeepsTheNamedTargetAndNumericComparison() {
        val entry = RegexInjection(name = "山谷气候", injectDepth = 4)
        val book = Lorebook(name = "地理", entries = listOf(entry))
        val source = settings.copy(lorebooks = listOf(book)).normalized()
        val path = "/lorebooks/[id=${book.id}]/entries/[id=${entry.id}]/injectDepth"
        val expectedTitle = "${entry.name} · ${R.string.prompt_page_inject_depth}"
        assertEquals(expectedTitle, title(path, source, compact = true))
        assertEquals(expectedTitle, title(path, source, compact = false))

        val patch = SettingsPathEngine.applyPatch(
            source,
            listOf(SettingsPatchOperation("replace", path, JsonPrimitive(2))),
            allowSensitiveWrites = false,
        )
        val diff = patch.diff.single()
        assertEquals(2, patch.settings.lorebooks.single().entries.single().injectDepth)
        assertEquals("4", diff.beforeSummary)
        assertEquals("2", diff.afterSummary)
        assertEquals(
            PatchComparison("4", "2"),
            compactPatchComparison(path, diff.beforeSummary, diff.afterSummary) { display(path, it, source) },
        )
    }

    @Test
    fun listTargetsUseRecordedPositionsAndOnlySchemaFields() {
        val mode = ModeInjection(name = "current-name")
        val source = settings.copy(modeInjections = listOf(mode))
        for (compact in listOf(true, false)) {
            for (i in 0..1) {
                val provider = title("/providers/$i/baseUrl", source, compact)
                assertTrue(provider, "#${i + 1}" in provider && R.string.ex_agent_path_base_url.toString() in provider)
                val priority = title("/modeInjections/$i/priority", source, compact)
                assertTrue(priority, "#${i + 1}" in priority && mode.name !in priority)
            }
            val stable = title("/modeInjections[id=${mode.id}]/priority", source, compact)
            assertEquals("${mode.name} · ${R.string.prompt_page_priority_label}", stable)
            val nested = title("/lorebooks/0/entries/1/content", source, compact)
            assertTrue(nested, "#1" in nested && "#2" in nested)
            for (path in listOf(
                "/providers[id=private]/baseUrl",
                "/private/token",
                "/assistants/0/customBodies/0/value/private/987",
                "/providers/0/customHeaders/private",
                "/providers/0/private/987",
            )) {
                val label = title(path, source, compact)
                assertFalse(label, "private" in label || "#988" in label)
            }
        }
        assertEquals("__REDACTED__", display("/providers/0/baseUrl", quoted("https://example.org/?token=secret")))
    }

    @Test
    fun assistantBindingOnlyShowsValidatedItemValues() {
        val assistant = Assistant(name = "写作")
        val source = settings.copy(assistants = listOf(assistant))
        val path = "/assistants/0/enabledExtensionIds/-"
        assertTrue("#1" in title(path, source))
        assertTrue("写作" in title("/assistants[id=${assistant.id}]/enabledExtensionIds/-", source))
        assertEquals("status-hud", display(path, quoted("status-hud")))
        assertEquals("status-hud", display("/assistants/[id=a]/enabledExtensionIds/1", quoted("status-hud")))
        for (value in listOf("sk-abcdefg", "ghp_abcdefg", "https://example.org", "Bearer secret", "../private")) {
            assertEquals("__REDACTED__", display(path, quoted(value)))
        }
        for (other in listOf(
            "/assistants/0/customHeaders/0/value",
            "/private/enabledExtensionIds/-",
            "$path/private"
        )) {
            assertEquals("__REDACTED__", display(other, quoted("status-hud")))
        }
        for (binding in listOf("lorebookIds", "modeInjectionIds", "quickMessageIds")) {
            val item = "/assistants/0/$binding/-"
            assertEquals(past.id.toString(), display(item, quoted(past.id)))
            assertEquals("__REDACTED__", display(item, quoted("private")))
        }
    }

    @Test
    fun shiftedIndexSuppressesComparisonForNewAndHistoricalBatches() {
        val first = ModeInjection(priority = 10)
        val second = ModeInjection(priority = 20)
        val source = settings.copy(modeInjections = listOf(first, second)).normalized()
        val path = "/modeInjections/0/priority"
        val patch = SettingsPathEngine.applyPatch(
            source,
            listOf(
                SettingsPatchOperation("remove", "/modeInjections/0"),
                SettingsPatchOperation("replace", path, JsonPrimitive(10)),
            ),
            allowSensitiveWrites = false,
        )
        assertEquals(second.copy(priority = 10), patch.settings.modeInjections.single())
        assertFalse(patch.diff.last().hasSummaries)
        assertFalse(patch.diff.last().unchanged)
        val old = Json.parseToJsonElement("""{"diff":[
            {"op":"remove","path":"/modeInjections/0"},
            {"op":"replace","path":"$path","beforeSummary":"10","afterSummary":"10"}
        ]}""").jsonObject
        val historical = executedPatchDiffs(old, null).last()
        assertFalse(historical.hasSummaries)
        assertFalse(historical.unchanged)
    }

    @Test
    fun normalizationCanShiftAnIndexAfterChangingAnId() {
        val modes = listOf(10, 10, 20, 20).map { ModeInjection(priority = it) }
        val source = settings.copy(modeInjections = modes).normalized()
        val path = "/modeInjections/2/priority"
        val patch = SettingsPathEngine.applyPatch(
            source,
            listOf(
                SettingsPatchOperation("replace", "/modeInjections/1/id", JsonPrimitive(modes.first().id.toString())),
                SettingsPatchOperation("replace", path, JsonPrimitive(10)),
            ),
            allowSensitiveWrites = false,
        )
        assertEquals(listOf(modes[0], modes[2].copy(priority = 10), modes[3]), patch.settings.modeInjections)
        assertFalse(patch.diff.last().hasSummaries)
        val old = Json.parseToJsonElement("""{"diff":[
            {"op":"replace","path":"/modeInjections/1/id"},
            {"op":"replace","path":"$path","beforeSummary":"20","afterSummary":"20"}
        ]}""").jsonObject
        assertFalse(executedPatchDiffs(old, null).last().unchanged)
    }

    @Test
    fun shiftsIncludeLaterInsertionsNestedListsAndMixedSelectorsButKeepStableComparisons() {
        fun keeps(path: String, op: String, other: String) = listOf(
            SettingDiffItem(path, "replace", "10", "20"),
            SettingDiffItem(other, op, "", ""),
        ).withoutShiftedComparisons().first().hasSummaries
        val path = "/modeInjections/1/priority"
        assertFalse(keeps(path, "add", "/modeInjections/0"))
        assertFalse(keeps(path, "remove", "/modeInjections[id=a]"))
        assertFalse(keeps(path, "replace", "/modeInjections"))
        assertFalse(keeps(path, "replace", "/modeInjections/0"))
        assertFalse(keeps(path, "merge", "/modeInjections[id=a]"))
        assertTrue(keeps(path, "merge", "/modeInjections/2"))
        assertTrue(keeps(path, "replace", "/modeInjections/0/priority"))
        assertFalse(keeps("/lorebooks[id=b]/entries/1/content", "remove", "/lorebooks/0/entries/0"))
        assertTrue(keeps(path, "remove", "/modeInjections/2"))
        assertTrue(keeps(path, "add", "/modeInjections/-"))
        assertTrue(keeps(path, "remove", "/quickMessages/0"))
        assertTrue(keeps("/modeInjections[id=b]/priority", "remove", "/modeInjections/0"))
    }

    @Test
    fun onlyTruncatedSuccessRecoversTargetsWithoutTakingValuesFromArguments() {
        val operations = (0..5).joinToString(",") {
            """{"op":"replace","path":"/modeInjections/$it/priority","value":123456,"afterSummary":"123456"}"""
        }
        val args = Json.parseToJsonElement("""{"operations":[$operations]}""").jsonObject
        val result = boundedSettingsResult(buildJsonObject {
            put("snapshotId", "abc12345")
            put("diff", "x".repeat(24_000))
        })
        val recovered = executedPatchDiffs(result, args)
        assertEquals(6, recovered.size)
        assertEquals(4, recovered.take(4).map { title(it.path) }.distinct().size)
        assertTrue(recovered.all { !it.unchanged && !it.hasSummaries })
        assertFalse("123456" in recovered.toString())
        for (json in listOf(
            """{"truncated":true}""",
            """{"snapshotId":"x"}""",
            """{"truncated":false,"snapshotId":"x"}""",
            """{"truncated":true,"snapshotId":"x","error":"failed"}""",
            """{"truncated":true,"snapshotId":"x","diff":[]}""",
            """{"truncated":"true","snapshotId":"x"}""",
        )) {
            assertTrue(json, executedPatchDiffs(Json.parseToJsonElement(json).jsonObject, args).isEmpty())
        }
    }

    @Test
    fun modelUsesRecordedIdWithoutFallingBackToCurrentSelection() {
        assertEquals("Old Model", display(modelPath, quoted(past.id)))
        assertEquals("current-model", display("/chatModelId", quoted(current.id)))
        val missing = Uuid.parse("12345678-1234-4321-8123-123456789abc")
        assertEquals(R.string.stats_page_unknown_model.toString() + " #12345678", display(modelPath, quoted(missing)))
        assertEquals(R.string.media_creation_page_param_default.toString(), display(modelPath, "null"))
        assertEquals("—", display(modelPath, "(missing)"))
    }

    @Test
    fun sameNamesRemainDistinctEvenAcrossProviders() {
        val other = past.copy(id = Uuid.random())
        val source = settings.copy(providers = settings.providers + ProviderSetting.OpenAI(models = listOf(other)))
        val first = display(modelPath, quoted(past.id), source)
        val second = display(modelPath, quoted(other.id), source)
        assertTrue(first.startsWith("Old Model"))
        assertTrue(second.startsWith("Old Model"))
        assertNotEquals(first, second)
    }

    @Test
    fun reasoningLabelsApplyOnlyToReasoningFields() {
        for ((level, id) in mapOf(
            "off" to R.string.reasoning_off,
            "auto" to R.string.reasoning_auto,
            "low" to R.string.reasoning_light,
            "medium" to R.string.reasoning_medium,
            "high" to R.string.reasoning_heavy,
            "xhigh" to R.string.reasoning_xhigh,
            "max" to R.string.reasoning_max,
        )) {
            assertEquals(id.toString(), display("/assistants/[id=a]/reasoningLevel", quoted(level)))
        }
        assertEquals("medium", display("/assistants/0/name", quoted("medium")))
        assertEquals("future", display("/assistants[id=a]/reasoningLevel", quoted("future")))
    }

    @Test
    fun scalarsAndCollectionCountsDoNotExposeObjectHintsOrContents() {
        assertEquals("hello \"world\"", display("/assistants/0/name", quoted("hello \"world\"")))
        assertEquals("0.80", display("/assistants/0/temperature", "0.80"))
        assertEquals(R.string.tool_ui_list_files_empty.toString(), display("/assistants/0/temperature", "null"))
        assertEquals(R.string.media_creation_page_param_on.toString(), display("/dynamicColor", "true"))
        assertEquals(R.string.media_creation_page_param_off.toString(), display("/dynamicColor", "false"))
        for (summary in listOf("Array (2 items)", """["one","two"]""")) {
            assertEquals(R.string.ex_agent_array_preview.toString() + "/2", display("/assistants", summary))
        }
        for (summary in listOf("Object (1 fields: name=private)", "Object (1 fields)", """{"name":"private"}""")) {
            assertEquals(R.string.ex_agent_object_preview.toString() + "/1", display("/assistants/0", summary))
        }
    }

    @Test
    fun secretsAndUnknownStringPathsStayHidden() {
        for (path in listOf("/providers/0/apiKey", "/assistants/0/customHeaders/0/value", "/unknown", "invalid")) {
            assertEquals("__REDACTED__", display(path, quoted("hidden")))
        }
        assertEquals("__REDACTED__", display(modelPath, quoted("__REDACTED__")))
        assertEquals("[REDACTED]", display(modelPath, quoted("[REDACTED]")))
        assertEquals("A [REDACTED]", display("/assistants/0/name", quoted("A sk-abcdefg")))
    }

    @Test
    fun compactTitlesPreserveInterleavedSameNameTargetsAndRepeatedPaths() {
        val first = ModeInjection(name = "同名 · 试写")
        val second = ModeInjection(name = first.name)
        val source = settings.copy(modeInjections = listOf(first, second))
        val firstPath = "/modeInjections/[id=${first.id}]/priority"
        val secondPath = "/modeInjections/[id=${second.id}]/priority"
        val result = Json.parseToJsonElement(
            """{"diff":[
                {"op":"replace","path":"$firstPath","beforeSummary":"10","afterSummary":"20"},
                {"op":"replace","path":"$secondPath","beforeSummary":"30","afterSummary":"40"},
                {"op":"replace","path":"$firstPath","beforeSummary":"20","afterSummary":"50"}
            ]}""",
        ).jsonObject
        val diffs = executedPatchDiffs(result, null)
        assertEquals(listOf(firstPath, secondPath, firstPath), diffs.map { it.path })
        assertEquals(listOf("20", "40", "50"), diffs.map { it.afterSummary })
        assertEquals(
            List(3) { "${first.name} · ${R.string.prompt_page_priority_label}" },
            diffs.map { title(it.path, source) },
        )
    }

    @Test
    fun compactComparisonKeepsTheActualChangeAndOmitsUnsafeOrIncompletePairs() {
        fun compare(path: String, from: String, to: String) =
            compactPatchComparison(path, from, to) { display(path, it) }
        val path = "/modeInjections/[id=rain]/content"
        val prefix = "这是一个很长的相同开头，天气 · 晴 → "
        val before = prefix + "小雨"
        val after = prefix + "大雪"
        assertEquals(
            PatchComparison("…" + before.takeLast(14), "…" + after.takeLast(14)),
            compare(path, quoted(before), quoted(after))
        )
        val longPrefix = "保留上下文".repeat(20)
        val change = compare(path, quoted(longPrefix + "小雨"), quoted(longPrefix + "大雪"))!!
        assertTrue(change.before.endsWith("小雨"))
        assertTrue(change.after.endsWith("大雪"))
        assertTrue(change.before.length <= 16 && change.after.length <= 16)
        assertEquals(PatchComparison("10", "20"), compare("/modeInjections/0/priority", "10", "20"))
        assertEquals(
            PatchComparison("Old Model", "current-model"),
            compare(modelPath, quoted(past.id), quoted(current.id))
        )
        for (incomplete in listOf("", "(missing)", "Array (3 items)", quoted("sk-abcdefg"), quoted("x".repeat(158)))) {
            assertEquals(null, compare(path, incomplete, quoted("next")))
        }
        assertEquals(null, compare("/providers/0/apiKey", quoted("old"), quoted("new")))
        assertEquals(null, compare("/assistants/0/customHeaders/0/value", "12", "34"))
        assertEquals(null, compare("/private", "1234", "5678"))
    }

    @Test
    fun unchangedRequiresIdenticalCompleteUnmaskedJsonScalars() {
        for (value in listOf("null", "true", "false", "-1.2e+3", quoted(""), quoted("medium"), quoted(past.id))) {
            assertTrue(value, isUnchangedPatchValue(value, value))
        }
        for (value in listOf(
            "", "(missing)", "Array (1 items)", "Object (0 fields)", "[]", "{}", "01", "NaN", "medium",
            "\"incomplete", quoted("cut…"), quoted("cut..."), "1".repeat(160), quoted("__REDACTED__"),
            quoted("token=[REDACTED]"), quoted("sk-abcdefg"), quoted("url?key=__REDACTED__"),
        )) {
            assertFalse(value, isUnchangedPatchValue(value, value))
        }
        assertFalse(isUnchangedPatchValue("1", "1.0"))
        assertFalse(isUnchangedPatchValue("true", quoted("true")))
        assertFalse(isUnchangedPatchValue(quoted("a"), "\"\\u0061\""))
    }
}
