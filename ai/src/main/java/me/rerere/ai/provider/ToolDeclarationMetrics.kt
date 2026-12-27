package me.rerere.ai.provider

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.util.json

/** Aggregate measurements of the final tools array, separate from message tokens. */
data class ToolDeclarationMetrics(
    val count: Int,
    val utf8Bytes: Int,
    val estimatedTokens: Int,
    val duplicateDescriptionCount: Int,
)

internal fun TextGenerationParams.reportToolDeclarations(body: JsonObject) {
    val report = onToolDeclarations ?: return
    val tools = body["tools"]
    if (tools == null) {
        report(ToolDeclarationMetrics(0, 0, 0, 0))
        return
    }
    if (tools !is JsonArray) return

    var count = 0
    var duplicates = 0
    val descriptions = hashSetOf<String>()
    fun record(declaration: JsonObject) {
        count++
        val description = declaration["description"] as? JsonPrimitive ?: return
        if (description.isString && description.content.isNotBlank() && !descriptions.add(description.content)) {
            duplicates++
        }
    }

    for (tool in tools) {
        if (tool !is JsonObject) return
        val nested = tool["functionDeclarations"] ?: tool["function_declarations"]
        when {
            nested is JsonArray -> for (function in nested) record(function as? JsonObject ?: return)
            nested != null -> return
            "function" in tool -> record(tool["function"] as? JsonObject ?: return)
            else -> record(tool)
        }
    }
    val bytes = json.encodeToString(tools).encodeToByteArray().size
    // Rough JSON estimate of four UTF-8 bytes per token, rounded up.
    report(ToolDeclarationMetrics(count, bytes, (bytes + 3) / 4, duplicates))
}
