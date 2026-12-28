package me.rerere.rikkahub.data.model

import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.finishPendingTools
import kotlin.time.Clock
import kotlin.uuid.Uuid

/**
 * 删除一条消息：节点里没有别的分支时整个节点一起删掉，否则选中的分支向前收拢。
 * 消息不存在时返回 null。
 */
internal fun Conversation.deleteMessage(messageId: Uuid): Conversation? {
    val targetNodeIndex = messageNodes.indexOfFirst { node -> node.messages.any { it.id == messageId } }
    if (targetNodeIndex == -1) return null

    val updatedNodes = messageNodes.mapIndexedNotNull { index, node ->
        if (index != targetNodeIndex) return@mapIndexedNotNull node
        val nextMessages = node.messages.filterNot { it.id == messageId }
        if (nextMessages.isEmpty()) return@mapIndexedNotNull null
        node.copy(messages = nextMessages, selectIndex = node.selectIndex.coerceAtMost(nextMessages.lastIndex))
    }
    return copy(messageNodes = updatedNodes)
}

/** Removes selected branches and drops any node left without a message. */
internal fun Conversation.withoutMessages(messageIds: Set<Uuid>, deleteWholeNode: Boolean = false): Conversation {
    if (messageIds.isEmpty()) return this

    val updatedNodes = messageNodes.mapNotNull { node ->
        val removedIndices = node.messages.indices.filter { node.messages[it].id in messageIds }
        if (removedIndices.isEmpty()) return@mapNotNull node
        if (deleteWholeNode || removedIndices.size == node.messages.size) return@mapNotNull null

        val remaining = node.messages.filterNot { it.id in messageIds }
        val selectIndex = node.selectIndex - removedIndices.count { it < node.selectIndex }
        node.copy(messages = remaining, selectIndex = selectIndex.coerceAtMost(remaining.lastIndex))
    }
    return if (updatedNodes == messageNodes) this else copy(messageNodes = updatedNodes)
}

internal fun Conversation.removedNodeIdsSince(previous: Conversation): List<Uuid> {
    val retainedNodeIds = messageNodes.mapTo(HashSet()) { it.id }
    return previous.messageNodes.map { it.id }.filterNot { it in retainedNodeIds }
}

internal fun Conversation.unreferencedFileUrlsSince(
    previous: Conversation,
    queuedFileUrls: Set<String> = emptySet(),
): Set<String> = previous.messageFileUrls() - (messageFileUrls() + queuedFileUrls)

private fun Conversation.messageFileUrls(): Set<String> =
    messageNodes.flatMap { node -> node.messages.flatMap { it.parts } }.localFileUrls()

/**
 * 用 [parts] 替换消息的内容，作为原节点的新分支；压缩检查点原地改写。消息不存在时原样返回。
 */
internal fun Conversation.editMessage(messageId: Uuid, parts: List<UIMessagePart>): Conversation {
    val node = getMessageNodeByMessageId(messageId) ?: return this
    val original = node.messages.first { it.id == messageId }
    val edited = if (original.isContextCheckpoint) {
        // 摘要原地改写：新建分支会丢掉检查点标记，删除摘要时还会露出旧版本。
        original.copy(parts = parts)
    } else {
        UIMessage(
            role = node.role,
            parts = parts,
            // 编辑的是原消息的内容，来源仍是生成它的模型
            modelId = original.modelId,
            modelSnapshot = original.modelSnapshot,
        )
    }
    return upsertMessage(node.id, edited)
}

/** 设置消息的翻译，[translation] 为 null 时清除；消息不存在时原样返回 */
internal fun Conversation.withTranslation(messageId: Uuid, translation: String?): Conversation {
    val node = getMessageNodeByMessageId(messageId) ?: return this
    return upsertMessage(node.id, node.messages.first { it.id == messageId }.copy(translation = translation))
}

/** 切换节点选中的分支，调用方负责校验节点和下标 */
internal fun Conversation.selectBranch(nodeId: Uuid, selectIndex: Int): Conversation = copy(
    messageNodes = messageNodes.map { node ->
        if (node.id == nodeId) node.copy(selectIndex = selectIndex) else node
    }
)

internal fun Conversation.withNodeFavorite(nodeId: Uuid, favorite: Boolean): Conversation = copy(
    messageNodes = messageNodes.map { node ->
        if (node.id == nodeId) node.copy(isFavorite = favorite) else node
    }
)

/** 面板显示的待批请求，绑定到选中的消息和当时的工具实例。 */
class PendingToolApproval(val messageId: Uuid, val tool: UIMessagePart.Tool)

internal val Conversation.pendingToolApprovals: List<PendingToolApproval>
    get() = currentMessages.flatMap { message ->
        message.getTools().filter { it.isPending }.map { PendingToolApproval(message.id, it) }
    }

internal fun Conversation.findPendingToolApproval(
    toolCallId: String,
    expected: PendingToolApproval? = null,
): PendingToolApproval? = pendingToolLocation(toolCallId, expected)?.approval

private data class PendingToolLocation(val nodeIndex: Int, val partIndex: Int, val approval: PendingToolApproval)

private fun Conversation.pendingToolLocation(toolCallId: String, expected: PendingToolApproval?): PendingToolLocation? {
    var match: PendingToolLocation? = null
    for ((nodeIndex, node) in messageNodes.withIndex()) {
        val message = node.currentMessage
        if (expected != null && message.id != expected.messageId) continue
        for ((partIndex, part) in message.parts.withIndex()) {
            if (part !is UIMessagePart.Tool || part.toolCallId != toolCallId || !part.isPending) continue
            if (match != null) return null
            match = PendingToolLocation(nodeIndex, partIndex, PendingToolApproval(message.id, part))
        }
    }
    // 同一消息里也可能重用调用 ID。比较实例能保留对名称、参数和审批版本的绑定，并拒绝内容相同的新调用。
    return match?.takeIf { expected == null || it.approval.tool === expected.tool }
}

/** 只更新当前选中的待批调用。没有唯一匹配、请求已过期或已处理时返回 null。 */
internal fun Conversation.withToolApproval(
    toolCallId: String,
    approvalState: ToolApprovalState,
    expected: PendingToolApproval? = null,
): Conversation? {
    val match = pendingToolLocation(toolCallId, expected) ?: return null
    val node = messageNodes[match.nodeIndex]
    val message = node.currentMessage
    val parts = message.parts.toMutableList().apply {
        this[match.partIndex] = match.approval.tool.copy(approvalState = approvalState)
    }
    val messages = node.messages.toMutableList().apply { this[node.selectIndex] = message.copy(parts = parts) }
    return copy(messageNodes = messageNodes.toMutableList().apply {
        this[match.nodeIndex] = node.copy(messages = messages)
    })
}

/**
 * 生成被停止时，最后一条消息里还没执行的工具补上取消的结果，否则这条消息之后没法继续发给模型。
 * 没有需要补的工具时返回 null。
 */
internal fun Conversation.cancelInterruptedTools(): Conversation? {
    val lastNode = messageNodes.lastOrNull() ?: return null
    val updatedMessage = lastNode.currentMessage.finishPendingTools(::cancelToolByUser)
    if (updatedMessage === lastNode.currentMessage) return null
    return upsertMessage(lastNode.id, updatedMessage)
}

private fun cancelToolByUser(tool: UIMessagePart.Tool): UIMessagePart.Tool = tool.copy(
    output = listOf(
        UIMessagePart.Text(
            """{"status":"cancelled","error":"Generation cancelled by user before tool execution completed."}"""
        )
    ),
    // 执行到一半被停止的工具，耗时算到取消为止
    finishedAt = tool.finishedAt ?: tool.startedAt?.let { Clock.System.now() },
)
