package me.rerere.rikkahub.enhancement.context

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart

const val MAX_INLINE_TOOL_OUTPUT_CHARS = 20_000
const val MAX_TOOL_LINE_CHARS = 2_000

fun truncateToolText(
    text: String,
    maxChars: Int = MAX_INLINE_TOOL_OUTPUT_CHARS,
    maxLineChars: Int = MAX_TOOL_LINE_CHARS,
): String {
    require(maxChars > 0 && maxLineChars > 0)
    if (text.isStructuredJson()) return text
    return truncateHeadTail(truncateLines(text, maxLineChars), maxChars, "\n\n")
}

private fun truncateLines(text: String, maxLineChars: Int): String =
    text.splitToSequence('\n').joinToString("\n") {
        truncateHeadTail(it, maxLineChars, "")
    }

private fun String.isStructuredJson(): Boolean {
    val first = firstOrNull { !it.isWhitespace() }
    if (first != '{' && first != '[') return false
    val value = runCatching { Json.parseToJsonElement(this) }.getOrNull()
    return value is JsonObject || value is JsonArray
}

internal fun truncateHeadTail(text: String, maxChars: Int, separator: String = "\n\n"): String {
    if (text.length <= maxChars) return text
    // Reserve space for the marker using the largest possible omitted count.
    fun marker(omitted: Int) = "$separator[... 已截断 $omitted 字符 ...]$separator"
    val keep = (maxChars - marker(text.length).length).coerceAtLeast(0)
    return text.take(keep / 2) + marker(text.length - keep).take(maxChars) + text.takeLast(keep - keep / 2)
}

internal fun Tool.mapExecutionOutput(transform: (List<UIMessagePart>) -> List<UIMessagePart>): Tool = copy(
    execute = { input -> transform(execute(input)) },
    executeAuto = executeAuto?.let { automatic -> { input -> transform(automatic(input)) } },
    executeReviewed = executeReviewed?.let { reviewed ->
        { input, allowed -> transform(reviewed(input, allowed)) }
    },
)

fun wrapToolWithInlineTruncation(tool: Tool, exemptNames: Set<String> = setOf("search_web")): Tool {
    if (tool.name in exemptNames) return tool
    return tool.mapExecutionOutput { parts ->
        val boundedText = buildMap {
            parts.forEachIndexed { index, part ->
                if (part is UIMessagePart.Text && !part.text.isStructuredJson()) {
                    put(index, part.copy(text = truncateLines(part.text, MAX_TOOL_LINE_CHARS)))
                }
            }
        }
        val joined = boundedText.values.joinToString("\n") { it.text }
        if (joined.length <= MAX_INLINE_TOOL_OUTPUT_CHARS) {
            parts.mapIndexed { index, part -> boundedText[index] ?: part }
        } else {
            val first = boundedText.entries.first()
            parts.mapIndexedNotNull { index, part ->
                when {
                    index == first.key -> first.value.copy(
                        text = truncateHeadTail(joined, MAX_INLINE_TOOL_OUTPUT_CHARS)
                    )
                    index in boundedText -> null
                    else -> part
                }
            }
        }
    }
}
