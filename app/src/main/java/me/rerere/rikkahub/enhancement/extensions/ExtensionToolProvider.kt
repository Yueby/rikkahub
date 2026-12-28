package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant

object ExtensionToolProvider {
    suspend fun createTools(context: Context, assistant: Assistant, conversationId: String? = null): List<Tool> {
        if (assistant.enabledExtensionIds.isEmpty()) return emptyList()
        val repository = ExtensionRepository.forContext(context)
        val tools = repository.selected(assistant.enabledExtensionIds, ExtensionCapability.TOOLS).flatMap { ext ->
            ext.manifest.tools.map { spec ->
                Tool(
                    name = "ext__${ext.manifest.id}__${spec.name}",
                    description = spec.description,
                    parameters = { InputSchema.Obj(spec.parameters, spec.required) },
                    needsApproval = { true },
                    approvalRevision = ext.revision,
                    execute = { input ->
                        val result = if (input is JsonObject) {
                            repository.runReviewedTool(ext, spec.name, input, conversationId, assistant.id.toString())
                        } else {
                            """{"error":"Expected an object for extension tool arguments"}"""
                        }
                        listOf(UIMessagePart.Text(result))
                    },
                )
            }
        }
        return tools.groupBy(Tool::name).values.mapNotNull { it.singleOrNull() }
    }
}
