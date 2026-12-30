package me.rerere.rikkahub.ui.floating

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextInJson
import me.rerere.rikkahub.enhancement.settingsagent.redactToolArguments
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import kotlin.uuid.Uuid

internal const val FLOATING_MAX_PREVIEW_CHARS = 8_000

/**
 * 以消息 ID 与工具对象引用标识一次待批请求：
 * - 同一待批项在状态刷新时保持展开和防连点状态不丢失；
 * - 不同调用（哪怕复用了 toolCallId 或入参相同）不会继承旧请求的展开或提交状态。
 */
internal class PendingRequestKey(
    val messageId: Uuid,
    val tool: UIMessagePart.Tool,
) {
    override fun equals(other: Any?): Boolean =
        other is PendingRequestKey && messageId == other.messageId && tool === other.tool

    override fun hashCode(): Int =
        31 * messageId.hashCode() + System.identityHashCode(tool)
}

internal fun PendingToolApproval.requestKey(): PendingRequestKey =
    PendingRequestKey(messageId = messageId, tool = tool)

internal sealed interface ParsedFloatingToolInput {
    data object Empty : ParsedFloatingToolInput
    data class ValidObject(val value: JsonObject) : ParsedFloatingToolInput
    data class ValidOther(val value: JsonElement) : ParsedFloatingToolInput
    data object Malformed : ParsedFloatingToolInput

    val asJsonElement: JsonElement
        get() = when (this) {
            Empty, Malformed -> JsonObject(emptyMap())
            is ValidObject -> value
            is ValidOther -> value
        }

    val asJsonObjectOrNull: JsonObject?
        get() = (this as? ValidObject)?.value

    val isMalformed: Boolean
        get() = this is Malformed || this is ValidOther
}

internal fun parseFloatingToolArguments(rawInput: String): ParsedFloatingToolInput {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return ParsedFloatingToolInput.Empty
    val parsed = runCatching { JsonInstant.parseToJsonElement(trimmed) }.getOrNull()
        ?: return ParsedFloatingToolInput.Malformed
    return when (parsed) {
        is JsonObject -> ParsedFloatingToolInput.ValidObject(parsed)
        else -> ParsedFloatingToolInput.ValidOther(parsed)
    }
}

internal data class BoundedRedactedText(
    val text: String,
    val truncated: Boolean,
    val totalChars: Int,
)

internal fun truncateFloatingPreviewText(
    text: String,
    maxChars: Int = FLOATING_MAX_PREVIEW_CHARS,
): BoundedRedactedText {
    if (text.length <= maxChars) {
        return BoundedRedactedText(text = text, truncated = false, totalChars = text.length)
    }
    var cut = maxChars.coerceAtLeast(1)
    if (cut < text.length && text[cut - 1].isHighSurrogate() && text[cut].isLowSurrogate()) {
        cut = (cut - 1).coerceAtLeast(1)
    }
    return BoundedRedactedText(
        text = text.substring(0, cut),
        truncated = true,
        totalChars = text.length,
    )
}

/** 悬浮窗统一使用“结构化脱敏 + 自由文本凭据脱敏”，避免任何敏感输入直接暴露在桌面浮层上。 */
internal fun redactFloatingToolArguments(
    toolName: String,
    arguments: JsonElement,
): JsonElement = redactFreeTextInJson(redactToolArguments(toolName, arguments))

internal fun formatFloatingRedactedJson(
    toolName: String,
    arguments: JsonElement,
    maxChars: Int = FLOATING_MAX_PREVIEW_CHARS,
): BoundedRedactedText {
    val safe = redactFloatingToolArguments(toolName, arguments)
    val pretty = JsonInstantPretty.encodeToString(safe)
    return truncateFloatingPreviewText(pretty, maxChars = maxChars)
}
