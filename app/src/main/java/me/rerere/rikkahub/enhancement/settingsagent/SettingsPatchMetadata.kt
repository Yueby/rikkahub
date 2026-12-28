package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart

private const val PATCH_METADATA_KEY = "settingsPatch"
private const val MAX_PATCH_METADATA_BYTES = 256 * 1024
private const val REDACTED_SETTING = "__REDACTED__"

internal data class PatchTextChange(val before: String?, val after: String?) {
    companion object {
        // Both sides absent is reserved for a verified no-op. Never persist two copies of identical text.
        val Unchanged = PatchTextChange(null, null)
    }
}

internal fun SettingsPatchResult.patchDisplayMetadata(): JsonObject? = displayMetadata

internal fun UIMessagePart.Tool.patchTextChange(index: Int, diff: SettingDiffItem): PatchTextChange? {
    if (toolName != SettingsAgentToolNames.SETTINGS_PATCH || index < 0 || !isSettingsPatchTextPath(diff.path)) return null
    val outputText = output.firstNotNullOfOrNull { it as? UIMessagePart.Text } ?: return null
    val records = outputText.metadata?.get(PATCH_METADATA_KEY) as? JsonObject ?: return null
    val record = records[index.toString()] as? JsonObject ?: return null
    if (record["op"] != JsonPrimitive(diff.op) || record["path"] != JsonPrimitive(diff.path)) return null
    if (diff.op == "replace" && record["unchanged"] == JsonPrimitive(true)) return PatchTextChange.Unchanged
    val before = record["before"] ?: return null
    val after = record["after"] ?: return null
    return decodePatchTextChange(diff.op, before.takeUnless { it == JsonNull }, after.takeUnless { it == JsonNull })
}

internal fun safePatchTextChange(op: String, before: JsonElement?, after: JsonElement?): PatchTextChange? {
    val decoded = decodePatchTextChange(op, before, after) ?: return null
    val old = decoded.before?.let(::redactFreeTextSecrets)
    val new = decoded.after?.let(::redactFreeTextSecrets)
    return PatchTextChange(old, new).takeIf { old != new }
}

private fun decodePatchTextChange(op: String, before: JsonElement?, after: JsonElement?): PatchTextChange? {
    if (before == after) return null
    val validSides = when (op) {
        "replace" -> before != null && after != null
        "add" -> after != null
        "remove" -> before != null
        else -> false
    }
    if (!validSides) return null

    fun JsonElement.safeText(): String? = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?.takeIf { it.length <= MAX_PATCH_METADATA_BYTES && REDACTED_SETTING !in it }

    val old = before?.let { it.safeText() ?: return null }
    val new = after?.let { it.safeText() ?: return null }
    return PatchTextChange(old, new)
}

internal fun buildSettingsPatchMetadata(
    diffs: List<SettingDiffItem>,
    textChange: (Int, SettingDiffItem) -> PatchTextChange?,
): JsonObject? {
    val envelope = buildJsonObject { put(PATCH_METADATA_KEY, JsonObject(emptyMap())) }
    var remainingBytes = MAX_PATCH_METADATA_BYTES - envelope.toString().length
    var separatorBytes = 0
    val records = buildJsonObject {
        diffs.forEachIndexed { index, diff ->
            val change = textChange(index, diff) ?: return@forEachIndexed
            val key = index.toString()
            val record = buildJsonObject {
                put("op", diff.op)
                put("path", diff.path)
                if (change == PatchTextChange.Unchanged) {
                    put("unchanged", true)
                } else {
                    put("before", change.before?.let(::JsonPrimitive) ?: JsonNull)
                    put("after", change.after?.let(::JsonPrimitive) ?: JsonNull)
                }
            }
            // Account for the quoted ordinal, colon and optional comma in the serialized metadata.
            val bytes = key.length + 3 + separatorBytes + record.toString().encodeToByteArray().size
            if (bytes <= remainingBytes) {
                put(key, record)
                remainingBytes -= bytes
                separatorBytes = 1
            }
        }
    }
    return records.takeIf { it.isNotEmpty() }?.let { buildJsonObject { put(PATCH_METADATA_KEY, it) } }
}
