package me.rerere.rikkahub.enhancement.settingsagent

import android.content.res.Resources
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.provider.Model
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.enhancement.extensions.extensionIdPattern
import kotlin.uuid.Uuid

private const val REDACTED_VALUE = "__REDACTED__"
private val modelPaths = setOf(
    "/chatModelId", "/fastModelId", "/memoryModelId", "/autoMemoryModelId",
    "/imageGenerationModelId", "/translateModeId", "/ocrModelId",
)
private val reasoningPaths = setOf("/fastModelReasoningLevel", "/memoryModelReasoningLevel", "/autoMemoryModelReasoningLevel")
private val reasoningLabels = mapOf(
    "off" to R.string.reasoning_off,
    "auto" to R.string.reasoning_auto,
    "low" to R.string.reasoning_light,
    "medium" to R.string.reasoning_medium,
    "high" to R.string.reasoning_heavy,
    "xhigh" to R.string.reasoning_xhigh,
    "max" to R.string.reasoning_max,
)

private val arraySummary = Regex("""Array \(([0-9]+) items\)""")
private val objectSummary = Regex("""Object \(([0-9]+) fields(?:: [\s\S]*)?\)""")
private val jsonNumber = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

private fun String.decodedString(): String? {
    if (!startsWith('"') || !endsWith('"') || any { it < ' ' }) return null
    return runCatching { Json.decodeFromString<String>(this) }.getOrNull()
}

private fun String.isCompletePatchScalar(): Boolean {
    // SettingsPathEngine.summary() cuts off at 160, even in the middle of a number.
    if (length >= 160) return false
    if (this == "null" || this == "true" || this == "false" || jsonNumber.matches(this)) return true
    val text = decodedString() ?: return false
    return REDACTED_VALUE !in text && "[REDACTED]" !in text && !text.endsWith("…") &&
        !text.endsWith("...") && redactFreeTextSecrets(text) == text
}

internal fun isUnchangedPatchValue(before: String, after: String): Boolean =
    before == after && before.isCompletePatchScalar()

internal val SettingDiffItem.unchanged: Boolean
    get() = op == "replace" && !isSensitiveSettingsPath(path) && isUnchangedPatchValue(beforeSummary, afterSummary)

internal val SettingDiffItem.hasSummaries: Boolean
    get() = beforeSummary.isNotBlank() || afterSummary.isNotBlank()

internal fun executedPatchDiffs(result: JsonObject?, arguments: JsonObject?): List<SettingDiffItem> {
    if (result == null || result["error"]?.let { it != JsonNull } == true) return emptyList()
    val diff = result["diff"] as? JsonArray
    val items = diff ?: run {
        if ("diff" in result || result["truncated"] != JsonPrimitive(true) ||
            result.stringValue("snapshotId").isNullOrBlank()
        ) return emptyList()
        arguments?.get("operations") as? JsonArray ?: return emptyList()
    }
    val rows = items.mapNotNull { item ->
        val obj = item as? JsonObject ?: return@mapNotNull null
        val op = obj.stringValue("op") ?: if (diff != null) "replace" else return@mapNotNull null
        val path = obj.stringValue("path") ?: return@mapNotNull null
        // A truncated success confirms the operations, but never their effective values.
        if (diff == null) return@mapNotNull SettingDiffItem(path, op, "", "")
        SettingDiffItem(path, op, obj.stringValue("beforeSummary").orEmpty(), obj.stringValue("afterSummary").orEmpty())
    }
    return if (diff == null) rows else rows.withoutShiftedComparisons()
}

private val assistantBindings = setOf("enabledExtensionIds", "lorebookIds", "modeInjectionIds", "quickMessageIds")

private fun bindingField(segments: List<PathSegment>): String? {
    if (segments.size != 4 || segments[0] != PathSegment.Key("assistants")) return null
    fun isIndex(key: String) = key.toIntOrNull()?.let { it >= 0 && key == it.toString() } == true
    val assistant = segments[1]
    if (assistant is PathSegment.Key && !isIndex(assistant.name)) return null
    val item = (segments[3] as? PathSegment.Key)?.name ?: return null
    if (item != "-" && !isIndex(item)) return null
    return (segments[2] as? PathSegment.Key)?.name?.takeIf { it in assistantBindings }
}

internal fun settingsPatchTargetTitle(
    path: String,
    settings: Settings,
    compact: Boolean,
    string: (Int) -> String,
): String {
    val segments = runCatching { parseSettingsPath(path) }.getOrNull()
    val binding = segments?.let(::bindingField)
    val targetPath = if (binding != null) path.substringBeforeLast('/') else path
    val target = resolveSettingsReadTarget(targetPath, null, null, settings)
    if (target?.name != null) {
        val field = target.label?.let(string)
        val name = if (compact && field != null && target.name.length > 12) {
            target.name.take(11).dropLastWhile { it.isHighSurrogate() } + "…"
        } else target.name
        val index = if (binding != null) path.substringAfterLast('/').toIntOrNull() else null
        val label = if (index != null) "$field #${index.toLong() + 1}" else field
        return listOfNotNull(name, label).joinToString(" · ")
    }
    return settingsSchemaTitle(path, includeIds = true, string = string)
        ?: string(if (path.isEmpty()) R.string.ex_agent_path_global else R.string.ex_agent_change_settings)
}

internal data class CompactPatchField(
    val diff: SettingDiffItem,
    val label: String,
    val fieldId: Int? = null,
)

internal data class CompactPatchGroup(val name: String?, val fields: List<CompactPatchField>)

internal fun compactPatchGroups(
    diffs: List<SettingDiffItem>,
    settings: Settings,
    string: (Int) -> String,
): List<CompactPatchGroup> {
    val groups = mutableListOf<CompactPatchGroup>()
    val named = mutableMapOf<List<PathSegment>, MutableList<CompactPatchField>>()
    for (diff in diffs) {
        val path = diff.path
        val segments = runCatching { parseSettingsPath(path) }.getOrDefault(emptyList())
        val binding = bindingField(segments)
        val fieldPath = if (binding == null) path else path.substringBeforeLast('/')
        val parent = segments.dropLast(if (binding == null) 1 else 2)
        val target = if (parent.lastOrNull() is PathSegment.Id) {
            resolveSettingsReadTarget(fieldPath, null, null, settings)
        } else null
        if (target?.name == null || target.label == null) {
            val title = settingsPatchTargetTitle(path, settings, compact = true, string = string)
            groups += CompactPatchGroup(null, listOf(CompactPatchField(diff, title)))
            continue
        }
        // Use the complete selector chain, never the displayed name or a historical list index.
        val fields = named.getOrPut(parent) {
            mutableListOf<CompactPatchField>().also { groups += CompactPatchGroup(target.name, it) }
        }
        val index = if (binding != null) path.substringAfterLast('/').toIntOrNull() else null
        val label = string(target.label) + (index?.let { " #${it.toLong() + 1}" } ?: "")
        fields += CompactPatchField(diff, label, target.label)
    }
    return groups
}

private val previewTextFields = setOf(
    R.string.ex_agent_path_content, R.string.ex_agent_path_name, R.string.prompt_page_description,
    R.string.assistant_page_quick_message_title, R.string.ex_agent_path_system_prompt,
    R.string.assistant_page_message_template, R.string.assistant_page_compress_prompt,
    R.string.assistant_page_regex_find_regex, R.string.assistant_page_regex_replace_string,
)
private val previewWhitespace = Regex("\\s+")

internal data class PatchComparison(val before: String, val after: String)

// Only show a pair when the stored summaries contain both complete, safe values.
internal fun compactPatchComparison(
    path: String,
    before: String,
    after: String,
    format: (String) -> String,
): PatchComparison? {
    if (!before.isCompletePatchScalar() || !after.isCompletePatchScalar() || isSensitiveSettingsPath(path)) return null
    val target = resolveSettingsReadTarget(path, null, null)
    val label = target?.label
    val model = path in modelPaths || label == R.string.ex_agent_path_chat_model_id
    val reasoning = path in reasoningPaths || label == R.string.ex_agent_path_reasoning_level
    fun allowed(value: String): Boolean {
        val text = value.decodedString()
        return when {
            model -> value == "null" || text?.let { Uuid.parseOrNull(it) } != null
            reasoning -> text in reasoningLabels
            text == null -> target != null || settingsSchemaFields(path).joinToString("/", prefix = "/") == path
            else -> (label in previewTextFields || label in promptLabels.values) && Uuid.parseOrNull(text) == null
        }
    }
    if (!allowed(before) || !allowed(after)) return null
    fun preview(summary: String): String? = format(summary).replace(previewWhitespace, " ").trim().takeIf {
        it.isNotBlank() && REDACTED_VALUE !in it && "[REDACTED]" !in it && redactFreeTextSecrets(it) == it
    }
    val old = preview(before) ?: return null
    val new = preview(after) ?: return null
    if (old == new) return null
    // Leave room for both sides of a change when the two-line preview has a long common prefix.
    val limit = if (model) 24 else 14
    val prefix = old.commonPrefixWith(new).length
    fun excerpt(value: String): String {
        if (value.length <= limit) return value
        val start = value.safeTextBoundary((prefix - 3).coerceIn(0, value.length - limit))
        val end = value.safeTextBoundary(start + limit)
        return (if (start > 0) "…" else "") + value.substring(start, end) + (if (end < value.length) "…" else "")
    }
    val from = excerpt(old)
    val to = excerpt(new)
    return if (from == to) null else PatchComparison(from, to)
}

internal fun formatPatchValue(resources: Resources, settings: Settings, path: String, summary: String): String =
    formatPatchValue(settings, path, summary) { id, count ->
        if (count == null) resources.getString(id) else resources.getString(id, count)
    }

internal fun formatPatchValue(
    settings: Settings,
    path: String,
    summary: String,
    string: (Int, Int?) -> String,
): String {
    if (summary == "(missing)" || summary.isBlank()) return "—"
    if (summary == REDACTED_VALUE || summary == "[REDACTED]") return summary
    val text = summary.decodedString()
    if (text != null && (text == REDACTED_VALUE || text == "[REDACTED]")) return text
    if (isSensitiveSettingsPath(path)) return REDACTED_VALUE
    val segments = parseSettingsPath(path.trim())
    val keys = segments.filterIsInstance<PathSegment.Key>().map { it.name }
    if (keys.any { isHeaders(it) || it.equals("customBodies", true) || it.contains("secret", true) }) {
        return REDACTED_VALUE
    }

    arraySummary.matchEntire(summary)?.groupValues?.get(1)?.toIntOrNull()?.let {
        return string(R.string.ex_agent_array_preview, it)
    }
    objectSummary.matchEntire(summary)?.groupValues?.get(1)?.toIntOrNull()?.let {
        return string(R.string.ex_agent_object_preview, it)
    }
    if (summary.startsWith('[') || summary.startsWith('{')) {
        return when (val value = runCatching { Json.parseToJsonElement(summary) }.getOrNull()) {
            is JsonArray -> string(R.string.ex_agent_array_preview, value.size)
            is JsonObject -> string(R.string.ex_agent_object_preview, value.size)
            else -> "…"
        }
    }

    val assistantField = segments.size == 3 && segments.first() == PathSegment.Key("assistants")
    val field = (segments.lastOrNull() as? PathSegment.Key)?.name
    when (summary) {
        "null" -> return if (assistantField && field == "chatModelId") {
            string(R.string.media_creation_page_param_default, null)
        } else {
            string(R.string.tool_ui_list_files_empty, null)
        }
        "true" -> return string(R.string.media_creation_page_param_on, null)
        "false" -> return string(R.string.media_creation_page_param_off, null)
    }
    if (jsonNumber.matches(summary)) return summary
    if (text == null) return "…"
    if (text.isEmpty()) return string(R.string.tool_ui_list_files_empty, null)
    if (path in modelPaths || assistantField && field == "chatModelId") {
        val id = runCatching { Uuid.parse(text) }.getOrNull()
        if (id != null) settings.patchModelName(id)?.let { return it }
        val unknown = string(R.string.stats_page_unknown_model, null)
        return if (id == null) unknown else "$unknown #" + id.toString().take(8)
    }
    if (path in reasoningPaths || assistantField && field == "reasoningLevel") {
        reasoningLabels[text]?.let { return string(it, null) }
    }
    bindingField(segments)?.let { binding ->
        val valid = if (binding == "enabledExtensionIds") extensionIdPattern.matches(text) else Uuid.parseOrNull(text) != null
        return if (valid && redactFreeTextSecrets(text) == text) text else REDACTED_VALUE
    }
    if (resolveSettingsReadTarget(path, result = null, query = null) == null) return REDACTED_VALUE
    return redactFreeTextSecrets(text)
}

private fun Settings.patchModelName(id: Uuid): String? {
    fun Model.label() = displayName.ifBlank { modelId }.trim()
    val name = findModelById(id)?.label()?.takeIf { it.isNotEmpty() } ?: return null
    val safeName = redactFreeTextSecrets(name)
    val duplicates = providers.asSequence().flatMap { it.models.asSequence() }
        .filter { it.id != id && it.label() == name }
    val shortId = id.toString().take(8)
    if (duplicates.none()) return safeName
    val suffix = if (duplicates.any { it.id.toString().startsWith(shortId) }) id.toString() else shortId
    return "$safeName #$suffix"
}
