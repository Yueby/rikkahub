package me.rerere.rikkahub.data.ai.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

private const val DEFAULT_TEXT_LIMIT = 12_000
private const val MAX_TEXT_LIMIT = 16_000

internal fun JsonObjectBuilder.putTextWindowProperties() {
    put("offset", buildJsonObject {
        put("type", "integer")
        put("minimum", 0)
        put("description", "Zero-based UTF-16 text offset. Continue with nextOffset.")
    })
    put("limit", buildJsonObject {
        put("type", "integer")
        put("minimum", 1)
        put("maximum", MAX_TEXT_LIMIT)
        put("description", "Text length in UTF-16 units (default $DEFAULT_TEXT_LIMIT).")
    })
}

internal data class TextWindow(val offset: Int, val limit: Int) {
    companion object {
        fun from(args: JsonObject): TextWindow {
            fun number(key: String, default: Int): Int {
                val value = args[key] ?: return default
                return (value as? JsonPrimitive)?.intOrNull ?: error("$key must be an integer")
            }
            val offset = number("offset", 0)
            val limit = number("limit", DEFAULT_TEXT_LIMIT)
            require(offset >= 0) { "offset must be non-negative" }
            require(limit in 1..MAX_TEXT_LIMIT) { "limit must be between 1 and $MAX_TEXT_LIMIT" }
            return TextWindow(offset, limit)
        }
    }

    // JSON 转义也占用字符，避免外层截断破坏结构或丢失续读位置。
    fun render(page: (Int) -> JsonObject): String {
        var size = limit
        while (true) {
            val json = page(size).toString()
            if (json.length <= MAX_TOOL_OUTPUT_CHARS) return json
            if (size == 1) return """{"error":"Metadata too large. Request a shorter path or a single URL."}"""
            size = (size / 2).coerceAtLeast(1)
        }
    }
}

internal fun String.textBoundary(index: Int): Int =
    if (index in 1 until length && this[index].isLowSurrogate() && this[index - 1].isHighSurrogate()) {
        index - 1
    } else {
        index
    }

internal fun String.pageEnd(start: Int, limit: Int): Int {
    val end = textBoundary(start + minOf(limit, length - start))
    // 即便 limit 为 1，也要完整返回首个代理对并向前推进。
    return if (end == start && start < length) start + 2 else end
}
