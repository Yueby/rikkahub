package me.rerere.ai.provider

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.util.json

/** Aggregate measurements of the final tool declaration arrays, separate from message tokens. */
data class ToolDeclarationMetrics(
    val count: Int,
    val utf8Bytes: Int,
    val estimatedTokens: Int,
    val duplicateDescriptionCount: Int,
)

internal fun TextGenerationParams.reportToolDeclarations(body: JsonObject, includeAdditionalTools: Boolean = false) {
    val report = onToolDeclarations ?: return
    val toolArrays = buildList {
        body["tools"]?.let { add(it as? JsonArray ?: return) }
        if (includeAdditionalTools) {
            val input = body["input"] as? JsonArray ?: return@buildList
            for (item in input) {
                if (item is JsonObject && item["type"] == JsonPrimitive("additional_tools")) {
                    add(item["tools"] as? JsonArray ?: return)
                }
            }
        }
    }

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

    for (tools in toolArrays) {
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
    }
    val bytes = toolArrays.sumOf { json.encodeToString(it).encodeToByteArray().size }
    // Rough JSON estimate of four UTF-8 bytes per token, rounded up.
    report(ToolDeclarationMetrics(count, bytes, (bytes + 3) / 4, duplicates))
}
