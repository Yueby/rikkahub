package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.json.*
import java.security.MessageDigest

internal fun textRevision(target: String, text: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(target.encodeToByteArray())
    digest.update(0.toByte())
    return digest.digest(text.encodeToByteArray()).toHexString()
}

internal fun String.containsRedactionMarker(): Boolean = "__REDACTED__" in this || "[REDACTED]" in this

internal fun String.isEditableText(visible: String = redactFreeTextSecrets(this)): Boolean =
    !containsRedactionMarker() && visible == this

internal fun requireUnmaskedReplacement(original: String, replacement: String) {
    require(original == replacement || !replacement.containsRedactionMarker()) {
        "Cannot overwrite existing text with a redacted preview. Keep the original and edit sensitive text manually."
    }
}

internal data class TextChange(
    val offset: Int,
    val old: String,
    val new: String,
    val editIndex: Int,
    val matchOffset: Int = offset,
)

// 按 UTF-16 计数的窗口不能从代理对中间截断，否则撤销锚点无法按原文匹配。
internal fun String.safeTextBoundary(index: Int, forward: Boolean = false): Int {
    if (index !in 1 until length || !this[index].isLowSurrogate() || !this[index - 1].isHighSurrogate()) return index
    return if (forward) index + 1 else index - 1
}

internal fun String.editBoundary(index: Int, forward: Boolean = false): Int {
    if (index in 1 until length && this[index - 1] == '\r' && this[index] == '\n') {
        return if (forward) index + 1 else index - 1
    }
    return safeTextBoundary(index, forward)
}

internal fun String.nextAgentTextMatch(query: String, offset: Int, ignoreCase: Boolean = false): Int {
    var start = indexOf(query, offset, ignoreCase)
    while (start >= 0) {
        val end = start + query.length
        if (editBoundary(start) == start && editBoundary(end) == end) return start
        start = indexOf(query, start + 1, ignoreCase)
    }
    return -1
}

internal fun JsonElement?.agentMatchOffset(): Int? = (this as? JsonPrimitive)
    ?.takeUnless { it.isString }
    ?.content
    ?.toIntOrNull()
    ?.takeIf { it >= 0 }

internal enum class AgentTextEditErrorCode {
    NO_MATCH, AMBIGUOUS_MATCH, OFFSET_MISMATCH, INVALID_MATCH_OFFSET, STALE_REVISION,
}

internal class AgentTextEditFailure(
    code: AgentTextEditErrorCode,
    readTool: String,
    index: Int? = null,
    source: String = "",
    candidates: List<Int> = emptyList(),
    newlineOnly: Boolean = false,
) : IllegalArgumentException(when (code) {
    AgentTextEditErrorCode.NO_MATCH -> "No match for edits[$index]."
    AgentTextEditErrorCode.AMBIGUOUS_MATCH -> "Ambiguous edits[$index]."
    AgentTextEditErrorCode.OFFSET_MISMATCH -> "No exact match at matchOffset for edits[$index]."
    AgentTextEditErrorCode.INVALID_MATCH_OFFSET -> "Expected a non-negative integer matchOffset in edits[$index]."
    AgentTextEditErrorCode.STALE_REVISION -> "Text changed. Read it again with $readTool and retry."
}) {
    val result = buildJsonObject {
        put("error", message!!)
        put("errorCode", code.name)
        if (index != null) put("editIndex", index)
        putJsonArray("candidates") {
            for (offset in candidates.take(MAX_MATCH_CANDIDATES)) {
                val start = source.editBoundary((offset - 48).coerceAtLeast(0))
                val end = source.editBoundary(offset + minOf(96, source.length - offset), forward = true)
                val context = source.substring(start, end)
                add(buildJsonObject {
                    put("matchOffset", offset)
                    put("matchKind", if (newlineOnly) "newline" else "exact")
                    if (context.isEditableText()) {
                        put("contextOffset", start)
                        put("context", context)
                    }
                })
            }
        }
        if (candidates.size > MAX_MATCH_CANDIDATES) put("hasMoreCandidates", true)
        put("retry", "Re-read the same target with $readTool and a short unchanged literal query. " +
            "Use the latest revision, copy exact oldText from the intended occurrence, and use its absolute " +
            "UTF-16 matchOffset. Query hits[].matchOffsets point to the query start, so search for oldText " +
            "or determine its start from the returned context offset. Newline candidates require copying the original line endings.")
    }
}

private const val MAX_MATCH_CANDIDATES = 4

private fun String.agentTextMatches(query: String, limit: Int, normalized: Boolean = false): List<Int> = buildList {
    var cursor = 0
    while (size < limit) {
        val match = if (normalized) indexOf(query, cursor) else nextAgentTextMatch(query, cursor)
        if (match < 0) break
        add(match)
        cursor = match + 1
    }
}

private class NewlineText(source: String) {
    val text = source.replace("\r\n", "\n")
    // Locations of collapsed CRLFs in the normalized text, for mapping both match boundaries back.
    private val collapsed = IntArray(source.length - text.length).also { offsets ->
        var cursor = 0
        for (index in offsets.indices) {
            val match = source.indexOf("\r\n", cursor)
            offsets[index] = match - index
            cursor = match + 2
        }
    }

    fun originalOffset(offset: Int): Int {
        val index = collapsed.binarySearch(offset)
        return offset + if (index >= 0) index else -index - 1
    }
}

private fun String.withLineEndingsFrom(original: String): String {
    val normalized = replace("\r\n", "\n")
    if ('\n' !in normalized) return normalized
    return buildString(normalized.length) {
        var cursor = 0
        var originalCursor = 0
        var crlf = false
        while (true) {
            val end = normalized.indexOf('\n', cursor)
            if (end < 0) break
            val originalEnd = original.indexOf('\n', originalCursor)
            if (originalEnd >= 0) {
                crlf = originalEnd > 0 && original[originalEnd - 1] == '\r'
                originalCursor = originalEnd + 1
            } else {
                originalCursor = original.length
            }
            append(normalized, cursor, end)
            append(if (crlf) "\r\n" else "\n")
            cursor = end + 1
        }
        append(normalized, cursor, normalized.length)
    }
}

internal data class AgentTextEdit(val text: String, val changes: List<TextChange>) {
    // Offsets refer to the edited text. Deletions need a non-empty anchor; merge any touching ranges.
    private fun inverse(): JsonArray? {
        if (text.isEmpty()) return null
        val ranges = mutableListOf<Pair<Int, Int>>()
        for (change in changes) {
            var start = change.offset
            var end = start + change.new.length
            if (start == end) {
                if (end < text.length) end++ else start--
            }
            start = text.editBoundary(start)
            end = text.editBoundary(end, forward = true)
            while (ranges.isNotEmpty() && ranges.last().second >= start) {
                val previous = ranges.removeAt(ranges.lastIndex)
                start = minOf(previous.first, start)
                end = maxOf(previous.second, end)
            }
            ranges.add(start to end)
        }
        var remaining = MAX_EDIT_CHARS
        val edits = mutableListOf<JsonObject>()
        for ((start, end) in ranges) {
            val anchor = text.substring(start, end)
            val original = buildString {
                var cursor = start
                for (change in changes) {
                    if (change.offset !in start..end) continue
                    append(text, cursor, change.offset)
                    append(change.old)
                    cursor = change.offset + change.new.length
                }
                append(text, cursor, end)
            }
            remaining -= anchor.length + original.length
            if (remaining < 0) return null
            edits.add(buildJsonObject {
                put("matchOffset", start)
                put("oldText", anchor)
                put("newText", original)
            })
        }
        return JsonArray(edits)
    }

    fun result(tool: String, revision: String, target: JsonObject): JsonObject {
        val summary = buildJsonObject {
            target.forEach { (key, value) -> put(key, value) }
            put("revision", revision)
            put("length", text.length)
            put("editCount", changes.size)
            putJsonArray("excerpts") {
                for (change in changes.take(4)) add(buildJsonObject {
                    put("offset", change.offset)
                    val start = text.safeTextBoundary((change.offset - 40).coerceAtLeast(0))
                    val end = text.safeTextBoundary(minOf(text.length, change.offset + 100), forward = true)
                    put("text", text.substring(start, end))
                })
            }
        }
        val inverse = inverse()
        if (inverse != null) {
            val result = JsonObject(summary + mapOf(
                "inverseEdits" to inverse,
                "undo" to JsonPrimitive("Call $tool with the same target and grants, this revision and inverseEdits as edits."),
            ))
            if (boundedSettingsResult(result) === result) return result
        }
        return JsonObject(summary + ("undo" to JsonPrimitive(
            "No bounded inverse. Re-read the target before a manual reversal. Do not roll back all settings."
        )))
    }
}

internal fun applyAgentTextEdits(source: String, edits: JsonElement?, readTool: String): AgentTextEdit {
    require(edits is JsonArray && edits.size in 1..MAX_EXTENSION_EDITS) { "Provide 1..$MAX_EXTENSION_EDITS edits" }
    require(source.isEditableText()) { "Cannot edit text containing credentials or redaction markers" }
    val normalizedSource by lazy { NewlineText(source) }
    var remaining = MAX_EDIT_CHARS
    var remainingActual = MAX_EDIT_CHARS
    val replacements = edits.mapIndexed { index, edit ->
        require(edit is JsonObject && edit.keys.all { it == "oldText" || it == "newText" || it == "matchOffset" }) {
            "Expected oldText, newText and optional matchOffset in edits[$index]"
        }
        val old = edit.requireText("oldText")
        val new = edit.requireText("newText")
        require(old.isNotEmpty()) { "Empty oldText in edits[$index]" }
        require(old.length <= remaining && new.length <= remaining - old.length) { "Edits are too large" }
        val encoder = Charsets.UTF_8.newEncoder()
        require(encoder.canEncode(old) && encoder.canEncode(new)) { "Invalid Unicode in edits[$index]" }
        remaining -= old.length + new.length
        val offset = if ("matchOffset" in edit) {
            edit["matchOffset"].agentMatchOffset()
                ?: throw AgentTextEditFailure(AgentTextEditErrorCode.INVALID_MATCH_OFFSET, readTool, index)
        } else null
        val replacement = if (offset != null && offset <= source.length - old.length &&
            source.editBoundary(offset) == offset && source.editBoundary(offset + old.length) == offset + old.length &&
            source.startsWith(old, offset)
        ) {
            TextChange(offset, old, new, index)
        } else {
            val exact = source.agentTextMatches(old, MAX_MATCH_CANDIDATES + 1)
            val normalizedOld = if (exact.isEmpty()) old.replace("\r\n", "\n") else old
            val newlineMatches = if (exact.isEmpty() && '\n' in normalizedOld) {
                normalizedSource.text.agentTextMatches(normalizedOld, MAX_MATCH_CANDIDATES + 1, normalized = true)
            } else emptyList()
            val candidates = exact.ifEmpty { newlineMatches.map { normalizedSource.originalOffset(it) } }
            val code = when {
                offset != null -> AgentTextEditErrorCode.OFFSET_MISMATCH
                candidates.isEmpty() -> AgentTextEditErrorCode.NO_MATCH
                candidates.size > 1 -> AgentTextEditErrorCode.AMBIGUOUS_MATCH
                else -> null
            }
            if (code != null) throw AgentTextEditFailure(code, readTool, index, source, candidates, newlineMatches.isNotEmpty())
            val start = candidates.single()
            if (newlineMatches.isEmpty()) {
                TextChange(start, old, new, index)
            } else {
                val end = normalizedSource.originalOffset(newlineMatches.single() + normalizedOld.length)
                val actualOld = source.substring(start, end)
                TextChange(start, actualOld, new.withLineEndingsFrom(actualOld), index)
            }
        }
        require(replacement.old.length <= remainingActual && replacement.new.length <= remainingActual - replacement.old.length) {
            "Edits are too large"
        }
        remainingActual -= replacement.old.length + replacement.new.length
        replacement
    }.sortedBy { it.offset }
    val changes = mutableListOf<TextChange>()
    val text = buildString {
        var cursor = 0
        for (replacement in replacements) {
            require(cursor <= replacement.offset) { "Edits must not overlap. Combine them into one replacement." }
            append(source, cursor, replacement.offset)
            changes.add(replacement.copy(offset = length))
            append(replacement.new)
            cursor = replacement.offset + replacement.old.length
        }
        append(source, cursor, source.length)
    }
    require(text.isEditableText()) { "Cannot insert credentials or redaction markers" }
    return AgentTextEdit(text, changes)
}
