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

internal data class TextChange(val offset: Int, val old: String, val new: String)

// 按 UTF-16 计数的窗口不能从代理对中间截断，否则撤销锚点无法按原文匹配。
internal fun String.safeTextBoundary(index: Int, forward: Boolean = false): Int {
    if (index !in 1 until length || !this[index].isLowSurrogate() || !this[index - 1].isHighSurrogate()) return index
    return if (forward) index + 1 else index - 1
}

internal data class AgentTextEdit(val text: String, val changes: List<TextChange>) {
    // Offsets refer to the edited text. Grow ambiguous anchors together so reverse edits never overlap.
    private fun inverse(): JsonArray? {
        if (text.isEmpty()) return null
        var ranges = changes.map { it.offset to (it.offset + it.new.length) }
        var padding = 1
        while (padding <= MAX_EDIT_CHARS) {
            if (ranges.sumOf { (start, end) -> end - start } > MAX_EDIT_CHARS) return null
            var unique = true
            val expanded = mutableListOf<Pair<Int, Int>>()
            for ((start, end) in ranges) {
                val anchor = text.substring(start, end)
                val ambiguous = anchor.isEmpty() || text.indexOf(anchor) != start || text.indexOf(anchor, start + 1) >= 0
                var left = if (ambiguous) text.safeTextBoundary((start - padding).coerceAtLeast(0)) else start
                var right = if (ambiguous) text.safeTextBoundary((end + padding).coerceAtMost(text.length), forward = true) else end
                if (ambiguous) unique = false
                while (expanded.isNotEmpty() && expanded.last().second >= left) {
                    val previous = expanded.removeAt(expanded.lastIndex)
                    left = minOf(previous.first, left)
                    right = maxOf(previous.second, right)
                    unique = false
                }
                expanded.add(left to right)
            }
            ranges = expanded
            if (unique) break
            padding *= 2
        }
        if (padding > MAX_EDIT_CHARS) return null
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
            "No bounded unique inverse. Re-read the target before a manual reversal. Do not roll back all settings."
        )))
    }
}

internal fun applyAgentTextEdits(source: String, edits: JsonElement?, readTool: String): AgentTextEdit {
    require(edits is JsonArray && edits.size in 1..MAX_EXTENSION_EDITS) { "Provide 1..$MAX_EXTENSION_EDITS edits" }
    require(source.isEditableText()) { "Cannot edit text containing credentials or redaction markers" }
    var remaining = MAX_EDIT_CHARS
    val replacements = edits.mapIndexed { index, edit ->
        require(edit is JsonObject && edit.keys == setOf("oldText", "newText")) { "Expected oldText and newText in edits[$index]" }
        val old = edit.requireText("oldText")
        val new = edit.requireText("newText")
        require(old.isNotEmpty()) { "Empty oldText in edits[$index]" }
        require(old.length <= remaining && new.length <= remaining - old.length) { "Edits are too large" }
        val encoder = Charsets.UTF_8.newEncoder()
        require(encoder.canEncode(old) && encoder.canEncode(new)) { "Invalid Unicode in edits[$index]" }
        remaining -= old.length + new.length
        val start = source.indexOf(old)
        require(start >= 0) { "No match for edits[$index]. Use $readTool with query and copy exact text." }
        val next = source.indexOf(old, start + 1)
        require(next < 0) { "Ambiguous edits[$index] at $start and $next. Include surrounding text from $readTool." }
        TextChange(start, old, new)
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
