package me.rerere.rikkahub.web.routes

import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode

internal sealed interface ConversationDiff {
    data class PartDelta(
        val nodeId: String,
        val nodeIndex: Int,
        val messageId: String,
        val partIndex: Int,
        val partType: String,
        val delta: String,
    ) : ConversationDiff

    data class NodeUpdate(
        val nodeIndex: Int,
        val node: MessageNode,
    ) : ConversationDiff

    data object Snapshot : ConversationDiff
}

internal fun Conversation.diffTo(current: Conversation): ConversationDiff {
    if (id != current.id || assistantId != current.assistantId || createAt != current.createAt) {
        return ConversationDiff.Snapshot
    }

    if (
        title != current.title ||
        chatSuggestions != current.chatSuggestions ||
        isPinned != current.isPinned ||
        customSystemPrompt != current.customSystemPrompt ||
        modeInjectionIds != current.modeInjectionIds ||
        lorebookIds != current.lorebookIds ||
        config != current.config ||
        workspaceCwd != current.workspaceCwd ||
        folderId != current.folderId
    ) {
        return ConversationDiff.Snapshot
    }

    if (messageNodes.size > current.messageNodes.size) {
        return ConversationDiff.Snapshot
    }

    if (current.messageNodes.size - messageNodes.size > 1) {
        return ConversationDiff.Snapshot
    }

    var changedIndex = -1
    for (index in current.messageNodes.indices) {
        val previousNode = messageNodes.getOrNull(index)
        val currentNode = current.messageNodes[index]
        if (previousNode === currentNode) continue

        if (changedIndex != -1) {
            return ConversationDiff.Snapshot
        }
        changedIndex = index
    }

    if (changedIndex == -1) {
        return ConversationDiff.Snapshot
    }

    val previousNode = messageNodes.getOrNull(changedIndex)
    val currentNode = current.messageNodes[changedIndex]
    if (previousNode == null) {
        return ConversationDiff.NodeUpdate(nodeIndex = changedIndex, node = currentNode)
    }

    return extractPartDeltaOrNull(changedIndex, previousNode, currentNode)
        ?: ConversationDiff.NodeUpdate(nodeIndex = changedIndex, node = currentNode)
}

private fun extractPartDeltaOrNull(
    nodeIndex: Int,
    previousNode: MessageNode,
    currentNode: MessageNode,
): ConversationDiff.PartDelta? {
    if (
        previousNode.id != currentNode.id ||
        previousNode.selectIndex != currentNode.selectIndex ||
        previousNode.messages.size != currentNode.messages.size
    ) {
        return null
    }

    var changedMessageIndex = -1
    for (index in currentNode.messages.indices) {
        if (previousNode.messages[index] === currentNode.messages[index]) continue
        if (changedMessageIndex != -1) return null
        changedMessageIndex = index
    }

    if (changedMessageIndex == -1) return null

    val previousMessage = previousNode.messages[changedMessageIndex]
    val currentMessage = currentNode.messages[changedMessageIndex]
    if (!hasSameMessageMetadata(previousMessage, currentMessage)) {
        return null
    }

    if (previousMessage.parts.size != currentMessage.parts.size) {
        return null
    }

    var changedPartIndex = -1
    for (index in currentMessage.parts.indices) {
        if (previousMessage.parts[index] === currentMessage.parts[index]) continue
        if (changedPartIndex != -1) return null
        changedPartIndex = index
    }

    if (changedPartIndex == -1) return null

    val previousPart = previousMessage.parts[changedPartIndex]
    val currentPart = currentMessage.parts[changedPartIndex]

    return when {
        previousPart is UIMessagePart.Text && currentPart is UIMessagePart.Text -> {
            if (
                previousPart.metadata == currentPart.metadata &&
                currentPart.text.length > previousPart.text.length &&
                currentPart.text.startsWith(previousPart.text)
            ) {
                ConversationDiff.PartDelta(
                    nodeId = currentNode.id.toString(),
                    nodeIndex = nodeIndex,
                    messageId = currentMessage.id.toString(),
                    partIndex = changedPartIndex,
                    partType = "text",
                    delta = currentPart.text.substring(previousPart.text.length),
                )
            } else {
                null
            }
        }

        previousPart is UIMessagePart.Reasoning && currentPart is UIMessagePart.Reasoning -> {
            if (
                previousPart.metadata == currentPart.metadata &&
                previousPart.createdAt == currentPart.createdAt &&
                previousPart.finishedAt == currentPart.finishedAt &&
                previousPart.reasoningType == currentPart.reasoningType &&
                currentPart.reasoning.length > previousPart.reasoning.length &&
                currentPart.reasoning.startsWith(previousPart.reasoning)
            ) {
                ConversationDiff.PartDelta(
                    nodeId = currentNode.id.toString(),
                    nodeIndex = nodeIndex,
                    messageId = currentMessage.id.toString(),
                    partIndex = changedPartIndex,
                    partType = "reasoning",
                    delta = currentPart.reasoning.substring(previousPart.reasoning.length),
                )
            } else {
                null
            }
        }

        else -> null
    }
}

private fun hasSameMessageMetadata(previous: UIMessage, current: UIMessage): Boolean {
    return previous.id == current.id &&
        previous.role == current.role &&
        previous.annotations == current.annotations &&
        previous.createdAt == current.createdAt &&
        previous.finishedAt == current.finishedAt &&
        previous.modelId == current.modelId &&
        previous.modelSnapshot == current.modelSnapshot &&
        previous.usage == current.usage &&
        previous.generationTimeMs == current.generationTimeMs &&
        previous.lastUsage == current.lastUsage &&
        previous.stepCount == current.stepCount &&
        previous.translation == current.translation &&
        previous.isContextCheckpoint == current.isContextCheckpoint
}
