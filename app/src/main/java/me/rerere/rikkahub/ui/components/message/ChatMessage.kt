package me.rerere.rikkahub.ui.components.message

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessageAnnotation
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.isEmptyUIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.MessageSquareQuote
import me.rerere.hugeicons.stroke.MusicNote03
import me.rerere.hugeicons.stroke.Video01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import me.rerere.rikkahub.data.ai.transformers.quotedText
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.replaceRegexes
import me.rerere.rikkahub.enhancement.cards.AssistantHtmlCardMode
import me.rerere.rikkahub.enhancement.cards.CardRenderConfig
import me.rerere.rikkahub.enhancement.cards.HtmlCardSplitter
import me.rerere.rikkahub.enhancement.cards.LocalCardRuntime
import me.rerere.rikkahub.enhancement.cards.MessagePiece
import me.rerere.rikkahub.enhancement.cards.resolveHtmlCards
import me.rerere.rikkahub.enhancement.extensions.ExtensionMessageRenderer
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionRenderResult
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentSnapshotBar
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.richtext.SelectableContent
import me.rerere.rikkahub.ui.components.richtext.ZoomableAsyncImage
import me.rerere.rikkahub.ui.components.richtext.buildMarkdownPreviewHtml
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalWorkspaceId
import me.rerere.rikkahub.ui.pages.chat.LocalChatRecompositionObserver
import me.rerere.rikkahub.ui.theme.LocalChatBubbleColors
import me.rerere.rikkahub.ui.theme.effectiveBubbleContainerColor
import me.rerere.rikkahub.ui.theme.readableBubbleContentColor
import me.rerere.rikkahub.ui.theme.LocalChatFontFamily
import me.rerere.rikkahub.ui.theme.rememberChatFontFamily
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.urlDecode
import me.rerere.ui.charts.ChartCard
import me.rerere.ui.charts.ChartSpec
import me.rerere.ui.webview.WebViewContentCache
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

internal data class StreamingExtensionSnapshot(
    val input: String,
    val result: ExtensionRenderResult,
    val streaming: Boolean,
    val source: String = input,
    val imageUrls: Set<String> = emptySet(),
) {
    fun imageUrlsFor(text: String): Set<String> =
        if (text == source || (streaming && text.startsWith(source))) imageUrls else emptySet()

    private val unchangedProseTail = result.transformed && hasUnchangedProseTail(input, result.text)

    fun canPreview(text: String): Boolean {
        if (!text.startsWith(input)) return false
        if (!result.transformed) return true
        if (!unchangedProseTail) return false
        for (index in input.length until text.length) {
            when (text[index]) {
                '\n', '\r', '<', '[', '`', '~', '&' -> return false
            }
        }
        return true
    }
}

private fun hasUnchangedProseTail(input: String, output: String): Boolean {
    if ('\n' !in input || '\n' !in output) return false
    val tail = output.substringAfterLast('\n')
    val trimmed = tail.trimStart()
    return tail.isNotEmpty() && input.substringAfterLast('\n') == tail &&
        !trimmed.startsWith("```") && !trimmed.startsWith("~~~") && !trimmed.startsWith(">") &&
        '<' !in tail && '[' !in tail && '&' !in tail
}

internal fun resolveStreamingExtensionResult(
    regexedText: String,
    rendered: StreamingExtensionSnapshot?,
    loading: Boolean,
): ExtensionRenderResult {
    if (rendered == null) return ExtensionRenderResult(regexedText, transformed = false)
    if (rendered.input == regexedText) return rendered.result
    if (!loading && !rendered.streaming) return ExtensionRenderResult(regexedText, transformed = false)
    if (!rendered.canPreview(regexedText)) return rendered.result
    if (!rendered.result.transformed) return ExtensionRenderResult(regexedText, transformed = false)
    return rendered.result.copy(text = rendered.result.text + regexedText.substring(rendered.input.length))
}

internal suspend fun <T : Any> collectStreamingExtensionInputs(
    latestInput: () -> T,
    renderMutex: Mutex,
    render: suspend (T) -> Unit,
) {
    // Deduplicate only within this effect. The final render must run even for identical text.
    var lastRendered: T? = null
    snapshotFlow { latestInput() }.conflate().collect {
        renderMutex.withLock {
            // A newer input may have arrived while waiting for the previous render.
            val input = latestInput()
            if (input == lastRendered) return@withLock
            render(input)
            lastRendered = input
        }
    }
}

internal fun previousAssistantImageUrls(nodes: List<MessageNode>): Set<String> = buildSet {
    for (node in nodes) {
        val message = node.messages.getOrNull(node.selectIndex) ?: continue
        if (message.role != MessageRole.ASSISTANT) continue
        for (part in message.parts) {
            if (part is UIMessagePart.Text) addAll(ExtensionMessageRenderer.originalCardImageUrls(part.text))
        }
    }
}

internal fun conversationAssistantImageUrls(
    nodes: List<MessageNode>,
    lastNodeStreaming: Boolean = false,
    streamingMessageId: Uuid? = null,
): Set<String> = buildSet {
    for ((index, node) in nodes.withIndex()) {
        val message = node.messages.getOrNull(node.selectIndex) ?: continue
        if (message.role != MessageRole.ASSISTANT) continue
        val streaming = (lastNodeStreaming && index == nodes.lastIndex) || message.id == streamingMessageId
        for (part in message.parts) {
            if (part is UIMessagePart.Text) {
                addAll(ExtensionMessageRenderer.originalCardImageUrls(part.text, streaming = streaming))
            }
        }
    }
}

internal class AssistantImageUrlCache(
    private val scan: (String, Boolean) -> Set<String> = ExtensionMessageRenderer::originalCardImageUrls,
) {
    private data class Entry(val textParts: List<String>, val urls: Set<String>)

    private val completed = mutableMapOf<Uuid, Entry>()
    private val mutex = Mutex()

    suspend fun urls(
        nodes: List<MessageNode>,
        lastNodeStreaming: Boolean,
        streamingMessageId: Uuid?,
    ): Set<String> = mutex.withLock {
        val selectedIds = mutableSetOf<Uuid>()
        val urls = buildSet {
            for ((index, node) in nodes.withIndex()) {
                currentCoroutineContext().ensureActive()
                val message = node.messages.getOrNull(node.selectIndex) ?: continue
                if (message.role != MessageRole.ASSISTANT) continue
                val streaming = (lastNodeStreaming && index == nodes.lastIndex) || message.id == streamingMessageId
                val textParts = message.parts.mapNotNull { (it as? UIMessagePart.Text)?.text }
                if (streaming) {
                    textParts.forEach { addAll(scan(it, true)) }
                } else {
                    selectedIds.add(message.id)
                    val entry = completed[message.id]?.takeIf { it.textParts == textParts }
                        ?: Entry(textParts, textParts.flatMapTo(mutableSetOf()) { scan(it, false) })
                    completed[message.id] = entry
                    addAll(entry.urls)
                }
            }
        }
        completed.keys.retainAll(selectedIds)
        urls
    }
}

internal fun resolveStreamingCardRenderConfig(
    role: MessageRole,
    loading: Boolean,
    cardConfig: CardRenderConfig?,
    extensionsEnabled: Boolean = false,
    transformed: Boolean = false,
    imageUrls: Set<String> = emptySet(),
): CardRenderConfig? = when {
    role != MessageRole.ASSISTANT && loading -> null
    transformed || (role == MessageRole.ASSISTANT && extensionsEnabled) -> cardConfig?.copy(
        allowExternalResources = false,
        allowedImageUrls = if (role == MessageRole.ASSISTANT && cardConfig.enabled && cardConfig.allowExternalResources) {
            imageUrls
        } else {
            emptySet()
        },
    )
    else -> cardConfig
}

@Composable
fun ChatMessage(
    node: MessageNode,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    model: Model? = null,
    assistant: Assistant? = null,
    firstMessage: Boolean = false,
    lastMessage: Boolean = false,
    onFork: () -> Unit,
    onRegenerate: () -> Unit,
    onEdit: () -> Unit,
    onMultiSelect: (() -> Unit)? = null,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onUpdate: (MessageNode) -> Unit,
    isFavorite: Boolean = false,
    onToggleFavorite: (() -> Unit)? = null,
    onTranslate: ((UIMessage, Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    conversationId: String = "",
    messageDepth: Int = 0,
    onQuoteText: ((String) -> Unit)? = null,
    previousMessageNodes: List<MessageNode> = emptyList(),
    conversationImageUrls: Set<String>? = null,
) {
    LocalChatRecompositionObserver.current?.invoke("ChatMessage:${node.id}")
    val message = node.messages[node.selectIndex]
    // 文件选择器属于消息节点，切换回复分支时仍需接收原来的保存结果。
    val saveWorkspaceFile = if (node.messages.any { branch ->
        branch.parts.any { it is UIMessagePart.Tool && it.toolName == WORKSPACE_PRESENT_FILE_TOOL_NAME }
    }) {
        rememberWorkspaceFileSaver()
    } else {
        null
    }
    if (message.isContextCheckpoint) {
        ChatMessageContextCheckpoint(
            message = message,
            hasEarlierMessages = !firstMessage,
            onEdit = onEdit,
            onDelete = onDelete,
            modifier = modifier,
        )
        return
    }
    // 助手消息在第一个 token 之前也可能只有 Notice，那时要走下面的流程才有加载状态和操作栏
    if (message.role == MessageRole.USER && message.isNoticeOnly) {
        ChatMessageNotices(
            message = message,
            // 回复失败时这是最后一个节点，没有助手消息可以点重新生成
            onRetry = onRegenerate.takeIf { lastMessage && !loading },
            onDelete = onDelete,
            modifier = modifier,
        )
        return
    }
    val settings = LocalSettings.current.displaySetting
    val chatFontFamily = LocalChatFontFamily.current ?: rememberChatFontFamily(settings)
    val textStyle = LocalTextStyle.current.copy(
        fontSize = LocalTextStyle.current.fontSize * settings.fontSizeRatio,
        lineHeight = LocalTextStyle.current.lineHeight * settings.fontSizeRatio,
        fontFamily = chatFontFamily
    )
    var showActionsSheet by remember { mutableStateOf(false) }
    var showSelectCopySheet by remember { mutableStateOf(false) }
    val navController = LocalNavController.current
    val context = LocalContext.current
    val colorScheme = MaterialTheme.colorScheme
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (message.role == MessageRole.USER) Alignment.End else Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (!message.parts.isEmptyUIMessage()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                ChatMessageAssistantAvatar(
                    message = message,
                    model = model,
                    assistant = assistant,
                    loading = loading,
                    modifier = Modifier.weight(1f)
                )
                ChatMessageUserAvatar(
                    message = message,
                    avatar = settings.userAvatar,
                    nickname = settings.userNickname,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        val workspaceId = assistant?.workspaceId?.toString()
        CompositionLocalProvider(
            LocalTextStyle provides textStyle,
            LocalWorkspaceId provides workspaceId,
            LocalUriHandler provides rememberWorkspaceUriHandler(workspaceId),
        ) {
            MessagePartsBlock(
                assistant = assistant,
                role = message.role,
                parts = message.parts,
                annotations = message.annotations,
                loading = loading,
                model = model,
                onToolApproval = onToolApproval,
                onToolAnswer = onToolAnswer,
                onUserMessageClick = if (message.role == MessageRole.USER) onEdit else null,
                onQuoteText = onQuoteText,
                cardMessageKey = if (conversationId.isEmpty()) "" else "$conversationId:${node.id}:${message.id}",
                messageDepth = messageDepth,
                workspaceFileMessageKey = message.id.toString(),
                previousMessageNodes = previousMessageNodes,
                conversationImageUrls = conversationImageUrls,
                onSaveWorkspaceFile = saveWorkspaceFile,
            )

            message.translation?.let { translation ->
                CollapsibleTranslationText(
                    content = translation,
                    onClickCitation = {}
                )
            }
        }

        // 卡片模式下每次调用的详情都有对应的还原入口。
        if (!loading && settings.chainOfThoughtStyle == ChainOfThoughtStyle.TEXT) {
            SettingsAgentSnapshotBar(message = message)
        }

        val showActions = if (lastMessage) {
            !loading
        } else {
            message.parts.isEmptyUIMessage().not()
        }

        val motionScheme = MaterialTheme.motionScheme
        AnimatedVisibility(
            visible = showActions,
            enter = slideInVertically(motionScheme.defaultSpatialSpec()) { it / 2 } +
                fadeIn(motionScheme.defaultEffectsSpec()),
            exit = slideOutVertically(motionScheme.fastSpatialSpec()) { it / 2 } +
                fadeOut(motionScheme.fastEffectsSpec())
        ) {
            Column(
                modifier = Modifier.animateContentSize()
            ) {
                ChatMessageActionButtons(
                    message = message,
                    onRegenerate = onRegenerate,
                    node = node,
                    onUpdate = onUpdate,
                    onOpenActionSheet = {
                        showActionsSheet = true
                    },
                    onTranslate = onTranslate,
                    onClearTranslation = onClearTranslation
                )
            }
        }

        EditedFilesList(
            parts = message.parts,
            assistant = assistant,
        )

        ProvideTextStyle(textStyle) {
            ChatMessageNerdLine(message = message)
        }

    }
    if (showActionsSheet) {
        val quote = if (message.role == MessageRole.ASSISTANT && !loading && onQuoteText != null) {
            message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n\n") {
                it.text.replaceRegexes(
                    assistant = assistant,
                    scope = AssistantAffectScope.ASSISTANT,
                    visual = true,
                    messageDepth = messageDepth,
                )
            }.takeIf { it.isNotBlank() }
        } else {
            null
        }
        ChatMessageActionsSheet(
            message = message,
            onQuote = if (quote != null && onQuoteText != null) ({ onQuoteText(quote) }) else null,
            onEdit = onEdit,
            onDelete = onDelete,
            onMultiSelect = onMultiSelect,
            onShare = onShare,
            onFork = onFork,
            model = model,
            onSelectAndCopy = {
                showSelectCopySheet = true
            },
            isFavorite = isFavorite,
            onToggleFavorite = onToggleFavorite,
            onWebViewPreview = {
                val textContent = message.parts
                    .filterIsInstance<UIMessagePart.Text>()
                    .joinToString("\n\n") { it.text }
                    .trim()
                if (textContent.isNotBlank()) {
                    val htmlContent = buildMarkdownPreviewHtml(
                        context = context,
                        markdown = textContent,
                        colorScheme = colorScheme
                    )
                    val contentId = WebViewContentCache.store(context.cacheDir, htmlContent)
                    navController.navigate(Screen.WebView(contentId = contentId))
                }
            },
            onDismissRequest = {
                showActionsSheet = false
            }
        )
    }

    if (showSelectCopySheet) {
        ChatMessageCopySheet(
            message = message,
            onDismissRequest = {
                showSelectCopySheet = false
            }
        )
    }
}

// 思考链折叠时默认保留的尾部步骤数
private const val COLLAPSED_VISIBLE_STEPS = 2

@OptIn(FlowPreview::class)
@Composable
private fun MessagePartsBlock(
    assistant: Assistant?,
    role: MessageRole,
    model: Model?,
    parts: List<UIMessagePart>,
    annotations: List<UIMessageAnnotation>,
    loading: Boolean,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onUserMessageClick: (() -> Unit)? = null,
    onQuoteText: ((String) -> Unit)? = null,
    cardMessageKey: String,
    messageDepth: Int,
    workspaceFileMessageKey: String,
    previousMessageNodes: List<MessageNode>,
    conversationImageUrls: Set<String>?,
    onSaveWorkspaceFile: ((WorkspacePresentedFile, () -> Unit) -> Unit)?,
) {
    val context = LocalContext.current
    // 消息输出HapticFeedback
    val hapticFeedback = LocalHapticFeedback.current
    val settings = LocalSettings.current
    val bubbleColors = LocalChatBubbleColors.current
    val pageColor = MaterialTheme.colorScheme.background
    fun highlightBackground(bubble: Color): Color? {
        if (bubble.alpha == 1f) return bubble
        // 图片和渐变在每一行下方的亮度都不同，无法由主题色推断，保留原高亮色。
        if (assistant != null && (assistant.useGradientBackground ||
                (assistant.background != null && assistant.backgroundOpacity > 0f))
        ) return null
        return bubble.compositeOver(pageColor)
    }

    val cardConfig = settings.displaySetting.resolveHtmlCards(assistant?.htmlCardMode ?: AssistantHtmlCardMode.FOLLOW_GLOBAL)
        .takeIf { cardMessageKey.isNotEmpty() }
    val allowCardImages = cardConfig?.enabled == true && cardConfig.allowExternalResources
    val imageHistory = remember(cardMessageKey, allowCardImages, previousMessageNodes, conversationImageUrls) {
        lazy {
            if (allowCardImages) conversationImageUrls ?: previousAssistantImageUrls(previousMessageNodes)
            else emptySet()
        }
    }
    val enableTextHighlight = settings.displaySetting.textHighlightConfig.isActiveInChat(
        inConversation = cardMessageKey.isNotEmpty(),
        assistantId = assistant?.id?.toString(),
    )
    val partsState by rememberUpdatedState(parts)

    val handleClickCitation: (String) -> Unit = remember {
        handler@{ citationId ->
            partsState.forEach { part ->
                if (part is UIMessagePart.Tool && part.toolName == "search_web" && part.isExecuted) {
                    val outputText = part.output.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                    val items =
                        runCatching { JsonInstant.parseToJsonElement(outputText).jsonObject["items"]?.jsonArray }.getOrNull()
                            ?: return@forEach
                    items.forEach { item ->
                        val id = item.jsonObject["id"]?.jsonPrimitive?.content ?: return@forEach
                        val url = item.jsonObject["url"]?.jsonPrimitive?.content ?: return@forEach
                        if (citationId == id) {
                            context.openUrl(url)
                            return@handler
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(settings.displaySetting) {
        snapshotFlow { partsState }
            .debounce(50.milliseconds)
            .collect { parts ->
                if (parts.isNotEmpty() && loading && settings.displaySetting.enableMessageGenerationHapticEffect) {
                    hapticFeedback.performHapticFeedback(HapticFeedbackType.KeyboardTap)
                }
            }
    }

    // Render parts in original order (group thinking/tool as chain-of-thought)
    val groupedParts = remember(parts) { parts.groupMessageParts() }
    val cardRuntime = LocalCardRuntime.current
    if (cardMessageKey.isNotEmpty() && cardRuntime != null) {
        val activeTextPartKeys = remember(cardMessageKey, groupedParts, role) {
            buildSet {
                groupedParts.forEach { block ->
                    if (block is MessagePartBlock.ContentBlock) {
                        val textPart = block.part as? UIMessagePart.Text
                        if (textPart != null && (role != MessageRole.USER || textPart.text.isNotBlank())) {
                            add("$cardMessageKey:${block.index}")
                        }
                    }
                }
            }
        }
        LaunchedEffect(cardRuntime, cardMessageKey, activeTextPartKeys) {
            cardRuntime.pruneRemovedMessageParts(cardMessageKey, activeTextPartKeys)
        }
    }
    groupedParts.fastForEach { block ->
        when (block) {
            is MessagePartBlock.ThinkingBlock -> {
                if (block.steps.isNotEmpty()) {
                    val chainOfThoughtStyle = settings.displaySetting.chainOfThoughtStyle
                    val displayItems = remember(block.steps, chainOfThoughtStyle) {
                        groupThinkingDisplayItems(block.steps, chainOfThoughtStyle)
                    }
                    val isReasoningOnlyBlock = block.steps.fastAll { it is ThinkingStep.ReasoningStep }
                    // 等待审批的工具不能折叠起来，否则用户看不到审批按钮，这一轮会一直卡在等待审批
                    val firstPendingIndex = displayItems.indexOfFirst { item ->
                        item is ThinkingDisplayItem.Single &&
                            item.step is ThinkingStep.ToolStep &&
                            item.step.tool.isPending
                    }
                    val pendingStepCount = if (firstPendingIndex == -1) 0 else displayItems.size - firstPendingIndex
                    // 只有一个可见步骤时摘要和步骤本身说的是同一件事，直接显示步骤，省得点两次
                    val isSingleStep = displayItems.size == 1
                    // 文本样式默认整组收成一行摘要，只露出等待审批的步骤
                    val collapsedVisibleCount = when (chainOfThoughtStyle) {
                        ChainOfThoughtStyle.CARD -> maxOf(COLLAPSED_VISIBLE_STEPS, pendingStepCount)
                        ChainOfThoughtStyle.TEXT -> if (isSingleStep) 1 else pendingStepCount
                    }
                    var cotExpanded by remember { mutableStateOf(false) }
                    ChainOfThought(
                        modifier = Modifier.animateContentSize(),
                        steps = displayItems,
                        collapsedVisibleCount = collapsedVisibleCount,
                        collapsedAdaptiveWidth = isReasoningOnlyBlock,
                        style = chainOfThoughtStyle,
                        expanded = cotExpanded,
                        onExpandedChange = { cotExpanded = it },
                        collapsedSummary = if (isSingleStep) {
                            null
                        } else {
                            { ThinkingStepsSummary(steps = block.steps, loading = loading, assistant = assistant) }
                        },
                        cardColors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = settings.displaySetting.bubbleOpacity),
                        ),
                    ) { item ->
                        when (item) {
                            is ThinkingDisplayItem.SafeReadGroup -> {
                                val firstId = item.tools.firstOrNull()?.toolCallId.orEmpty()
                                key("read_group:${item.toolName}:${firstId.ifBlank { item.hashCode().toString() }}") {
                                    ChatMessageSafeReadGroupStep(
                                        toolName = item.toolName,
                                        tools = item.tools,
                                        assistant = assistant,
                                    )
                                }
                            }

                            is ThinkingDisplayItem.Single -> when (val step = item.step) {
                                is ThinkingStep.ReasoningStep -> {
                                    key(step.reasoning.createdAt) {
                                        ChatMessageReasoningStep(
                                            reasoning = step.reasoning,
                                            model = model,
                                            assistant = assistant,
                                            collapsedAdaptiveWidth = isReasoningOnlyBlock,
                                            messageDepth = messageDepth,
                                            onQuoteText = onQuoteText,
                                        )
                                    }
                                }

                                is ThinkingStep.ToolStep -> {
                                    key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                        ChatMessageToolStep(
                                            tool = step.tool,
                                            loading = loading && !step.tool.isExecuted,
                                            assistant = assistant,
                                            onToolApproval = onToolApproval,
                                            onToolAnswer = onToolAnswer,
                                        )
                                    }
                                }

                                is ThinkingStep.ServerToolStep -> {
                                    key(step.tool.toolCallId.ifBlank { step.hashCode().toString() }) {
                                        ChatMessageServerToolStep(tool = step.tool)
                                    }
                                }

                                is ThinkingStep.NoticeStep -> ChatMessageNoticeStep(notice = step.notice)
                            }
                        }
                    }
                }
            }

            is MessagePartBlock.ChartBlock -> key(block.index) {
                val spec = remember(block.tool.input) { ChartSpec.fromJson(block.tool.inputAsJson()) }
                spec?.let { ChartCard(spec = it) }
            }

            is MessagePartBlock.WorkspaceFileBlock -> key(workspaceFileMessageKey, block.index) {
                WorkspaceFileCard(tool = block.tool, onSave = checkNotNull(onSaveWorkspaceFile))
            }

            is MessagePartBlock.ContentBlock -> key(block.index) {
                when (val part = block.part) {
                    is UIMessagePart.Text -> {
                        // 只有正在生成的最后一段文字可能停在没写完的语法上
                        val streamingText = loading && block.index == parts.lastIndex
                        val cardKey = "$cardMessageKey:${block.index}"
                        val textContent = @Composable {
                            if (role == MessageRole.USER) {
                                val renderConfig = resolveStreamingCardRenderConfig(role, loading, cardConfig)
                                val customContainer = bubbleColors.userContainer
                                val container = customContainer ?: MaterialTheme.colorScheme.primaryContainer
                                val opacity = settings.displaySetting.bubbleOpacity
                                val bubbleColor = effectiveBubbleContainerColor(container, opacity)
                                val contentColor = if (customContainer != null) {
                                    readableBubbleContentColor(
                                        container = customContainer,
                                        background = MaterialTheme.colorScheme.background,
                                        opacity = opacity,
                                    )
                                } else {
                                    contentColorFor(container)
                                }
                                ChatMessageBubble(
                                    role = role,
                                    color = bubbleColor,
                                    contentColor = contentColor,
                                    onClick = { onUserMessageClick?.invoke() },
                                    // 用户气泡不占满整行，和助手的回复错开；启用 HTML 卡片时避免 animateContentSize 与 AndroidView 布局冲突
                                    modifier = if (renderConfig?.enabled == true) {
                                        Modifier.padding(start = 24.dp)
                                    } else {
                                        Modifier
                                            .padding(start = 24.dp)
                                            .animateContentSize()
                                    },
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        part.quotedText()?.let { quote ->
                                            val textColor = LocalContentColor.current
                                            ChatQuotePreview(
                                                text = quote,
                                                containerColor = textColor.copy(alpha = 0.10f),
                                                contentColor = textColor,
                                                maxLines = 3,
                                            )
                                        }
                                        if (part.text.isNotBlank()) {
                                            val regexedText = remember(part.text, assistant?.regexes, messageDepth) {
                                                part.text.replaceRegexes(
                                                    assistant = assistant,
                                                    scope = AssistantAffectScope.USER,
                                                    visual = true,
                                                    messageDepth = messageDepth,
                                                )
                                            }
                                            MarkdownBlock(
                                                content = regexedText,
                                                onClickCitation = handleClickCitation,
                                                cardMessageKey = cardKey,
                                                cardRenderConfig = renderConfig,
                                                cardMessageDepth = messageDepth,
                                                enableTextHighlight = enableTextHighlight,
                                                bubbleBackground = highlightBackground(bubbleColor),
                                            )
                                        }
                                    }
                                }
                            } else {
                                val regexedText = remember(part.text, assistant?.regexes, messageDepth) {
                                    part.text.replaceRegexes(
                                        assistant = assistant,
                                        scope = AssistantAffectScope.ASSISTANT,
                                        visual = true,
                                        messageDepth = messageDepth,
                                    )
                                }
                                val extensionIds = assistant?.enabledExtensionIds.orEmpty()
                                val extensionsEnabled = role == MessageRole.ASSISTANT && extensionIds.isNotEmpty()
                                val rendered = if (extensionsEnabled) {
                                    val repository = remember(context) { ExtensionRepository.forContext(context) }
                                    val installed by repository.extensionsFlow.collectAsState()
                                    val revision by ExtensionMessageRenderer.revisionFlow.collectAsState()
                                    val renderConversationId = cardMessageKey.substringBefore(':').takeIf { it.isNotEmpty() }
                                    val renderAssistantId = assistant?.id?.toString()
                                    var snapshot by remember(
                                        cardKey, repository, extensionIds, renderConversationId, renderAssistantId,
                                    ) { mutableStateOf<StreamingExtensionSnapshot?>(null) }
                                    val latestInput by rememberUpdatedState(regexedText to part.text)
                                    // A cancelled streaming script may still be unwinding when the final render starts.
                                    val renderMutex = remember(cardKey) { Mutex() }
                                    LaunchedEffect(
                                        cardKey, repository, installed, extensionIds, revision, messageDepth,
                                        renderConversationId, renderAssistantId, loading, allowCardImages, imageHistory,
                                    ) {
                                        val (historyUrls, extensionImageUrls) = withContext(Dispatchers.Default) {
                                            if (allowCardImages) {
                                                imageHistory.value to repository.authorizedCardImageUrlsByExtension(
                                                    extensionIds, renderConversationId,
                                                )
                                            } else {
                                                emptySet<String>() to emptyMap()
                                            }
                                        }
                                        collectStreamingExtensionInputs({ latestInput }, renderMutex) { (input, source) ->
                                            snapshot = withContext(Dispatchers.Default) {
                                                val (result, grantedUrls) = ExtensionMessageRenderer.renderWithImageGrants(
                                                    repository, extensionIds, input, messageDepth, "assistant",
                                                    conversationId = renderConversationId,
                                                    assistantId = renderAssistantId,
                                                    streaming = loading,
                                                    previousImageUrls = historyUrls,
                                                    extensionImageUrls = extensionImageUrls,
                                                )
                                                val urls = if (allowCardImages) {
                                                    ExtensionMessageRenderer.cardImageUrls(source, result.text, historyUrls, loading) +
                                                        grantedUrls
                                                } else {
                                                    emptySet()
                                                }
                                                StreamingExtensionSnapshot(input, result, loading, source, urls)
                                            }
                                        }
                                    }
                                    snapshot
                                } else {
                                    null
                                }
                                val renderResult = resolveStreamingExtensionResult(regexedText, rendered, loading)
                                val content = renderResult.text
                                val assistantRenderConfig = resolveStreamingCardRenderConfig(
                                    role,
                                    loading,
                                    cardConfig,
                                    extensionsEnabled = extensionsEnabled,
                                    transformed = renderResult.transformed,
                                    imageUrls = rendered?.imageUrlsFor(part.text).orEmpty(),
                                )
                                val cardPieces = remember(content, loading, assistantRenderConfig) {
                                    if (assistantRenderConfig?.enabled == true) {
                                        HtmlCardSplitter.split(content, assistantRenderConfig.autoRenderFencedHtml, streaming = loading)
                                    } else {
                                        null
                                    }
                                }
                                val hasHtmlCards = cardPieces?.any { it is MessagePiece.HtmlCard } == true
                                if (settings.displaySetting.showAssistantBubble) {
                                    val customContainer = bubbleColors.assistantContainer
                                    val container = customContainer
                                        ?: MaterialTheme.colorScheme.surfaceContainerHigh
                                    val opacity = settings.displaySetting.bubbleOpacity
                                    val bubbleColor = effectiveBubbleContainerColor(container, opacity)
                                    val bubbleBackground = if (role == MessageRole.ASSISTANT) {
                                        highlightBackground(bubbleColor)
                                    } else {
                                        null
                                    }
                                    val assistantContentColor = if (customContainer != null) {
                                        readableBubbleContentColor(
                                            container = customContainer,
                                            background = MaterialTheme.colorScheme.background,
                                            opacity = opacity,
                                        )
                                    } else {
                                        contentColorFor(container)
                                    }
                                    val splitByParagraph = settings.displaySetting.splitAssistantBubbleByParagraph
                                    // 拆成多个气泡只影响显示，消息本身还是一条
                                    val paragraphs = remember(content, splitByParagraph, hasHtmlCards) {
                                        if (splitByParagraph && !hasHtmlCards) {
                                            splitMarkdownParagraphs(content).ifEmpty { listOf(content) }
                                        } else {
                                            listOf(content)
                                        }
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        paragraphs.fastForEachIndexed { index, paragraph ->
                                            key(index) {
                                                ChatMessageBubble(
                                                    role = role,
                                                    color = bubbleColor,
                                                    contentColor = assistantContentColor,
                                                    modifier = if (assistantRenderConfig?.enabled == true || hasHtmlCards) {
                                                        Modifier
                                                    } else {
                                                        Modifier.animateContentSize()
                                                    },
                                                ) {
                                                    val canQuote = onQuoteText != null && !loading &&
                                                        paragraphs.size > 1 && paragraph.isNotBlank()
                                                    Row(verticalAlignment = Alignment.Top) {
                                                        MarkdownBlock(
                                                            content = paragraph,
                                                            modifier = if (canQuote) Modifier.weight(1f, fill = false) else Modifier,
                                                            streaming = streamingText && index == paragraphs.lastIndex,
                                                            onClickCitation = handleClickCitation,
                                                            cardMessageKey = cardKey.takeIf { index == 0 }.orEmpty(),
                                                            cardRenderConfig = assistantRenderConfig.takeIf { hasHtmlCards },
                                                            cardPieces = cardPieces.takeIf { hasHtmlCards },
                                                            cardMessageDepth = messageDepth,
                                                            enableTextHighlight = enableTextHighlight,
                                                            bubbleBackground = bubbleBackground,
                                                        )
                                                        if (canQuote) {
                                                            IconButton(onClick = { onQuoteText(paragraph) }) {
                                                                Icon(
                                                                    imageVector = HugeIcons.MessageSquareQuote,
                                                                    contentDescription = stringResource(R.string.chat_message_quote),
                                                                    modifier = Modifier.size(18.dp),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    MarkdownBlock(
                                        content = content,
                                        streaming = streamingText,
                                        onClickCitation = handleClickCitation,
                                        cardMessageKey = cardKey,
                                        cardRenderConfig = assistantRenderConfig,
                                        cardPieces = cardPieces,
                                        cardMessageDepth = messageDepth,
                                        enableTextHighlight = enableTextHighlight,
                                        modifier = if (assistantRenderConfig?.enabled == true || hasHtmlCards) {
                                            Modifier
                                        } else {
                                            Modifier.animateContentSize()
                                        }
                                    )
                                }
                            }
                        }

                        // Markdown 由 BetterText 渲染，要用它自己的选择容器；生成中也可以选择
                        SelectableContent(onQuoteSelection = onQuoteText) {
                            textContent()
                        }
                    }

                    is UIMessagePart.Video -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.Video01,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Audio -> {
                        ChatMessageMediaTile(
                            icon = HugeIcons.MusicNote03,
                            onClick = { context.openLocalFile(part.url) },
                        )
                    }

                    is UIMessagePart.Image -> {
                        val isImageLoading =
                            part.url.isBlank() || part.url.matches(Regex("^data:image/[^;]*;base64,\\s*$"))
                        if (isImageLoading) {
                            Box(
                                modifier = Modifier
                                    .size(72.dp)
                                    .clip(MaterialTheme.shapes.large)
                                    .background(MaterialTheme.colorScheme.surfaceVariant)
                                    .shimmer(isLoading = true)
                            )
                        } else {
                            ZoomableAsyncImage(
                                model = part.url,
                                contentDescription = null,
                                modifier = Modifier
                                    .clip(MaterialTheme.shapes.large)
                                    .height(72.dp)
                            )
                        }
                    }

                    is UIMessagePart.Document -> {
                        ChatMessageFileChip(
                            text = part.fileName,
                            onClick = { context.openLocalFile(part.url) },
                            icon = {
                                when (part.mime) {
                                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.docx),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    "application/pdf" -> {
                                        Icon(
                                            painter = painterResource(R.drawable.pdf),
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }

                                    else -> {
                                        Icon(
                                            imageVector = HugeIcons.File02,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                            },
                        )
                    }

                    else -> {
                        // Skip unknown part types (e.g., deprecated ToolCall, ToolResult, Search)
                    }
                }
            }
        }
    }

    // Annotations (always rendered at the end)
    if (annotations.isNotEmpty()) {
        ChatMessageCitations(annotations = annotations)
    }
}

private val BubbleCorner = 24.dp
private val BubbleTailCorner = 6.dp
private val BubblePressedCorner = 12.dp

/**
 * 消息气泡：大圆角，靠头像一侧的顶角收紧；可点击时按下其余圆角也跟着收紧
 */
@Composable
private fun ChatMessageBubble(
    role: MessageRole,
    color: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressProgress by animatePressProgress(interactionSource)
    val corner = lerp(BubbleCorner, BubblePressedCorner, pressProgress)
    val shape = if (role == MessageRole.USER) {
        RoundedCornerShape(topStart = corner, topEnd = BubbleTailCorner, bottomEnd = corner, bottomStart = corner)
    } else {
        RoundedCornerShape(topStart = BubbleTailCorner, topEnd = corner, bottomEnd = corner, bottomStart = corner)
    }
    Box(
        modifier = modifier
            .clipDrawing(shape)
            .background(color)
            .then(
                if (onClick != null) {
                    Modifier.clickable(interactionSource = interactionSource, indication = ripple(), onClick = onClick)
                } else {
                    Modifier
                },
            )
            // MarkdownBlock 自带 4dp 的水平内边距
            .padding(horizontal = 10.dp, vertical = 10.dp),
    ) {
        CompositionLocalProvider(LocalContentColor provides contentColor) { content() }
    }
}

@Composable
internal fun ChatQuotePreview(
    text: String,
    containerColor: Color,
    contentColor: Color,
    maxLines: Int,
    modifier: Modifier = Modifier,
    onDismiss: (() -> Unit)? = null,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .height(IntrinsicSize.Min)
                .padding(end = if (onDismiss == null) 10.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VerticalDivider(
                modifier = Modifier.fillMaxHeight(),
                thickness = 3.dp,
                color = contentColor.copy(alpha = 0.6f),
            )
            Column(
                Modifier
                    .weight(1f, fill = onDismiss != null)
                    .padding(start = 10.dp, top = 6.dp, bottom = 6.dp),
            ) {
                if (onDismiss != null) {
                    Text(
                        text = stringResource(R.string.chat_message_quote),
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = maxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(HugeIcons.Cancel01, contentDescription = stringResource(R.string.chat_message_remove_quote))
                }
            }
        }
    }
}

/**
 * 只裁剪绘制内容，不像 [clip] 那样把形状设成图层轮廓。
 *
 * 四个角半径不同时图层轮廓是 Path，Compose 判断触摸点是否落在轮廓内时用 Path 求交，
 * 坐标超过 8192px 后 float 精度不够，求交结果为空，长消息下半部分（例如展开的长代码块）就收不到触摸了。
 */
private fun Modifier.clipDrawing(shape: Shape): Modifier = drawWithCache {
    val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
    onDrawWithContent {
        clipPath(path) { this@onDrawWithContent.drawContent() }
    }
}

@Composable
private fun ChatMessageCitations(annotations: List<UIMessageAnnotation>) {
    var expand by remember { mutableStateOf(false) }
    val urls = remember(annotations) {
        annotations.map { annotation ->
            when (annotation) {
                is UIMessageAnnotation.UrlCitation -> annotation.url
            }
        }
    }
    Column(
        modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec()),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ChatMessageFileChip(
            text = stringResource(R.string.citations_count, annotations.size),
            onClick = { expand = !expand },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            icon = { FaviconRow(urls = urls, size = 18.dp) },
        )
        if (expand) {
            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                ProvideTextStyle(
                    MaterialTheme.typography.labelMedium.copy(
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        annotations.fastForEachIndexed { index, annotation ->
                            when (annotation) {
                                is UIMessageAnnotation.UrlCitation -> {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Favicon(annotation.url, modifier = Modifier.size(20.dp))
                                        Text(
                                            text = buildAnnotatedString {
                                                append("${index + 1}. ")
                                                withLink(LinkAnnotation.Url(annotation.url)) {
                                                    append(annotation.title.urlDecode())
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
