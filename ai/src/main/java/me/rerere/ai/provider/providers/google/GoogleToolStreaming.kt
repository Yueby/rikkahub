package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.common.http.stringOrNull

private val streamingModel = Regex("""(?:^|/)gemini-[34](?:[.-]|$)""")

private fun Model.supportsArgumentStreaming(): Boolean {
    val id = modelId.lowercase()
    return streamingModel.containsMatchIn(id) && !id.contains("gemini-3.1-flash-lite") &&
        !id.contains("-image") && Modality.IMAGE !in outputModalities
}

internal const val GENERATE_STREAM_FIELD = "streamFunctionCallArguments"
internal const val INTERACTIONS_STREAM_FIELD = "stream_function_call_arguments"

internal fun JsonObject.withGenerateContentStreaming(model: Model): JsonObject {
    val tools = this["tools"] as? JsonArray ?: return this
    val hasClientTools = tools.any {
        val declarations = (it as? JsonObject)?.get("functionDeclarations") as? JsonArray
        declarations?.isNotEmpty() == true
    }
    if (!model.supportsArgumentStreaming() || !hasClientTools) return this
    if ("tool_config" in this) return this
    val config = this["toolConfig"]?.let { it as? JsonObject ?: return this } ?: JsonObject(emptyMap())
    if ("function_calling_config" in config) return this
    val calling = config["functionCallingConfig"]?.let { it as? JsonObject ?: return this } ?: JsonObject(emptyMap())
    if (calling.stringOrNull("mode").equals("none", true) ||
        GENERATE_STREAM_FIELD in calling || INTERACTIONS_STREAM_FIELD in calling
    ) {
        return this
    }
    val enabled = JsonObject(calling + (GENERATE_STREAM_FIELD to JsonPrimitive(true)))
    return JsonObject(this + ("toolConfig" to JsonObject(config + ("functionCallingConfig" to enabled))))
}

internal fun JsonObject.withInteractionsStreaming(model: Model): JsonObject {
    val tools = this["tools"] as? JsonArray ?: return this
    if (!model.supportsArgumentStreaming() || tools.isEmpty() ||
        tools.any { (it as? JsonObject)?.stringOrNull("type") != "function" || it.hasFileReference() }
    ) {
        return this
    }
    val config = this["generation_config"]?.let { it as? JsonObject ?: return this } ?: JsonObject(emptyMap())
    if (INTERACTIONS_STREAM_FIELD in config || GENERATE_STREAM_FIELD in config || "generationConfig" in this ||
        config["tool_choice"].isDisabled() || this["tool_choice"].isDisabled() ||
        this["input"]?.hasFileReference() == true
    ) {
        return this
    }
    val enabled = JsonObject(config + (INTERACTIONS_STREAM_FIELD to JsonPrimitive(true)))
    return JsonObject(this + ("generation_config" to enabled))
}

private fun JsonElement?.isDisabled(): Boolean = when (this) {
    is JsonObject -> stringOrNull("type").equals("none", true) || stringOrNull("mode").equals("none", true)
    is JsonPrimitive -> content.equals("none", true)
    else -> false
}

private fun JsonElement.hasFileReference(): Boolean = when (this) {
    is JsonObject -> "file_reference" in this || values.any { it.hasFileReference() }
    is JsonArray -> any { it.hasFileReference() }
    is JsonPrimitive -> content == "file_reference"
}
