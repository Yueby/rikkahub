package me.rerere.rikkahub.enhancement.context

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
    val boundedLines = text.splitToSequence('\n').joinToString("\n") {
        truncateHeadTail(it, maxLineChars, "")
    }
    return truncateHeadTail(boundedLines, maxChars, "\n\n")
}

internal fun truncateHeadTail(text: String, maxChars: Int, separator: String = "\n\n"): String {
    if (text.length <= maxChars) return text
    // Reserve space for the marker using the largest possible omitted count.
    fun marker(omitted: Int) = "$separator[... 已截断 $omitted 字符 ...]$separator"
    val keep = (maxChars - marker(text.length).length).coerceAtLeast(0)
    return text.take(keep / 2) + marker(text.length - keep).take(maxChars) + text.takeLast(keep - keep / 2)
}

fun wrapToolWithInlineTruncation(tool: Tool, exemptNames: Set<String> = setOf("search_web")): Tool {
    if (tool.name in exemptNames) return tool
    return tool.copy(execute = { input ->
        val parts = tool.execute(input).map { part ->
            if (part is UIMessagePart.Text) {
                part.copy(text = truncateToolText(part.text, maxChars = Int.MAX_VALUE))
            } else {
                part
            }
        }
        val texts = parts.filterIsInstance<UIMessagePart.Text>()
        val joined = texts.joinToString("\n") { it.text }
        if (joined.length <= MAX_INLINE_TOOL_OUTPUT_CHARS) {
            parts
        } else {
            val first = parts.indexOfFirst { it is UIMessagePart.Text }
            parts.mapIndexedNotNull { index, part ->
                when {
                    index == first -> texts.first().copy(text = truncateHeadTail(joined, MAX_INLINE_TOOL_OUTPUT_CHARS))
                    part is UIMessagePart.Text -> null
                    else -> part
                }
            }
        }
    })
}
