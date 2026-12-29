package me.rerere.rikkahub.enhancement.context

import kotlinx.serialization.Serializable
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import java.security.MessageDigest
import kotlin.uuid.Uuid

internal enum class AnchorSlot {
    MEMORY_STATE,
    LOREBOOK_DYNAMIC,
    EXTENSION_PROMPT,
    MEMORY_RECALL,
}

@Serializable
internal data class AnchorBlock(
    val slot: AnchorSlot,
    val anchorMessageId: Uuid,
    val text: String,
    val dedupKeys: Set<String> = emptySet(),
    val sourcePaths: Set<String> = emptySet(),
    val contentHash: String = sha256Hex(text),
    val invalidationEpoch: Long = 0L,
)

internal data class RenderedAnchor(
    val text: String,
    val includedKeys: Set<String>,
    val sourcePaths: Set<String> = emptySet(),
)

internal data class MemoryAnchorRead(val memoryId: String, val epochs: MemoryInvalidationEpochs?)

/**
 * 按会话维护动态上下文的「用户消息冻结锚点」。
 *
 * 与直接写入 system prompt 或每轮只挂在最后一条消息不同：
 * 1. 动态块（记忆清单/记忆召回/关键词世界书/扩展上下文）始终附着在首次引入时的真实 USER 消息上，
 *    既保证所有提供商（Claude/Gemini/OpenAI Responses/DeepSeek/Grok）都完整接收且不破坏
 *    user/assistant 交替与工具调用配对，又让后续每轮请求对上一轮保持严格逐字节前缀一致。
 * 2. 每个槽位带独立作用域指纹（assistantId / memoryId / 世界书与扩展配置签名），
 *    切换助手、切换记忆库、删除记忆或撤销世界书/扩展配置时立即失效旧块，绝不跨作用域泄漏。
 * 3. 同一用户轮的多步 agent 工具循环内按 lastRealUserId 冻结；若锚点消息在同轮被截断，
 *    立即解除该槽位的冻结并重锚到当前最新用户消息，确保内容永不静默丢失。
 * 4. 压缩等只读/前缀切片请求通过 [snapshotCopy] 在独立副本上计算，绝不破坏正常对话的正式锚点状态。
 */
class ConversationAnchorStore internal constructor(
    private val maxConversations: Int = 64,
    private val persistence: ContextStatePersistence? = null,
    private val snapshotInvalidations: ContextStatePersistence? = null,
) {
    @Serializable
    internal data class ConversationState(
        var assistantScope: String? = null,
        val slotScopes: MutableMap<AnchorSlot, String> = mutableMapOf(),
        val blocks: MutableList<AnchorBlock> = mutableListOf(),
        val frozenTurnBySlot: MutableMap<AnchorSlot, Uuid> = mutableMapOf(),
        val slotEpochs: MutableMap<AnchorSlot, Long> = mutableMapOf(),
        var turnDepthUserId: Uuid? = null,
        val turnDepthAnchors: MutableMap<String, String> = mutableMapOf(),
    ) {
        fun copyForUpdate(): ConversationState = ConversationState(
            assistantScope = assistantScope,
            slotScopes = HashMap(slotScopes),
            blocks = blocks.toMutableList(),
            frozenTurnBySlot = HashMap(frozenTurnBySlot),
            slotEpochs = HashMap(slotEpochs),
            turnDepthUserId = turnDepthUserId,
            turnDepthAnchors = HashMap(turnDepthAnchors),
        )
    }

    private val conversations = object : LinkedHashMap<String, ConversationState>(maxConversations, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ConversationState>?): Boolean =
            size > maxConversations
    }
    private val lock = persistence ?: snapshotInvalidations ?: conversations
    private var lastSnapshotEpochs = snapshotInvalidations?.currentMemoryEpochs()

    private fun findState(conversationId: String): ConversationState? {
        reconcileSnapshotCopy()
        return persistence?.load(conversationId)?.anchors ?: conversations[conversationId]
    }

    private fun reconcileSnapshotCopy() {
        val current = snapshotInvalidations?.currentMemoryEpochs() ?: return
        val previous = lastSnapshotEpochs
        if (current === previous) return
        for (state in conversations.values) {
            if (current.generation != previous?.generation) {
                state.clearMemoryAnchors()
            } else {
                reconcileMemoryAnchors(state, current)
            }
        }
        lastSnapshotEpochs = current
    }

    private inline fun <T> updateState(
        conversationId: String,
        create: Boolean = true,
        update: (ConversationState?) -> T,
    ): T = synchronized(lock) {
        val snapshot = persistence?.load(conversationId)
        if (snapshot == null) {
            reconcileSnapshotCopy()
            val state = if (create) {
                conversations.getOrPut(conversationId, ::ConversationState)
            } else {
                conversations[conversationId]
            }
            return@synchronized update(state)
        }
        val original = snapshot.anchors
        val state = original?.copyForUpdate() ?: if (create) ConversationState() else null
        val result = update(state)
        if (state != null && state != original && (original != null || state != ConversationState())) {
            persistence?.save(conversationId, snapshot.copy(anchors = state))
        }
        result
    }

    /**
     * 校验会话当前绑定的助手作用域；切换助手时立即清空全部旧锚点与深度固定，防止跨助手泄漏。
     */
    internal fun ensureAssistantScope(conversationId: String, assistantScope: String) {
        updateState(conversationId) {
            val state = checkNotNull(it)
            if (state.assistantScope != null && state.assistantScope != assistantScope) {
                state.blocks.clear()
                state.slotScopes.clear()
                state.frozenTurnBySlot.clear()
                state.slotEpochs.clear()
                state.turnDepthUserId = null
                state.turnDepthAnchors.clear()
            }
            state.assistantScope = assistantScope
        }
    }

    /**
     * 校验某槽位的配置作用域；作用域变化时立即清空该槽位旧块与冻结记录。
     */
    internal fun ensureSlotScope(conversationId: String, slot: AnchorSlot, scopeKey: String) {
        updateState(conversationId) {
            val state = checkNotNull(it)
            val prev = state.slotScopes[slot]
            if (prev != null && prev != scopeKey) {
                state.blocks.removeAll { it.slot == slot }
                state.frozenTurnBySlot.remove(slot)
                state.slotEpochs.remove(slot)
            }
            state.slotScopes[slot] = scopeKey
        }
    }

    /**
     * 移除引用了已被删除文件路径的旧锚点块（例如用户删除了某记忆文件）。
     */
    internal fun retainSourcePaths(
        conversationId: String,
        slot: AnchorSlot,
        existingPaths: Set<String>,
        memoryRead: MemoryAnchorRead? = null,
    ) {
        updateState(conversationId, create = false) {
            val state = it ?: return@updateState
            if (staleMemoryRead(slot, state.slotScopes[slot], memoryRead)) return@updateState
            val removed = state.blocks.removeAll { block ->
                block.slot == slot && block.sourcePaths.any { it !in existingPaths }
            }
            if (removed) {
                state.frozenTurnBySlot.remove(slot)
            }
        }
    }

    /**
     * 记忆文件被显式删除时主动失效所有引用该路径的 MEMORY_STATE / MEMORY_RECALL 锚点块，
     * 避免同轮工具调用或「删后同路径重建」时历史快照继续发送已删除内容。
     */
    internal fun invalidateMemoryPath(memoryId: String, path: String) {
        invalidateMemory(memoryId, paths = setOf(path))
    }

    internal fun invalidateMemoryPaths(memoryId: String, paths: Set<String>) {
        if (paths.isEmpty()) return
        invalidateMemory(memoryId, paths = paths)
    }

    /**
     * 清空指定记忆库在全部会话中的 MEMORY_STATE / MEMORY_RECALL 锚点块。
     */
    internal fun invalidateMemoryLibrary(memoryId: String) {
        invalidateMemory(memoryId, paths = null)
    }

    private fun invalidateMemory(memoryId: String, paths: Set<String>?) {
        beginMemoryInvalidation(memoryId, paths)
        finishMemoryInvalidation(memoryId)
    }

    internal fun beginMemoryInvalidation(memoryId: String, paths: Set<String>?) = synchronized(lock) {
        persistence?.beginMemoryInvalidation(memoryId, paths)
        conversations.values.forEach { state ->
            invalidateMemoryStateInPlace(state, memoryId, paths)
        }
    }

    internal fun finishMemoryInvalidation(memoryId: String) {
        persistence?.finishMemoryInvalidation(memoryId)
    }

    internal fun beginMemoryRead(memoryId: String): MemoryAnchorRead? =
        (persistence ?: snapshotInvalidations)?.let { MemoryAnchorRead(memoryId, it.readableMemoryEpochs(memoryId)) }

    // A request may finish rendering long after its DAO read. Never stamp old text with a
    // newer epoch, or let the caller fall back to injecting that same text without anchors.
    private fun staleMemoryRead(slot: AnchorSlot, scopeKey: String?, read: MemoryAnchorRead?): Boolean {
        if (slot !in MEMORY_ANCHOR_SLOTS) return false
        val source = persistence ?: snapshotInvalidations ?: return false
        val id = read?.memoryId ?: extractMemoryId(scopeKey) ?: return false
        val current = source.readableMemoryEpochs(id) ?: return true
        if (read == null) return false
        val before = read.epochs ?: return true
        return before.generation != current.generation || before.libraryEpoch(id) != current.libraryEpoch(id) ||
            before.pathEpochs[id] != current.pathEpochs[id]
    }

    private fun currentInvalidationEpoch(slot: AnchorSlot): Long =
        if (slot in MEMORY_ANCHOR_SLOTS) {
            (persistence ?: snapshotInvalidations)?.currentMemoryEpochs()?.latestEpoch ?: 0L
        } else {
            0L
        }

    internal fun activeDedupKeys(conversationId: String, slot: AnchorSlot): Set<String> = synchronized(lock) {
        val state = findState(conversationId) ?: return@synchronized emptySet()
        state.blocks
            .asSequence()
            .filter { it.slot == slot }
            .flatMap { it.dedupKeys.asSequence() }
            .toHashSet()
    }

    /**
     * 更新快照类槽位（如 MEMORY_STATE / EXTENSION_PROMPT）：
     * - 作用域变化：清空旧快照，重新锚定；
     * - 内容未变且已有有效块：保持原锚点不动；
     * - 内容变化：旧块原位冻结（最多保留 [maxSnapshots] 份），新块追加到当前最新真实 USER 消息；
     * - 返回 true 表示无需回退注入，包括记忆读取已过期、必须丢弃的情况。
     */
    internal fun syncSnapshot(
        conversationId: String,
        messages: List<UIMessage>,
        slot: AnchorSlot,
        text: String?,
        active: Boolean = true,
        maxSnapshots: Int = 2,
        scopeKey: String? = null,
        sourcePaths: Set<String> = emptySet(),
        memoryRead: MemoryAnchorRead? = null,
    ): Boolean = updateState(conversationId) {
        val state = checkNotNull(it)
        if (scopeKey != null) {
            val prev = state.slotScopes[slot]
            if (prev != null && prev != scopeKey) {
                state.blocks.removeAll { it.slot == slot }
                state.frozenTurnBySlot.remove(slot)
                state.slotEpochs.remove(slot)
            }
            state.slotScopes[slot] = scopeKey
        }
        pruneInvalidated(state, messages)
        if (!active) {
            state.blocks.removeAll { it.slot == slot }
            state.frozenTurnBySlot.remove(slot)
            state.slotEpochs.remove(slot)
            return@updateState true
        }
        if (staleMemoryRead(slot, state.slotScopes[slot], memoryRead)) return@updateState true
        val latestUserId = latestRealUserId(messages) ?: return@updateState false
        val epoch = currentInvalidationEpoch(slot)
        val normalized = text?.trim().orEmpty()
        if (normalized.isEmpty()) {
            state.blocks.removeAll { it.slot == slot }
            state.frozenTurnBySlot[slot] = latestUserId
            if (slot in MEMORY_ANCHOR_SLOTS) state.slotEpochs[slot] = epoch
            return@updateState true
        }
        val hash = sha256Hex(normalized)
        val existing = state.blocks.filter { it.slot == slot }
        if (existing.isNotEmpty() && existing.last().contentHash == hash) {
            state.frozenTurnBySlot[slot] = latestUserId
            if (slot in MEMORY_ANCHOR_SLOTS) state.slotEpochs[slot] = epoch
            return@updateState true
        }
        if (existing.isNotEmpty() && state.frozenTurnBySlot[slot] == latestUserId) {
            return@updateState true
        }
        state.blocks.add(
            AnchorBlock(
                slot = slot,
                anchorMessageId = latestUserId,
                text = normalized,
                sourcePaths = sourcePaths.toSet(),
                contentHash = hash,
                invalidationEpoch = epoch,
            )
        )
        val slotBlocks = state.blocks.filter { it.slot == slot }
        if (slotBlocks.size > maxSnapshots) {
            val dropCount = slotBlocks.size - maxSnapshots
            var dropped = 0
            state.blocks.removeAll { block ->
                if (block.slot == slot && dropped < dropCount) {
                    dropped++
                    true
                } else {
                    false
                }
            }
        }
        state.frozenTurnBySlot[slot] = latestUserId
        if (slot in MEMORY_ANCHOR_SLOTS) state.slotEpochs[slot] = epoch
        state.blocks.any { it.slot == slot }
    }

    /**
     * 追加去重类槽位（如 MEMORY_RECALL / LOREBOOK_DYNAMIC）：
     * - 仅将实际渲染并进入正文的条目键记入 [AnchorBlock.dedupKeys]，未放进预算的条目绝不误标已注入；
     * - 渲染按最终转义后的完整字节/字符长度严格计费；
     * - 同一用户轮的多步工具调用内跳过重复检索与注入（除非本轮发生截断导致旧块失效）。
     */
    internal fun <T> appendDeduped(
        conversationId: String,
        messages: List<UIMessage>,
        slot: AnchorSlot,
        items: List<T>,
        keyOf: (T) -> String,
        maxTotalChars: Int,
        scopeKey: String? = null,
        evictOldestOnOverflow: Boolean = false,
        memoryRead: MemoryAnchorRead? = null,
        render: (freshItems: List<T>, remainingChars: Int) -> RenderedAnchor?,
    ): Boolean = updateState(conversationId) {
        val state = checkNotNull(it)
        if (scopeKey != null) {
            val prev = state.slotScopes[slot]
            if (prev != null && prev != scopeKey) {
                state.blocks.removeAll { it.slot == slot }
                state.frozenTurnBySlot.remove(slot)
                state.slotEpochs.remove(slot)
            }
            state.slotScopes[slot] = scopeKey
        }
        pruneInvalidated(state, messages)
        if (staleMemoryRead(slot, state.slotScopes[slot], memoryRead)) return@updateState true
        val latestUserId = latestRealUserId(messages) ?: return@updateState false
        if (state.frozenTurnBySlot[slot] == latestUserId) {
            return@updateState true
        }
        val epoch = currentInvalidationEpoch(slot)
        val alreadyInjected = state.blocks
            .asSequence()
            .filter { it.slot == slot }
            .flatMap { it.dedupKeys.asSequence() }
            .toHashSet()
        val fresh = items.filter { keyOf(it) !in alreadyInjected }
        val usedChars = state.blocks.filter { it.slot == slot }.sumOf { it.text.length }
        val remainingChars = (maxTotalChars - usedChars).coerceAtLeast(0)

        fun renderIfFits(budget: Int): RenderedAnchor? {
            if (budget <= 0) return null
            val rendered = render(fresh, budget) ?: return null
            val text = rendered.text.trim()
            if (text.isEmpty() || text.length > budget || rendered.includedKeys.isEmpty()) return null
            return rendered.copy(text = text)
        }

        if (fresh.isNotEmpty()) {
            var bestRendered = renderIfFits(remainingChars)
            var blocksToEvict: List<AnchorBlock> = emptyList()

            if (evictOldestOnOverflow && (bestRendered == null || bestRendered.includedKeys.size < fresh.size)) {
                val activeItemKeys = items.mapTo(HashSet(), keyOf)
                // 优先淘汰已自然滑出当前触发集合的最早锚点块，尽量不破坏仍活跃的锚点
                val evictable = state.blocks.filter { block ->
                    block.slot == slot && block.dedupKeys.none { it in activeItemKeys }
                }
                var evictedChars = 0
                var bestCount = bestRendered?.includedKeys?.size ?: 0
                for (i in evictable.indices) {
                    evictedChars += evictable[i].text.length
                    val expandedBudget = (maxTotalChars - (usedChars - evictedChars)).coerceAtLeast(0)
                    val candidate = renderIfFits(expandedBudget)
                    if (candidate != null && candidate.includedKeys.size > bestCount) {
                        bestRendered = candidate
                        bestCount = candidate.includedKeys.size
                        blocksToEvict = evictable.take(i + 1)
                        if (bestCount == fresh.size) break
                    }
                }
            }

            if (blocksToEvict.isNotEmpty()) {
                val evictSet = blocksToEvict.toSet()
                state.blocks.removeAll { it in evictSet }
            }
            if (bestRendered != null) {
                state.blocks.add(
                    AnchorBlock(
                        slot = slot,
                        anchorMessageId = latestUserId,
                        text = bestRendered.text,
                        dedupKeys = bestRendered.includedKeys.toSet(),
                        sourcePaths = bestRendered.sourcePaths.toSet(),
                        invalidationEpoch = epoch,
                    )
                )
            }
        }
        state.frozenTurnBySlot[slot] = latestUserId
        if (slot in MEMORY_ANCHOR_SLOTS) state.slotEpochs[slot] = epoch
        true
    }

    internal fun clearSlot(conversationId: String, slot: AnchorSlot) {
        updateState(conversationId, create = false) {
            val state = it ?: return@updateState
            state.blocks.removeAll { it.slot == slot }
            state.slotScopes.remove(slot)
            state.frozenTurnBySlot.remove(slot)
            state.slotEpochs.remove(slot)
        }
    }

    /**
     * 将当前会话的所有有效锚点块按原始顺序附着到对应真实 USER 消息上。
     */
    internal fun apply(
        conversationId: String,
        messages: List<UIMessage>,
        activeSlots: Set<AnchorSlot> = AnchorSlot.entries.toSet(),
    ): List<UIMessage> {
        val grouped: Map<Uuid, List<AnchorBlock>> = updateState(conversationId, create = false) {
            val state = it ?: return messages
            pruneInvalidated(state, messages)
            state.blocks
                .filter { it.slot in activeSlots }
                .groupBy { it.anchorMessageId }
        }
        if (grouped.isEmpty()) return messages
        return messages.map { message ->
            val attached = grouped[message.id] ?: return@map message
            attached.fold(message) { acc, block ->
                appendDynamicContextToMessage(acc, block.text)
            }
        }
    }

    /**
     * 在同一用户轮的多步工具调用间，固定 AT_DEPTH / BOTTOM_OF_CHAT 的插入锚点消息 ID，
     * 仅锚定到非合成（稳定）消息，避免锚到每步重建的临时消息（如 <time_reminder>）导致漂移。
     */
    internal fun resolveTurnDepthIndex(
        conversationId: String,
        messages: List<UIMessage>,
        positionKey: String,
        computedIndex: Int,
    ): Int = updateState(conversationId) {
        val latestUserId = latestRealUserId(messages) ?: return@updateState computedIndex
        val state = checkNotNull(it)
        if (state.turnDepthUserId != latestUserId) {
            state.turnDepthUserId = latestUserId
            state.turnDepthAnchors.clear()
        }
        val existing = state.turnDepthAnchors[positionKey]
        if (existing != null) {
            val mode = existing.substringBefore(':')
            val id = existing.substringAfter(':')
            val idx = messages.indexOfFirst { it.id.toString() == id }
            if (idx >= 0) {
                return@updateState if (mode == "after") idx + 1 else idx
            }
        }
        if (messages.isNotEmpty()) {
            val clamped = computedIndex.coerceIn(0, messages.size)
            val forwardStable = (clamped until messages.size).firstOrNull { !messages[it].isSynthetic }
            val backwardStable = ((clamped - 1) downTo 0).firstOrNull { !messages[it].isSynthetic }
            return@updateState when {
                forwardStable != null -> {
                    state.turnDepthAnchors[positionKey] = "before:${messages[forwardStable].id}"
                    forwardStable
                }

                backwardStable != null -> {
                    state.turnDepthAnchors[positionKey] = "after:${messages[backwardStable].id}"
                    backwardStable + 1
                }

                else -> clamped
            }
        }
        computedIndex
    }

    internal fun isTurnFrozen(conversationId: String, messages: List<UIMessage>, slot: AnchorSlot): Boolean =
        updateState(conversationId, create = false) {
            val state = it ?: return@updateState false
            pruneInvalidated(state, messages)
            val latestUserId = latestRealUserId(messages) ?: return@updateState false
            state.frozenTurnBySlot[slot] == latestUserId
        }

    /**
     * 生成指定会话锚点状态的独立只读/临时副本，供部分压缩等操作使用，避免污染正式会话锚点。
     */
    internal fun snapshotCopy(conversationId: String): ConversationAnchorStore = synchronized(lock) {
        val copy = ConversationAnchorStore(
            maxConversations = 4,
            snapshotInvalidations = persistence ?: snapshotInvalidations,
        )
        findState(conversationId)?.let { existing ->
            copy.conversations[conversationId] = existing.copyForUpdate()
        }
        copy
    }

    internal fun clear(conversationId: String? = null) {
        synchronized(lock) {
            persistence?.clear(conversationId)
            if (conversationId == null) {
                conversations.clear()
            } else {
                conversations.remove(conversationId)
            }
        }
    }

    private fun pruneInvalidated(state: ConversationState, messages: List<UIMessage>) {
        val presentUserIds = messages.asSequence()
            .filter { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }
            .map { it.id }
            .toHashSet()
        if (state.blocks.isNotEmpty()) {
            val removedSlots = mutableSetOf<AnchorSlot>()
            state.blocks.removeAll { block ->
                val invalid = block.anchorMessageId !in presentUserIds
                if (invalid) removedSlots.add(block.slot)
                invalid
            }
            // 同轮发生阶梯截断或压缩移除旧锚点块时，必须同步解除对应槽位冻结以便立即补锚
            removedSlots.forEach { state.frozenTurnBySlot.remove(it) }
        }
        state.frozenTurnBySlot.entries.removeIf { (_, id) -> id !in presentUserIds }
    }

    private fun latestRealUserId(messages: List<UIMessage>): Uuid? =
        messages.lastOrNull { it.role == MessageRole.USER && !it.isSynthetic && !it.isContextCheckpoint }?.id
}

object ConversationContextAnchors {
    internal val defaultStore = ConversationAnchorStore(persistence = ContextStatePersistence.app)

    internal fun ensureAssistantScope(conversationId: String, assistantScope: String) =
        defaultStore.ensureAssistantScope(conversationId, assistantScope)

    internal fun ensureSlotScope(conversationId: String, slot: AnchorSlot, scopeKey: String) =
        defaultStore.ensureSlotScope(conversationId, slot, scopeKey)

    internal fun retainSourcePaths(conversationId: String, slot: AnchorSlot, existingPaths: Set<String>) =
        defaultStore.retainSourcePaths(conversationId, slot, existingPaths)

    internal fun invalidateMemoryPath(memoryId: String, path: String) =
        defaultStore.invalidateMemoryPath(memoryId, path)

    internal fun invalidateMemoryPaths(memoryId: String, paths: Set<String>) =
        defaultStore.invalidateMemoryPaths(memoryId, paths)

    internal fun invalidateMemoryLibrary(memoryId: String) =
        defaultStore.invalidateMemoryLibrary(memoryId)

    internal fun activeDedupKeys(conversationId: String, slot: AnchorSlot): Set<String> =
        defaultStore.activeDedupKeys(conversationId, slot)

    internal fun syncSnapshot(
        conversationId: String,
        messages: List<UIMessage>,
        slot: AnchorSlot,
        text: String?,
        active: Boolean = true,
        maxSnapshots: Int = 2,
        scopeKey: String? = null,
        sourcePaths: Set<String> = emptySet(),
    ): Boolean = defaultStore.syncSnapshot(
        conversationId,
        messages,
        slot,
        text,
        active,
        maxSnapshots,
        scopeKey,
        sourcePaths,
    )

    internal fun <T> appendDeduped(
        conversationId: String,
        messages: List<UIMessage>,
        slot: AnchorSlot,
        items: List<T>,
        keyOf: (T) -> String,
        maxTotalChars: Int,
        scopeKey: String? = null,
        evictOldestOnOverflow: Boolean = false,
        render: (freshItems: List<T>, remainingChars: Int) -> RenderedAnchor?,
    ): Boolean = defaultStore.appendDeduped(
        conversationId = conversationId,
        messages = messages,
        slot = slot,
        items = items,
        keyOf = keyOf,
        maxTotalChars = maxTotalChars,
        scopeKey = scopeKey,
        evictOldestOnOverflow = evictOldestOnOverflow,
        render = render,
    )

    internal fun clearSlot(conversationId: String, slot: AnchorSlot) = defaultStore.clearSlot(conversationId, slot)

    internal fun apply(
        conversationId: String,
        messages: List<UIMessage>,
        activeSlots: Set<AnchorSlot> = AnchorSlot.entries.toSet(),
    ): List<UIMessage> = defaultStore.apply(conversationId, messages, activeSlots)

    internal fun resolveTurnDepthIndex(
        conversationId: String,
        messages: List<UIMessage>,
        positionKey: String,
        computedIndex: Int,
    ): Int = defaultStore.resolveTurnDepthIndex(conversationId, messages, positionKey, computedIndex)

    internal fun isTurnFrozen(conversationId: String, messages: List<UIMessage>, slot: AnchorSlot): Boolean =
        defaultStore.isTurnFrozen(conversationId, messages, slot)

    internal fun snapshotCopy(conversationId: String): ConversationAnchorStore =
        defaultStore.snapshotCopy(conversationId)

    fun clear(conversationId: String? = null) = defaultStore.clear(conversationId)
}

private val MEMORY_ANCHOR_SLOTS = listOf(AnchorSlot.MEMORY_STATE, AnchorSlot.MEMORY_RECALL)

internal fun ConversationAnchorStore.ConversationState.clearMemoryAnchors() {
    blocks.removeAll { it.slot in MEMORY_ANCHOR_SLOTS }
    for (slot in MEMORY_ANCHOR_SLOTS) {
        slotScopes.remove(slot)
        frozenTurnBySlot.remove(slot)
        slotEpochs.remove(slot)
    }
}

private fun extractMemoryId(scope: String?): String? =
    scope?.substringBefore('|')?.takeIf { it.isNotEmpty() }

private fun scopeMatchesMemoryId(scope: String?, memoryId: String): Boolean =
    scope != null && (scope == memoryId || scope.startsWith("$memoryId|"))

private fun invalidateMemoryStateInPlace(
    state: ConversationAnchorStore.ConversationState,
    memoryId: String,
    paths: Set<String>?,
): Boolean {
    var changed = false
    for (slot in MEMORY_ANCHOR_SLOTS) {
        if (!scopeMatchesMemoryId(state.slotScopes[slot], memoryId)) continue
        val removed = state.blocks.removeAll { block ->
            block.slot == slot && (paths == null || block.sourcePaths.any { it in paths })
        }
        if (removed || paths == null) {
            val unfrozen = state.frozenTurnBySlot.remove(slot) != null
            changed = changed || removed || unfrozen
        }
    }
    return changed
}

internal fun reconcileMemoryAnchors(
    state: ConversationAnchorStore.ConversationState,
    epochs: MemoryInvalidationEpochs,
): Boolean {
    if (epochs.isEmpty()) return false
    var changed = false
    for (slot in MEMORY_ANCHOR_SLOTS) {
        val memoryId = extractMemoryId(state.slotScopes[slot]) ?: continue
        val libEpoch = epochs.libraryEpoch(memoryId)
        val removed = state.blocks.removeAll { block ->
            if (block.slot != slot) return@removeAll false
            if (block.invalidationEpoch < libEpoch) return@removeAll true
            block.sourcePaths.any { path -> block.invalidationEpoch < epochs.pathEpoch(memoryId, path) }
        }
        val slotEpoch = state.slotEpochs[slot] ?: 0L
        val libraryInvalidated = libEpoch > 0L && slotEpoch < libEpoch
        if (removed || libraryInvalidated) {
            val unfrozen = state.frozenTurnBySlot.remove(slot) != null
            if (libraryInvalidated) {
                state.slotEpochs[slot] = maxOf(slotEpoch, libEpoch)
            }
            changed = changed || removed || unfrozen || libraryInvalidated
        }
    }
    return changed
}

internal fun sha256Hex(text: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}
