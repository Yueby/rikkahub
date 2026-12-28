package me.rerere.rikkahub.data.ai.transformers

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.extractContextForMatching
import me.rerere.rikkahub.data.model.isTriggered
import me.rerere.rikkahub.enhancement.context.AnchorSlot
import me.rerere.rikkahub.enhancement.context.ConversationAnchorStore
import me.rerere.rikkahub.enhancement.context.ConversationContextAnchors
import me.rerere.rikkahub.enhancement.context.PrefixStabilizer
import me.rerere.rikkahub.enhancement.context.RenderedAnchor
import me.rerere.rikkahub.enhancement.context.sha256Hex

private const val MAX_LOREBOOK_ANCHOR_CHARS = 24_000

/**
 * 提示词注入转换器
 *
 * 根据 Assistant 关联的 ModeInjection 和 Lorebook 进行提示词注入
 */
object PromptInjectionTransformer : InputMessageTransformer {
    override suspend fun transform(
        ctx: TransformerContext,
        messages: List<UIMessage>,
    ): List<UIMessage> {
        val conversationId = ctx.conversationId?.toString()
        val stabilize = ctx.settings.enhancementSetting.enablePrefixStabilization && conversationId != null
        val placeholderScope = listOf(
            ctx.model.modelId,
            ctx.model.displayName,
            ctx.assistant.name,
            ctx.settings.displaySetting.userNickname,
        ).joinToString("|")
        return transformMessages(
            messages = messages,
            assistant = ctx.assistant,
            modeInjections = ctx.settings.modeInjections,
            lorebooks = ctx.settings.lorebooks,
            conversationId = conversationId,
            stabilizePrefix = stabilize,
            anchorStore = ctx.anchorStore,
            placeholderScope = placeholderScope,
            resolveDynamicContent = { raw ->
                val dated = PrefixStabilizer.stabilizeText(raw, conversationId, stabilize)
                PlaceholderTransformer.resolveText(dated, ctx)
            },
        )
    }
}

/**
 * 核心注入逻辑（可测试的纯函数）
 */
internal fun transformMessages(
    messages: List<UIMessage>,
    assistant: Assistant,
    modeInjections: List<PromptInjection.ModeInjection>,
    lorebooks: List<Lorebook>,
    conversationId: String? = null,
    stabilizePrefix: Boolean = false,
    anchorStore: ConversationAnchorStore? = null,
    placeholderScope: String = "",
    resolveDynamicContent: (String) -> String = { it },
): List<UIMessage> {
    // 收集所有需要注入的内容
    val injections = collectInjections(
        messages = messages,
        assistant = assistant,
        modeInjections = modeInjections,
        lorebooks = lorebooks,
    )

    // 前缀稳定模式下，将关键词动态触发且目标位于前缀区（BEFORE/AFTER_SYSTEM_PROMPT, TOP_OF_CHAT）
    // 的世界书条目转交冻结锚点注入，避免触发或滑出 scanDepth 时改写消息 #0 导致整段缓存失效；
    // 常驻条目（ModeInjection / constantActive）和深度条目保持原有语义位置。
    // 同时按「已绑定且启用的前缀动态条目配置 + 占位符上下文」计算作用域指纹：
    // 关键词自然滑出 scanDepth 不会改变指纹（保持缓存命中），而解绑/禁用/编辑条目或切换模型会立即失效旧块。
    val (dynamicPrefixLorebooks, inlineInjections) = if (stabilizePrefix && conversationId != null) {
        injections.partition { injection ->
            injection is PromptInjection.RegexInjection &&
                !injection.constantActive &&
                injection.position.isPrefixPosition()
        }
    } else {
        emptyList<PromptInjection>() to injections
    }

    val unanchoredDynamic = if (stabilizePrefix && conversationId != null) {
        val store = anchorStore ?: ConversationContextAnchors.defaultStore
        val lorebookScopeKey = buildDynamicLorebookScopeKey(assistant, lorebooks, placeholderScope)
        val sortedDynamic = dynamicPrefixLorebooks
            .filterIsInstance<PromptInjection.RegexInjection>()
            .sortedByDescending { it.priority }
        val keyOf: (PromptInjection.RegexInjection) -> String = { entry ->
            "${entry.id}#${sha256Hex(entry.content)}"
        }
        val anchored = store.appendDeduped(
            conversationId = conversationId,
            messages = messages,
            slot = AnchorSlot.LOREBOOK_DYNAMIC,
            items = sortedDynamic,
            keyOf = keyOf,
            maxTotalChars = MAX_LOREBOOK_ANCHOR_CHARS,
            scopeKey = lorebookScopeKey,
            evictOldestOnOverflow = true,
            render = { fresh, remaining ->
                renderDynamicLorebooks(fresh, remaining, keyOf, resolveDynamicContent)
            },
        )
        val coveredKeys = if (anchored) {
            store.activeDedupKeys(conversationId, AnchorSlot.LOREBOOK_DYNAMIC)
        } else {
            emptySet()
        }
        // 未能写入锚点的触发条目（无真实用户消息、总预算已被当前活跃条目占满、或单条超过锚点上限）
        // 自动回退到原始内联位置注入，绝不静默丢弃世界书条目。
        sortedDynamic.filter { entry ->
            keyOf(entry) !in coveredKeys && resolveDynamicContent(entry.content).isNotBlank()
        }
    } else {
        emptyList()
    }

    val effectiveInline = if (unanchoredDynamic.isEmpty()) {
        inlineInjections
    } else {
        inlineInjections + unanchoredDynamic
    }

    if (effectiveInline.isEmpty()) {
        return messages
    }

    // 按位置和优先级分组
    val byPosition = effectiveInline
        .sortedByDescending { it.priority }
        .groupBy { it.position }

    // 应用注入
    return applyInjections(messages, byPosition, conversationId, stabilizePrefix, anchorStore)
}

private fun buildDynamicLorebookScopeKey(
    assistant: Assistant,
    lorebooks: List<Lorebook>,
    placeholderScope: String,
): String {
    val activeEntries = lorebooks
        .filter { it.enabled && it.id in assistant.lorebookIds }
        .flatMap { book ->
            book.entries.filter { entry ->
                entry.enabled && !entry.constantActive && entry.position.isPrefixPosition()
            }
        }
        .sortedBy { it.id.toString() }
        .joinToString("\n") { entry ->
            val triggers = entry.keywords.joinToString("\u001f")
            val secondaryTriggers = entry.secondaryKeywords.joinToString("\u001f")
            "${entry.id}|${entry.name}|${entry.position}|${entry.priority}|" +
                "${entry.useRegex}|${entry.caseSensitive}|${entry.scanDepth}|" +
                "${sha256Hex(triggers)}|${sha256Hex(secondaryTriggers)}|${entry.selectiveLogic}|" +
                sha256Hex(entry.content)
        }
    return sha256Hex("$placeholderScope\n$activeEntries")
}

private fun InjectionPosition.isPrefixPosition(): Boolean = when (this) {
    InjectionPosition.BEFORE_SYSTEM_PROMPT,
    InjectionPosition.AFTER_SYSTEM_PROMPT,
    InjectionPosition.TOP_OF_CHAT -> true

    InjectionPosition.BOTTOM_OF_CHAT,
    InjectionPosition.AT_DEPTH -> false
}

private fun renderDynamicLorebooks(
    entries: List<PromptInjection.RegexInjection>,
    remainingChars: Int,
    keyOf: (PromptInjection.RegexInjection) -> String,
    resolveContent: (String) -> String,
): RenderedAnchor? {
    val header = "<lorebook_context>\n"
    val footer = "</lorebook_context>"
    val overhead = header.length + footer.length
    if (entries.isEmpty() || remainingChars <= overhead) return null
    val body = StringBuilder()
    val includedKeys = LinkedHashSet<String>()
    var remaining = remainingChars - overhead
    for (entry in entries) {
        val resolved = resolveContent(entry.content).trim()
        if (resolved.isEmpty()) continue
        val title = entry.name.ifBlank { "entry" }
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
        val block = "<entry name=\"$title\">\n$resolved\n</entry>\n"
        if (block.length > remaining) continue
        body.append(block)
        remaining -= block.length
        includedKeys.add(keyOf(entry))
    }
    if (includedKeys.isEmpty()) return null
    return RenderedAnchor(
        text = "$header$body$footer",
        includedKeys = includedKeys,
    )
}

/**
 * 收集需要注入的内容
 */
internal fun collectInjections(
    messages: List<UIMessage>,
    assistant: Assistant,
    modeInjections: List<PromptInjection.ModeInjection>,
    lorebooks: List<Lorebook>,
): List<PromptInjection> {
    val injections = mutableListOf<PromptInjection>()

    // 1. 获取关联的 ModeInjection
    modeInjections
        .filter { it.enabled && assistant.modeInjectionIds.contains(it.id) }
        .forEach { injections.add(it) }

    // 2. 获取关联的 Lorebook 中被触发的 RegexInjection
    val enabledLorebooks = lorebooks.filter {
        it.enabled && assistant.lorebookIds.contains(it.id)
    }
    if (enabledLorebooks.isNotEmpty()) {
        // 惰性过滤非 SYSTEM 消息，仅含禁用或常驻激活条目的世界书可跳过过滤
        val nonSystemMessages by lazy(LazyThreadSafetyMode.NONE) {
            messages.filter { it.role != MessageRole.SYSTEM }
        }
        val contextByDepth = HashMap<Int, String>()

        enabledLorebooks.forEach { lorebook ->
            lorebook.entries.forEach { entry ->
                if (!entry.enabled) return@forEach
                if (entry.constantActive) {
                    injections.add(entry)
                    return@forEach
                }
                if (entry.keywords.isEmpty()) return@forEach

                val normalizedDepth = entry.scanDepth.coerceIn(0, nonSystemMessages.size)
                val context = contextByDepth.getOrPut(normalizedDepth) {
                    extractContextForMatching(nonSystemMessages, normalizedDepth)
                }
                if (entry.isTriggered(context)) {
                    injections.add(entry)
                }
            }
        }
    }

    return injections
}

/**
 * 应用注入到消息列表
 */
internal fun applyInjections(
    messages: List<UIMessage>,
    byPosition: Map<InjectionPosition, List<PromptInjection>>,
    conversationId: String? = null,
    stabilizePrefix: Boolean = false,
    anchorStore: ConversationAnchorStore? = null,
): List<UIMessage> {
    val result = messages.toMutableList()

    // 找到系统消息的索引（通常是第一条）
    val systemIndex = result.indexOfFirst { it.role == MessageRole.SYSTEM }

    // 处理 BEFORE_SYSTEM_PROMPT 和 AFTER_SYSTEM_PROMPT
    if (systemIndex >= 0) {
        val beforeContent = byPosition[InjectionPosition.BEFORE_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""
        val afterContent = byPosition[InjectionPosition.AFTER_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""

        if (beforeContent.isNotEmpty() || afterContent.isNotEmpty()) {
            val systemMessage = result[systemIndex]
            val originalText = systemMessage.parts
                .filterIsInstance<UIMessagePart.Text>()
                .joinToString("") { it.text }

            val newText = buildString {
                if (beforeContent.isNotEmpty()) {
                    append(beforeContent)
                    appendLine()
                }
                append(originalText)
                if (afterContent.isNotEmpty()) {
                    appendLine()
                    append(afterContent)
                }
            }

            result[systemIndex] = systemMessage.copy(
                parts = listOf(UIMessagePart.Text(newText)),
                isSynthetic = true,
            )
        }
    } else {
        // 没有系统消息时，创建一个新的系统消息
        val beforeContent = byPosition[InjectionPosition.BEFORE_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""
        val afterContent = byPosition[InjectionPosition.AFTER_SYSTEM_PROMPT]
            ?.joinToString("\n") { it.content } ?: ""

        val combinedContent = buildString {
            if (beforeContent.isNotEmpty()) {
                append(beforeContent)
            }
            if (afterContent.isNotEmpty()) {
                if (isNotEmpty()) appendLine()
                append(afterContent)
            }
        }

        if (combinedContent.isNotEmpty()) {
            result.add(0, UIMessage.system(combinedContent).copy(isSynthetic = true))
        }
    }

    // 处理 TOP_OF_CHAT：在第一条用户消息之前插入
    val topInjections = byPosition[InjectionPosition.TOP_OF_CHAT]
    if (!topInjections.isNullOrEmpty()) {
        // 重新计算索引（因为可能插入了系统消息）
        var insertIndex = result.indexOfFirst { it.role == MessageRole.USER }
            .takeIf { it >= 0 } ?: result.size
        insertIndex = findSafeInsertIndex(result, insertIndex)
        createMergedInjectionMessages(topInjections).forEach { message ->
            result.add(insertIndex, message)
            insertIndex++
        }
    }

    // 处理 BOTTOM_OF_CHAT：在最后一条消息之前插入
    val bottomInjections = byPosition[InjectionPosition.BOTTOM_OF_CHAT]
    if (!bottomInjections.isNullOrEmpty()) {
        val rawIndex = (result.size - 1).coerceAtLeast(0)
        val pinnedIndex = if (stabilizePrefix && conversationId != null) {
            resolvePinnedDepth(conversationId, result, "BOTTOM_OF_CHAT", rawIndex, anchorStore)
        } else {
            rawIndex
        }
        var insertIndex = findSafeInsertIndex(result, pinnedIndex)
        createMergedInjectionMessages(bottomInjections).forEach { message ->
            result.add(insertIndex, message)
            insertIndex++
        }
    }

    // 处理 AT_DEPTH：在指定深度位置插入（从最新消息往前数）
    // 按 injectDepth 分组，相同深度的合并，按深度从大到小处理（避免索引变化问题）
    val atDepthInjections = byPosition[InjectionPosition.AT_DEPTH]
    if (!atDepthInjections.isNullOrEmpty()) {
        val byDepth = atDepthInjections.groupBy { it.injectDepth }
        byDepth.keys.sortedDescending().forEach { depth ->
            val injections = byDepth[depth] ?: return@forEach
            // 计算插入位置：result.size - depth，但要确保在有效范围内
            // depth=1 表示在最后一条消息之前，depth=2 表示在倒数第二条之前...
            val rawIndex = (result.size - depth.coerceAtLeast(1)).coerceIn(0, result.size)
            val pinnedIndex = if (stabilizePrefix && conversationId != null) {
                resolvePinnedDepth(conversationId, result, "AT_DEPTH:$depth", rawIndex, anchorStore)
            } else {
                rawIndex
            }
            var insertIndex = findSafeInsertIndex(result, pinnedIndex)
            createMergedInjectionMessages(injections).forEach { message ->
                result.add(insertIndex, message)
                insertIndex++
            }
        }
    }

    return result
}

private fun resolvePinnedDepth(
    conversationId: String,
    messages: List<UIMessage>,
    positionKey: String,
    computedIndex: Int,
    anchorStore: ConversationAnchorStore?,
): Int = if (anchorStore != null) {
    anchorStore.resolveTurnDepthIndex(conversationId, messages, positionKey, computedIndex)
} else {
    ConversationContextAnchors.resolveTurnDepthIndex(conversationId, messages, positionKey, computedIndex)
}

/**
 * 将同一 role 的注入合并成消息列表
 * 按 role 分组后合并内容，返回合并后的消息列表
 */
private fun createMergedInjectionMessages(injections: List<PromptInjection>): List<UIMessage> {
    return injections
        .groupBy { it.role }
        .map { (role, grouped) ->
            val mergedContent = grouped.joinToString("\n") { it.content }
            when (role) {
                MessageRole.ASSISTANT -> UIMessage.assistant(mergedContent)
                else -> UIMessage.user(mergedContent)
            }.copy(
                isSynthetic = true,
            )
        }
}

/**
 * 查找安全的插入位置，避免注入到 USER → ASSISTANT(含Tool) 之间
 *
 * 某些提供商（如 deepseek）要求 USER 之后紧跟带工具的 ASSISTANT，
 * 在两者之间插入消息会导致报错或破坏推理连续性。
 */
internal fun findSafeInsertIndex(messages: List<UIMessage>, targetIndex: Int): Int {
    var index = targetIndex.coerceIn(0, messages.size)

    // 向前查找，直到找到一个安全的位置
    while (index > 0) {
        val prevMessage = messages.getOrNull(index - 1)
        val currentMessage = messages.getOrNull(index)

        // 不能插入到 USER → ASSISTANT(含Tool) 之间
        val isPrevUser = prevMessage?.role == MessageRole.USER
        val isCurrentAssistantWithTools = currentMessage?.role == MessageRole.ASSISTANT &&
            currentMessage.getTools().isNotEmpty()

        if (isPrevUser && isCurrentAssistantWithTools) {
            index--
        } else {
            break
        }
    }

    return index
}
