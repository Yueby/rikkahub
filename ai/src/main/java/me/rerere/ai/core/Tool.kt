package me.rerere.ai.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart

@Serializable
data class Tool(
    val name: String,
    val description: String,
    val parameters: () -> InputSchema? = { null },
    val systemPrompt: (model: Model, messages: List<UIMessage>) -> String = { _, _ -> "" },
    val needsApproval: (JsonElement) -> Boolean = { false },
    /** 仅独立、无副作用且可并发调用的读取工具可开启；本地调度信息不发给模型。 */
    @Transient val parallelRead: Boolean = false,
    /** Local version of the definition that a pending call asks the user to approve. */
    @Transient val approvalRevision: String? = null,
    /** Optional stricter implementation for calls without explicit user approval. */
    @Transient val executeAuto: (suspend (JsonElement) -> List<UIMessagePart>)? = null,
    /** 审批其实是等用户作答（比如提问），只能由用户本人处理，不交给自动审核 */
    @Transient val requiresUserInput: Boolean = false,
    /** 仅本地策略明确允许时才可送审或执行自动放行的调用，每次都检查当前权限。 */
    @Transient val canReview: (JsonElement) -> Boolean = { false },
    /** 自动审核专用执行器。副作用发生前复核权限，失效时抛出 [ToolApprovalRequiredException]。 */
    @Transient val executeReviewed: (suspend (JsonElement, () -> Boolean) -> List<UIMessagePart>)? = null,
    val execute: suspend (JsonElement) -> List<UIMessagePart>
)

class ToolApprovalRequiredException : Exception()

@Serializable
sealed class InputSchema {
    @Serializable
    @SerialName("object")
    data class Obj(
        val properties: JsonObject,
        val required: List<String>? = null,
    ) : InputSchema()
}
