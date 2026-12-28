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
internal val reasoningLabels = mapOf(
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

internal fun String.isCompletePatchScalar(): Boolean {
    // SettingsPathEngine.summary() cuts off at 160, even in the middle of a number.
    if (length >= 160) return false
    if (this == "null" || this == "true" || this == "false" || jsonNumber.matches(this)) return true
    val text = decodedString() ?: return false
    return REDACTED_VALUE !in text && "[REDACTED]" !in text && !text.endsWith("…") &&
        !text.endsWith("...") && redactFreeTextSecrets(text) == text
}

internal fun String.isMissingPatchSummary(): Boolean = isBlank() || this == "(missing)"

internal fun String.isRedactedPatchValue(): Boolean = this == REDACTED_VALUE || this == "[REDACTED]"

internal fun isIncompletePatchValue(summary: String, formatted: String): Boolean =
    formatted == "…" && summary != "\"…\""

internal fun isStructuralPatchSummary(summary: String): Boolean {
    if (arraySummary.matches(summary) || objectSummary.matches(summary)) return true
    if (!summary.startsWith('[') && !summary.startsWith('{')) return false
    val parsed = runCatching { Json.parseToJsonElement(summary) }.getOrNull()
    return parsed is JsonArray || parsed is JsonObject
}

internal fun isSafePatchTextChange(path: String, textChange: PatchTextChange): Boolean {
    if (isSensitiveSettingsPath(path)) return false
    fun safe(text: String?): Boolean = text == null ||
        (!text.containsRedactionMarker() && redactFreeTextSecrets(text) == text)
    return safe(textChange.before) && safe(textChange.after)
}

internal fun isEffectivelyUnchangedPatch(
    diff: SettingDiffItem,
    textChange: PatchTextChange?,
): Boolean {
    if (diff.op != "replace" || isSensitiveSettingsPath(diff.path)) return false
    if (textChange == PatchTextChange.Unchanged) return true
    if (textChange != null) return textChange.before != null && textChange.before == textChange.after &&
        isSafePatchTextChange(diff.path, textChange)
    return diff.unchanged
}

private fun samePatchSegment(a: PathSegment, b: PathSegment): Boolean = when {
    a == b -> true
    a is PathSegment.Id && b is PathSegment.Key && b.name.toIntOrNull() != null -> true
    b is PathSegment.Id && a is PathSegment.Key && a.name.toIntOrNull() != null -> true
    else -> false
}

internal fun isRepeatedOrOverlappingPatchPath(
    diffs: List<SettingDiffItem>,
    index: Int,
): Boolean = overlappingPatchPathIndices(diffs, index)?.isNotEmpty() ?: true

internal fun hasAmbiguousRepeatedEndpointSummary(
    diffs: List<SettingDiffItem>,
    index: Int,
): Boolean {
    val overlapping = overlappingPatchPathIndices(diffs, index) ?: return true
    if (overlapping.isEmpty()) return false
    val current = diffs[index]
    return current.unchanged || overlapping.any { otherIndex ->
        val other = diffs[otherIndex]
        other.beforeSummary == current.beforeSummary && other.afterSummary == current.afterSummary
    }
}

private fun overlappingPatchPathIndices(
    diffs: List<SettingDiffItem>,
    index: Int,
): List<Int>? {
    if (index !in diffs.indices) return null
    val target = runCatching { parseSettingsPath(diffs[index].path) }.getOrNull() ?: return null
    if (diffs.size < 2) return emptyList()
    val targetIsAppend = diffs[index].op == "add" && target.lastOrNull() == PathSegment.Key("-")
    return buildList {
        for (j in diffs.indices) {
            if (j == index) continue
            val other = runCatching { parseSettingsPath(diffs[j].path) }.getOrNull() ?: continue
            // 多次向同一数组末尾追加 ("/-") 对应不同新元素，不是对同一项的重复修改。
            if (targetIsAppend && diffs[j].op == "add" && other.lastOrNull() == PathSegment.Key("-")) {
                continue
            }
            val sharedLen = minOf(target.size, other.size)
            if ((0 until sharedLen).all { samePatchSegment(target[it], other[it]) }) {
                add(j)
            }
        }
    }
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

private val previewTextFields = setOf(
    R.string.ex_agent_path_content, R.string.ex_agent_path_name, R.string.prompt_page_description,
    R.string.assistant_page_quick_message_title, R.string.ex_agent_path_system_prompt,
    R.string.assistant_page_message_template, R.string.assistant_page_compress_prompt,
    R.string.assistant_page_regex_find_regex, R.string.assistant_page_regex_replace_string,
)
private val previewWhitespace = Regex("\\s+")

internal data class PatchComparison(val before: String, val after: String)

internal sealed interface CompactPatchPreview {
    data class Replaced(val before: String, val after: String) : CompactPatchPreview
    data class Added(val value: String) : CompactPatchPreview
    data class Removed(val value: String) : CompactPatchPreview
}

private const val PATCH_TEXT_INLINE_MAX_CHARS = 16
private const val PATCH_TEXT_SINGLE_SIDE_MAX_CHARS = 24
private const val PATCH_TEXT_CONTEXT_CHARS = 4
private const val PATCH_TEXT_SHORT_LIMIT = 14
private const val PATCH_TEXT_MAX_SCAN_LINES = 64

/**
 * 为 settings_patch 完整原文变更提取紧凑聚焦摘要：
 * 短单行直接展示，多行或超长单行（含 160 字符之后的变化）定位首处实际差异并裁剪共同前后缀。
 */
internal fun compactPatchTextPreview(
    path: String,
    before: String,
    after: String,
    emptyLabel: String,
    maxChars: Int = PATCH_TEXT_INLINE_MAX_CHARS,
    contextChars: Int = PATCH_TEXT_CONTEXT_CHARS,
): CompactPatchPreview? {
    if (isSensitiveSettingsPath(path) || before == after) return null
    if (before.containsRedactionMarker() || after.containsRedactionMarker() ||
        redactFreeTextSecrets(before) != before || redactFreeTextSecrets(after) != after
    ) return null

    if (before.isEmpty()) {
        val added = compactSinglePatchExcerpt(after, maxChars) ?: return null
        return CompactPatchPreview.Replaced(emptyLabel, added)
    }
    if (after.isEmpty()) {
        val removed = compactSinglePatchExcerpt(before, maxChars) ?: return null
        return CompactPatchPreview.Replaced(removed, emptyLabel)
    }

    if ('\n' !in before && '\r' !in before && '\n' !in after && '\r' !in after) {
        val oldNorm = before.replace(previewWhitespace, " ").trim()
        val newNorm = after.replace(previewWhitespace, " ").trim()
        if (oldNorm.isNotEmpty() && newNorm.isNotEmpty() && oldNorm != newNorm &&
            oldNorm.length <= PATCH_TEXT_SHORT_LIMIT && newNorm.length <= PATCH_TEXT_SHORT_LIMIT
        ) {
            return CompactPatchPreview.Replaced(oldNorm, newNorm)
        }
    }

    val oldLines = splitComparablePatchLines(before)
    val newLines = splitComparablePatchLines(after)

    var prefix = 0
    while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
        prefix++
    }
    var oldEnd = oldLines.size
    var newEnd = newLines.size
    while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
        oldEnd--
        newEnd--
    }
    if (prefix == oldEnd && prefix == newEnd) return null

    if (prefix == newEnd) {
        val removed = firstNonBlankPatchLine(oldLines, prefix, oldEnd) ?: return null
        return CompactPatchPreview.Removed(truncatePatchExcerpt(removed, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
    }
    if (prefix == oldEnd) {
        val added = firstNonBlankPatchLine(newLines, prefix, newEnd) ?: return null
        return CompactPatchPreview.Added(truncatePatchExcerpt(added, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
    }

    val pairCount = minOf(oldEnd - prefix, newEnd - prefix, PATCH_TEXT_MAX_SCAN_LINES)
    for (offset in 0 until pairCount) {
        val rawOld = oldLines[prefix + offset]
        val rawNew = newLines[prefix + offset]
        if (rawOld == rawNew) continue
        focusPatchLinePair(rawOld, rawNew, maxChars, contextChars)?.let { return it }
    }

    if (pairCount == PATCH_TEXT_MAX_SCAN_LINES) return null
    if (oldEnd - prefix > pairCount) {
        firstNonBlankPatchLine(oldLines, prefix + pairCount, oldEnd)?.let {
            return CompactPatchPreview.Removed(truncatePatchExcerpt(it, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
        }
    }
    if (newEnd - prefix > pairCount) {
        firstNonBlankPatchLine(newLines, prefix + pairCount, newEnd)?.let {
            return CompactPatchPreview.Added(truncatePatchExcerpt(it, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
        }
    }
    return null
}

private fun splitComparablePatchLines(text: String): List<String> {
    if (text.isEmpty()) return emptyList()
    val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
    val trimmedEnd = if (normalized.endsWith('\n')) normalized.dropLast(1) else normalized
    return if (trimmedEnd.isEmpty()) emptyList() else trimmedEnd.split('\n')
}

private fun firstNonBlankPatchLine(lines: List<String>, start: Int, end: Int): String? {
    val limit = minOf(lines.size, end, start + PATCH_TEXT_MAX_SCAN_LINES)
    for (i in start until limit) {
        val cleaned = lines[i].replace(previewWhitespace, " ").trim()
        if (cleaned.isNotEmpty()) return cleaned
    }
    return null
}

private fun compactSinglePatchExcerpt(text: String, maxChars: Int): String? {
    val lines = splitComparablePatchLines(text)
    val line = firstNonBlankPatchLine(lines, 0, lines.size) ?: return null
    return truncatePatchExcerpt(line, maxChars)
}

private fun truncatePatchExcerpt(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    val cut = text.safeTextBoundary((maxChars - 1).coerceAtLeast(1))
    return text.substring(0, cut) + "…"
}

private fun focusPatchLinePair(
    rawOld: String,
    rawNew: String,
    maxChars: Int,
    contextChars: Int,
): CompactPatchPreview? {
    val oldNorm = rawOld.replace(previewWhitespace, " ").trim()
    val newNorm = rawNew.replace(previewWhitespace, " ").trim()
    if (oldNorm.isEmpty() && newNorm.isEmpty()) return null
    if (oldNorm.isEmpty()) {
        return CompactPatchPreview.Added(truncatePatchExcerpt(newNorm, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
    }
    if (newNorm.isEmpty()) {
        return CompactPatchPreview.Removed(truncatePatchExcerpt(oldNorm, PATCH_TEXT_SINGLE_SIDE_MAX_CHARS))
    }
    if (oldNorm == newNorm) return null

    if (oldNorm.length <= maxChars && newNorm.length <= maxChars) {
        return CompactPatchPreview.Replaced(oldNorm, newNorm)
    }

    var commonPrefix = 0
    val minLen = minOf(oldNorm.length, newNorm.length)
    while (commonPrefix < minLen && oldNorm[commonPrefix] == newNorm[commonPrefix]) {
        commonPrefix++
    }
    commonPrefix = oldNorm.safeTextBoundary(commonPrefix)

    var commonSuffix = 0
    val maxSuffix = minLen - commonPrefix
    while (
        commonSuffix < maxSuffix &&
        oldNorm[oldNorm.length - 1 - commonSuffix] == newNorm[newNorm.length - 1 - commonSuffix]
    ) {
        commonSuffix++
    }
    if (commonSuffix > 0) {
        val safeStart = oldNorm.safeTextBoundary(oldNorm.length - commonSuffix, forward = true)
        commonSuffix = (oldNorm.length - safeStart).coerceAtLeast(0)
    }

    val leadStart = oldNorm.safeTextBoundary((commonPrefix - contextChars).coerceAtLeast(0))
    val hasLeading = leadStart > 0

    fun sliceFocused(source: String): String {
        val diffEnd = (source.length - commonSuffix).coerceAtLeast(leadStart)
        val trailEnd = source.safeTextBoundary(
            (diffEnd + contextChars).coerceAtMost(source.length),
            forward = true,
        )
        val hasTrailing = trailEnd < source.length
        val prefixEllipsis = if (hasLeading) "…" else ""
        val suffixEllipsis = if (hasTrailing) "…" else ""
        val coreBudget = (maxChars - prefixEllipsis.length).coerceAtLeast(6)
        val rawSlice = source.substring(leadStart, trailEnd)
        return if (rawSlice.length + suffixEllipsis.length <= coreBudget) {
            prefixEllipsis + rawSlice + suffixEllipsis
        } else {
            val cut = rawSlice.safeTextBoundary((coreBudget - 1).coerceAtLeast(1))
            prefixEllipsis + rawSlice.substring(0, cut) + "…"
        }
    }

    val from = sliceFocused(oldNorm)
    val to = sliceFocused(newNorm)
    return if (from == to) null else CompactPatchPreview.Replaced(from, to)
}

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
