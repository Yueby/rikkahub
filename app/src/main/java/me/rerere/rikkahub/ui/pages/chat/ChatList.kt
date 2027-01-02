package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import me.rerere.rikkahub.enhancement.cards.HtmlCardHost
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDownIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalScrollCaptureInProgress
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.getAssistantById
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.model.withConversation
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.ui.components.message.ChatMessage
import me.rerere.rikkahub.ui.components.message.AssistantImageUrlCache
import me.rerere.rikkahub.ui.components.ui.ErrorCardsDisplay
import me.rerere.rikkahub.ui.hooks.ImeLazyListAutoScroller
import me.rerere.rikkahub.ui.theme.ChatFontProvider
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.ListSelectableItem

private const val TAG = "ChatList"
private const val LoadingIndicatorKey = "LoadingIndicator"
private const val ScrollBottomKey = "ScrollBottomKey"
private val ScrollBottomSpacerHeight = 5.dp

@Composable
fun ChatList(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    previewListState: LazyListState,
    selectionState: ChatSelectionState,
    scrollAnchor: ChatScrollAnchorState,
    loading: Boolean,
    compressing: Boolean = false,
    processingStatus: String? = null,
    replyMessageId: Uuid? = null,
    initialNodeId: Uuid? = null,
    initialPositionInitialized: Boolean = true,
    onInitialPositionInitialized: () -> Unit = {},
    previewMode: Boolean,
    onPreviewModeChange: (Boolean) -> Unit,
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError> = emptyList(),
    onDismissError: (Uuid) -> Unit = {},
    onClearAllErrors: () -> Unit = {},
    onRegenerate: (UIMessage) -> Unit = {},
    onEdit: (UIMessage) -> Unit = {},
    onForkMessage: (UIMessage) -> Unit = {},
    onDelete: (UIMessage) -> Unit = {},
    onDeleteSelected: () -> Unit,
    onUpdateMessage: (MessageNode) -> Unit = {},
    onClickSuggestion: (String) -> Unit = {},
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)? = null,
    onClearTranslation: (UIMessage) -> Unit = {},
    onJumpToMessage: (Int) -> Unit = {},
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    onQuoteText: ((String) -> Unit)? = null,
) {
    val activeReplyNodeId = remember(replyMessageId, conversation.messageNodes) {
        replyMessageId?.let { id ->
            conversation.messageNodes.firstOrNull { node -> node.messages.any { it.id == id } }?.id
        }
    }
    val previewProgress = rememberPreviewSwipeProgress(previewMode)
    val autoScrollState = remember(conversation.id) { ChatStreamAutoScrollState() }
    val scope = rememberCoroutineScope()
    val currentPreviewMode by rememberUpdatedState(previewMode)
    val currentOnPreviewModeChange by rememberUpdatedState(onPreviewModeChange)
    val currentConversation by rememberUpdatedState(conversation)
    val swipeToConversationMap by rememberUpdatedState(settings.displaySetting.swipeToConversationMap)
    val layoutDirection = LocalLayoutDirection.current
    val layoutDirectionSign = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    // 概览页只在露出来的时候组合，平时不占资源
    val showPreview by remember { derivedStateOf { previewProgress.value > 0f } }
    val showNormal by remember { derivedStateOf { previewProgress.value < 1f } }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .previewSwipeGesture(
                progress = previewProgress,
                scope = scope,
                layoutDirection = layoutDirection,
                // 关掉左滑进入后，从菜单打开的对话地图仍然可以右滑返回
                canEnterPreview = { swipeToConversationMap && currentConversation.messageNodes.isNotEmpty() },
                isPreviewMode = { currentPreviewMode },
                onPreviewModeChange = { currentOnPreviewModeChange(it) },
            ),
    ) {
        // 两页像翻页一样整体平移：聊天页向左滑出，概览页从右侧跟进
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val p = previewProgress.value
                    translationX = -p * size.width * layoutDirectionSign
                    alpha = if (showNormal) 1f - p * 0.4f else 0f
                },
        ) {
            // 恢复会话时，先让占位项使用独立状态，避免空列表把保存的消息下标和偏移钳到 0。
            val displayListState = if (initialPositionInitialized && conversation.messageNodes.isEmpty()) {
                remember(state) { LazyListState() }
            } else {
                state
            }
            HtmlCardHost(
                conversationId = conversation.id.toString(),
                allowExternalResources = settings.displaySetting.allowHtmlCardExternalResources,
                maxActiveCards = settings.displaySetting.maxActiveHtmlCards,
                listState = displayListState,
                contentPadding = innerPadding,
                messageNodes = conversation.messageNodes,
                activeReplyNodeId = activeReplyNodeId?.takeIf { loading && !compressing }?.toString(),
            ) {
                ChatListNormal(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    state = displayListState,
                    scrollAnchor = scrollAnchor,
                    autoScrollState = autoScrollState,
                    loading = loading,
                    compressing = compressing,
                    processingStatus = processingStatus,
                    replyMessageId = replyMessageId,
                    activeReplyNodeId = activeReplyNodeId,
                    initialNodeId = initialNodeId,
                    initialPositionInitialized = initialPositionInitialized,
                    onInitialPositionInitialized = onInitialPositionInitialized,
                    settings = settings,
                    hazeState = hazeState,
                    errors = errors,
                    onDismissError = onDismissError,
                    onClearAllErrors = onClearAllErrors,
                    onRegenerate = onRegenerate,
                    onEdit = onEdit,
                    onQuoteText = onQuoteText,
                    onForkMessage = onForkMessage,
                    onDelete = onDelete,
                    onDeleteSelected = onDeleteSelected,
                    onUpdateMessage = onUpdateMessage,
                    onClickSuggestion = onClickSuggestion,
                    onTranslate = onTranslate,
                    onClearTranslation = onClearTranslation,
                    onToolApproval = onToolApproval,
                    onToolAnswer = onToolAnswer,
                    onToggleFavorite = onToggleFavorite,
                    onConversationSystemPromptChange = onConversationSystemPromptChange,
                    selectionState = selectionState,
                )
            }
        }

        if (showPreview) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val p = previewProgress.value
                        translationX = (1f - p) * size.width * layoutDirectionSign
                        alpha = 0.4f + p * 0.6f
                    },
            ) {
                ChatListPreview(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    chatListState = state,
                    listState = previewListState,
                    settings = settings,
                    hazeState = hazeState,
                    onJumpToMessage = { index ->
                        if (index < conversation.messageNodes.lastIndex) {
                            autoScrollState.onUserScrolledUpProgrammatically()
                        } else {
                            scrollAnchor.clearAnchor()
                            autoScrollState.onScrollToBottomRequested()
                        }
                        onJumpToMessage(index)
                    },
                )
            }
        }
    }
}

// 顶部渐隐：消息滚到标题栏下面时逐渐透明，从状态栏一直淡出到标题栏下沿之外，保证标题可读。
// 让内容自己变透明而不是盖一层背景色，背景图和动态渐变背景才不会被盖住。
internal fun Modifier.topFadingEdge(height: Dp): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithCache {
        val fadeHeight = height.toPx()
        val brush = Brush.verticalGradient(
            0f to Color.Transparent,
            0.6f to Color.Black.copy(alpha = 0.15f),
            1f to Color.Black,
            startY = 0f,
            endY = fadeHeight,
        )
        onDrawWithContent {
            drawContent()
            drawRect(brush, size = Size(size.width, fadeHeight), blendMode = BlendMode.DstIn)
        }
    }

@Composable
private fun ChatListNormal(
    innerPadding: PaddingValues,
    conversation: Conversation,
    state: LazyListState,
    scrollAnchor: ChatScrollAnchorState,
    autoScrollState: ChatStreamAutoScrollState,
    loading: Boolean,
    compressing: Boolean,
    processingStatus: String? = null,
    replyMessageId: Uuid?,
    activeReplyNodeId: Uuid?,
    initialNodeId: Uuid? = null,
    initialPositionInitialized: Boolean = true,
    onInitialPositionInitialized: () -> Unit = {},
    settings: Settings,
    hazeState: HazeState,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
    onRegenerate: (UIMessage) -> Unit,
    onEdit: (UIMessage) -> Unit,
    onForkMessage: (UIMessage) -> Unit,
    onDelete: (UIMessage) -> Unit,
    onDeleteSelected: () -> Unit,
    onUpdateMessage: (MessageNode) -> Unit,
    onClickSuggestion: (String) -> Unit,
    onTranslate: ((UIMessage, java.util.Locale) -> Unit)?,
    onClearTranslation: (UIMessage) -> Unit,
    onToolApproval: ((toolCallId: String, approved: Boolean, reason: String) -> Unit)? = null,
    onToolAnswer: ((toolCallId: String, answer: String) -> Unit)? = null,
    onToggleFavorite: ((MessageNode) -> Unit)? = null,
    onConversationSystemPromptChange: ((String?) -> Unit)? = null,
    selectionState: ChatSelectionState,
    onQuoteText: ((String) -> Unit)?,
) {
    val scope = rememberCoroutineScope()
    val loadingState by rememberUpdatedState(loading)
    var isRecentScroll by remember { mutableStateOf(false) }
    val conversationUpdated by rememberUpdatedState(conversation)
    val density = LocalDensity.current
    val activity = LocalActivity.current as? me.rerere.rikkahub.RouteActivity
    // 监听器只注册一次，设置和内边距要实时读：首次组合时设置可能还是 Settings.dummy()
    val currentDisplaySetting by rememberUpdatedState(settings.displaySetting)
    val currentInnerPadding by rememberUpdatedState(innerPadding)
    val currentAutoScrollState by rememberUpdatedState(autoScrollState)
    val currentScrollAnchor by rememberUpdatedState(scrollAnchor)
    val currentOnInitialPositionInitialized by rememberUpdatedState(onInitialPositionInitialized)
    val bottomTolerancePx = with(density) { 24.dp.roundToPx() }
    val scrollBottomSpacerHeightPx = with(density) { ScrollBottomSpacerHeight.roundToPx() }
    val currentScrollBottomSpacerHeightPx by rememberUpdatedState(scrollBottomSpacerHeightPx)
    var handledInitialPosition by remember(conversation.id, initialNodeId) { mutableStateOf(false) }
    val wakeChannel = remember(autoScrollState) { Channel<Unit>(Channel.CONFLATED) }
    val signalAutoFollowWake = remember(wakeChannel) {
        {
            wakeChannel.trySend(Unit)
            Unit
        }
    }
    val revealController = remember(autoScrollState) {
        ChatStreamRevealController(onRevealNeeded = signalAutoFollowWake)
    }
    val currentRevealController by rememberUpdatedState(revealController)
    val bottomAlignState = remember(autoScrollState) { ChatStreamBottomAlignState() }
    val isRevealActive = remember(autoScrollState, state, scrollAnchor) {
        {
            autoScrollState.isRevealWindowActive(
                loading = loadingState,
                isScrollInProgress = state.isScrollInProgress,
                hasScrollAnchor = scrollAnchor.nodeId != null,
            )
        }
    }
    val isBottomAlignActive = remember(autoScrollState, state, scrollAnchor) {
        {
            autoScrollState.isFollowWindowActive(
                loading = loadingState,
                isScrollInProgress = state.isScrollInProgress,
                hasScrollAnchor = scrollAnchor.nodeId != null,
                totalItemsCount = state.layoutInfo.totalItemsCount,
            )
        }
    }
    val nestedScrollConnection = remember(autoScrollState, scrollAnchor, state, revealController, bottomAlignState) {
        autoScrollState.createNestedScrollConnection(
            onReachedBottom = { scrollAnchor.clearAnchor() },
            onUserScrollStart = { deltaY ->
                val pendingCompensation = bottomAlignState.consumeCompensationPx()
                if (pendingCompensation > 0 && state.canScrollForward) {
                    state.dispatchRawDelta(pendingCompensation.toFloat())
                }
                if (deltaY > 0f) {
                    revealController.reset()
                }
            },
        )
    }

    DisposableEffect(Unit) {
        val listener: (Boolean) -> Boolean = { isVolumeUp ->
            val displaySetting = currentDisplaySetting
            if (displaySetting.enableVolumeKeyScroll) {
                // 列表视口包含标题栏和输入区遮住的部分，翻页时只按可见区域计算
                val padding = currentInnerPadding
                val coveredPx = with(density) {
                    (padding.calculateTopPadding() + 32.dp + padding.calculateBottomPadding()).toPx()
                }
                val scrollAmount = (state.layoutInfo.viewportSize.height - coveredPx) *
                    displaySetting.volumeKeyScrollRatio
                if (isVolumeUp) {
                    currentRevealController.reset()
                    currentAutoScrollState.onUserScrolledUpProgrammatically()
                }
                scope.launch {
                    state.scrollBy(if (isVolumeUp) -scrollAmount else scrollAmount)
                    if (
                        !isVolumeUp &&
                        isListAtBottom(
                            layoutInfo = state.layoutInfo,
                            canScrollForward = state.canScrollForward,
                            tolerancePx = bottomTolerancePx,
                        )
                    ) {
                        scrollAnchor.clearAnchor()
                        currentRevealController.reset()
                        currentAutoScrollState.onScrollToBottomRequested()
                    }
                }
                true
            } else false
        }
        activity?.volumeKeyListeners?.add(listener)
        onDispose {
            activity?.volumeKeyListeners?.remove(listener)
        }
    }

    // 聊天选择
    val selectedItems = selectionState.selectedItems
    var showExportSheet by remember { mutableStateOf(false) }

    // 自动跟随键盘滚动
    ImeLazyListAutoScroller(lazyListState = state, canScroll = scrollAnchor::allowsImeScroll)

    // 发送后用户消息置顶，最后一条消息把下面不够一屏的部分用空白补上
    val lastNodeMinHeight = scrollAnchor.rememberLastNodeMinHeight(
        listState = state,
        nodes = conversation.messageNodes,
        bottomKey = ScrollBottomKey,
    )

    val assistant = remember(
        settings.assistants,
        conversation.assistantId,
        conversation.config,
        conversation.modeInjectionIds,
        conversation.lorebookIds,
    ) {
        // 工作区等配置在会话开始后以会话上固定的为准
        settings.getAssistantById(conversation.assistantId)?.withConversation(conversation)
    }
    val modelById = remember(settings.providers) {
        settings.providers
            .flatMap { it.models }
            .associateBy { it.id }
    }
    val lastMessageIndex = conversation.messageNodes.lastIndex
    val enableExtensionCardImages = settings.displaySetting.enableHtmlCards &&
        settings.displaySetting.allowHtmlCardExternalResources && !assistant?.enabledExtensionIds.isNullOrEmpty()
    val lastNode = conversation.messageNodes.lastOrNull()
    val isLastMessageLoading = loading && !compressing && lastNode != null &&
        (activeReplyNodeId == null || activeReplyNodeId == lastNode.id) &&
        (replyMessageId == null || lastNode.currentMessage.id == replyMessageId)
    val streamingMessageId = replyMessageId.takeIf { loading && !compressing }
    val imageUrlCache = remember(conversation.id) { AssistantImageUrlCache() }
    var conversationImageUrls by remember(conversation.id, enableExtensionCardImages) {
        mutableStateOf(emptySet<String>())
    }
    LaunchedEffect(imageUrlCache, conversation.messageNodes, enableExtensionCardImages, isLastMessageLoading, streamingMessageId) {
        if (enableExtensionCardImages) {
            conversationImageUrls = withContext(Dispatchers.Default) {
                imageUrlCache.urls(conversation.messageNodes, isLastMessageLoading, streamingMessageId)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize(),
    ) {
        val hasMessages = conversation.messageNodes.isNotEmpty()
        LaunchedEffect(
            conversation.id,
            state,
            initialNodeId,
            initialPositionInitialized,
            handledInitialPosition,
            hasMessages,
            autoScrollState,
        ) {
            val nodes = conversationUpdated.messageNodes
            val action = resolveInitialChatScrollAction(
                alreadyInitialized = initialPositionInitialized || handledInitialPosition,
                nodes = nodes,
                targetNodeId = initialNodeId,
                hasActiveOrPendingAnchor = currentScrollAnchor.hasActiveOrPendingAnchor,
            )
            when (action) {
                InitialChatScrollAction.None -> return@LaunchedEffect
                InitialChatScrollAction.OpenAtBottom -> {
                    autoScrollState.onInitialOpenToBottom()
                    val targetIndex = resolveBottomScrollTargetIndex(
                        layoutTotalItemsCount = state.layoutInfo.totalItemsCount,
                        messageCount = nodes.size,
                    )
                    state.requestScrollToItem(
                        index = targetIndex,
                        scrollOffset = currentScrollBottomSpacerHeightPx,
                    )
                }

                is InitialChatScrollAction.JumpToNode -> {
                    if (action.index < nodes.lastIndex) {
                        autoScrollState.onUserScrolledUpProgrammatically()
                    } else {
                        autoScrollState.clearInitialBottomPin()
                    }
                    state.scrollToItem(action.index)
                }

                InitialChatScrollAction.MarkInitializedOnly -> {
                    autoScrollState.clearInitialBottomPin()
                }
            }
            handledInitialPosition = true
            currentOnInitialPositionInitialized()
        }

        // FOLLOW_REPLY 模式下发送新消息时恢复自动跟随；置顶模式发消息/重生成时让出首次贴底
        LaunchedEffect(scrollAnchor, scrollAnchor.scrollRequest, autoScrollState) {
            if (scrollAnchor.scrollRequest > 0) {
                if (scrollAnchor.followReply) {
                    revealController.reset()
                    autoScrollState.onScrollToBottomRequested()
                } else {
                    autoScrollState.clearInitialBottomPin()
                }
            }
        }

        // 手动向下滑动停在底部时恢复自动跟随；自动跟随时逐帧平滑揭示末条消息并同步贴底
        LaunchedEffect(state, autoScrollState, scrollAnchor) {
            launch {
                var wasScrolling = false
                snapshotFlow { state.isScrollInProgress }.collect { scrolling ->
                    if (wasScrolling && !scrolling) {
                        val atBottom = isListAtBottom(
                            layoutInfo = state.layoutInfo,
                            canScrollForward = state.canScrollForward,
                            tolerancePx = bottomTolerancePx,
                        )
                        if (autoScrollState.onScrollIdle(isAtBottom = atBottom)) {
                            scrollAnchor.clearAnchor()
                        }
                    }
                    wasScrolling = scrolling
                }
            }

            val triggerFlow = merge<StreamAutoScrollSnapshot?>(
                snapshotFlow {
                    val layoutInfo = state.layoutInfo
                    StreamAutoScrollSnapshot(
                        isScrollInProgress = state.isScrollInProgress,
                        canScrollForward = state.canScrollForward,
                        loading = loadingState,
                        hasScrollAnchor = scrollAnchor.nodeId != null,
                        autoFollowEnabled = autoScrollState.autoFollowEnabled,
                        initialBottomPinned = autoScrollState.initialBottomPinned,
                        layoutSignature = layoutInfo.toAutoScrollLayoutSignature(
                            firstVisibleItemIndex = state.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                        ),
                    )
                },
                wakeChannel.receiveAsFlow().map { null },
            )
            var stalledSignature: StreamAutoScrollLayoutSignature? = null
            while (isActive) {
                triggerFlow.first { emittedSnapshot ->
                    val layoutInfo = state.layoutInfo
                    val currentLoading = loadingState
                    val hasScrollAnchor = scrollAnchor.nodeId != null
                    val canScrollForward = state.canScrollForward
                    val isScrollInProgress = state.isScrollInProgress
                    val signature = emittedSnapshot?.layoutSignature
                        ?: layoutInfo.toAutoScrollLayoutSignature(
                            firstVisibleItemIndex = state.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                        )
                    if (stalledSignature != null && signature != stalledSignature) {
                        stalledSignature = null
                    }

                    autoScrollState.onStreamObservation(
                        loading = currentLoading,
                        hasScrollAnchor = hasScrollAnchor,
                    )
                    val shouldFollow = autoScrollState.shouldAutoFollow(
                        loading = currentLoading,
                        isScrollInProgress = isScrollInProgress,
                        hasScrollAnchor = hasScrollAnchor,
                        totalItemsCount = layoutInfo.totalItemsCount,
                    )
                    if (!shouldFollow) {
                        revealController.reset()
                        false
                    } else {
                        revealController.hasPendingReveal ||
                            (canScrollForward && stalledSignature == null) ||
                            autoScrollState.settlingAfterStream
                    }
                }

                var lastFrameNanos = 0L
                while (isActive) {
                    val frameTimeNanos = withFrameNanos { it }
                    val layoutInfo = state.layoutInfo
                    val currentLoading = loadingState
                    val hasScrollAnchor = scrollAnchor.nodeId != null
                    val canScrollForward = state.canScrollForward
                    val isScrollInProgress = state.isScrollInProgress

                    autoScrollState.onStreamObservation(
                        loading = currentLoading,
                        hasScrollAnchor = hasScrollAnchor,
                    )
                    if (
                        !autoScrollState.shouldAutoFollow(
                            loading = currentLoading,
                            isScrollInProgress = isScrollInProgress,
                            hasScrollAnchor = hasScrollAnchor,
                            totalItemsCount = layoutInfo.totalItemsCount,
                        )
                    ) {
                        revealController.reset()
                        break
                    }

                    val hasPendingReveal = revealController.hasPendingReveal
                    if (!hasPendingReveal && !canScrollForward) {
                        if (!currentLoading) {
                            autoScrollState.onSettledAtBottom()
                        }
                        break
                    }

                    val dtSeconds = revealController.computeFrameDeltaSeconds(
                        frameTimeNanos = frameTimeNanos,
                        previousFrameNanos = lastFrameNanos,
                    )
                    lastFrameNanos = frameTimeNanos

                    var shouldSyncBottom = canScrollForward
                    if (hasPendingReveal) {
                        if (dtSeconds <= 0f) continue
                        val deltaPx = revealController.advanceFrame(
                            dtSeconds = dtSeconds,
                            viewportHeight = layoutInfo.viewportSize.height,
                        )
                        if (deltaPx > 0) {
                            Snapshot.sendApplyNotifications()
                            if (
                                !shouldSyncBottom &&
                                willGrowthOverflowBottom(
                                    layoutInfo = layoutInfo,
                                    canScrollForward = false,
                                    addedHeightPx = deltaPx,
                                )
                            ) {
                                shouldSyncBottom = true
                            }
                        }
                    }

                    if (shouldSyncBottom) {
                        val beforeSignature = layoutInfo.toAutoScrollLayoutSignature(
                            firstVisibleItemIndex = state.firstVisibleItemIndex,
                            firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                        )
                        val lastIndex = layoutInfo.totalItemsCount - 1
                        if (lastIndex >= 0) {
                            state.requestScrollToItem(
                                index = lastIndex,
                                scrollOffset = currentScrollBottomSpacerHeightPx,
                            )
                        }
                        val afterLayoutInfo = state.layoutInfo
                        if (!state.canScrollForward) {
                            stalledSignature = null
                        } else {
                            val afterSignature = afterLayoutInfo.toAutoScrollLayoutSignature(
                                firstVisibleItemIndex = state.firstVisibleItemIndex,
                                firstVisibleItemScrollOffset = state.firstVisibleItemScrollOffset,
                            )
                            if (afterSignature == beforeSignature) {
                                stalledSignature = afterSignature
                                if (!revealController.hasPendingReveal) {
                                    if (!currentLoading) {
                                        autoScrollState.onSettledAtBottom()
                                    }
                                    break
                                }
                            }
                        }
                    }

                    if (!revealController.hasPendingReveal && !state.canScrollForward) {
                        if (!currentLoading) {
                            autoScrollState.onSettledAtBottom()
                        }
                        break
                    }
                }
            }
        }

        // 判断最近是否滚动
        LaunchedEffect(state.isScrollInProgress) {
            if (state.isScrollInProgress) {
                isRecentScroll = true
                delay(1500)
                isRecentScroll = false
            } else {
                delay(1500)
                isRecentScroll = false
            }
        }

        ChatFontProvider(displaySetting = settings.displaySetting) {
            LazyColumn(
                state = state,
                // 顶部留白放进 contentPadding，让消息可以滚动到透明标题栏下面
                contentPadding = PaddingValues(16.dp) + PaddingValues(
                    top = innerPadding.calculateTopPadding(),
                    bottom = 32.dp + innerPadding.calculateBottomPadding(),
                ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(autoScrollState) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                if (event.changes.any { it.changedToDownIgnoreConsumed() }) {
                                    autoScrollState.onUserListInteraction()
                                }
                            }
                        }
                    }
                    .nestedScroll(nestedScrollConnection)
                    .topFadingEdge(innerPadding.calculateTopPadding() + 24.dp)
                    .hazeSource(state = hazeState)
                    .clipToBounds()
                    .chatStreamBottomAlign(
                        listState = state,
                        alignState = bottomAlignState,
                        tailSpacerHeightPx = scrollBottomSpacerHeightPx,
                        isEnabled = isBottomAlignActive,
                        onOverflowDetected = signalAutoFollowWake,
                    ),
            ) {
            itemsIndexed(
                items = conversation.messageNodes,
                key = { index, item -> item.id },
            ) { index, node ->
                val isLastMessage = index == lastMessageIndex
                val isAnchoredNode = node.id == scrollAnchor.nodeId
                val isNodeGenerating = loading && !compressing &&
                    (if (activeReplyNodeId != null) node.id == activeReplyNodeId else isLastMessage)
                val isCurrentBranchLoading = isNodeGenerating &&
                    (replyMessageId == null || node.currentMessage.id == replyMessageId)
                val itemModifier = when {
                    isAnchoredNode -> Modifier.chatAnchorMessage(scrollAnchor)
                    isLastMessage -> {
                        val clipForReveal = scrollAnchor.nodeId == null &&
                            autoScrollState.autoFollowEnabled &&
                            (loading || autoScrollState.hasActiveOrSettlingStream)
                        Modifier.chatStreamRevealHeight(
                            controller = revealController,
                            messageKey = node.currentMessage.id,
                            clip = clipForReveal,
                            isEnabled = isRevealActive,
                        )
                    }
                    else -> Modifier
                }
                Column(
                    modifier = if (isLastMessage) Modifier.chatAnchorMinHeight(lastNodeMinHeight) else Modifier,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ListSelectableItem(
                        key = node.id,
                        modifier = itemModifier,
                        onSelectChange = {
                            if (!selectedItems.contains(node.id)) {
                                selectedItems.add(node.id)
                            } else {
                                selectedItems.remove(node.id)
                            }
                        },
                        selectedKeys = selectedItems,
                        enabled = selectionState.selecting,
                    ) {
                        val onShare = remember(selectionState, node.id) {
                            {
                                // 默认选中从第一条到这一条
                                val nodes = conversationUpdated.messageNodes
                                val targetIndex = nodes.indexOfFirst { it.id == node.id }
                                if (targetIndex >= 0) {
                                    selectionState.start(nodes.take(targetIndex + 1).map { it.id })
                                }
                            }
                        }
                        ChatMessage(
                            node = node,
                            conversationImageUrls = conversationImageUrls,
                            conversationId = conversation.id.toString(),
                            messageDepth = lastMessageIndex - index,
                            model = node.currentMessage.modelId?.let(modelById::get)
                                ?: node.currentMessage.snapshotModel(),
                            assistant = assistant,
                            loading = isCurrentBranchLoading,
                            onRegenerate = {
                                onRegenerate(node.currentMessage)
                            },
                            onEdit = {
                                onEdit(node.currentMessage)
                            },
                            onQuoteText = onQuoteText.takeUnless { selectionState.selecting },
                            onFork = {
                                onForkMessage(node.currentMessage)
                            },
                            onDelete = {
                                onDelete(node.currentMessage)
                            },
                            onMultiSelect = {
                                selectionState.start(listOf(node.id))
                            },
                            onShare = onShare,
                            onUpdate = {
                                onUpdateMessage(it)
                            },
                            isFavorite = node.isFavorite,
                            onToggleFavorite = {
                                onToggleFavorite?.invoke(node)
                            },
                            onTranslate = onTranslate,
                            onClearTranslation = onClearTranslation,
                            onToolApproval = onToolApproval,
                            onToolAnswer = onToolAnswer,
                            firstMessage = index == 0,
                            lastMessage = index == lastMessageIndex,
                        )
                    }
                    // 加载行跟随正在生成的消息；压缩或回复创建前放在最后一条消息内。
                    val showLoadingIndicator = if (compressing) {
                        loading && index == lastMessageIndex
                    } else {
                        isNodeGenerating || (loading && activeReplyNodeId == null && index == lastMessageIndex)
                    }
                    if (showLoadingIndicator) {
                        ChatLoadingIndicator(
                            processingStatus = processingStatus,
                            modifier = Modifier.align(Alignment.CenterHorizontally),
                        )
                    }
                }
            }

            if (!loading && assistant?.allowConversationSystemPrompt == true && onConversationSystemPromptChange != null) {
                item(key = "ConversationSystemPrompt") {
                    ConversationSystemPromptButton(
                        customSystemPrompt = conversation.customSystemPrompt,
                        onSystemPromptChange = onConversationSystemPromptChange,
                    )
                }
            }

            // 还没有消息时没有地方放加载行，单独占一项
            if (loading && conversation.messageNodes.isEmpty()) {
                item(LoadingIndicatorKey) {
                    ChatLoadingIndicator(processingStatus = processingStatus)
                }
            }

            // 为了能正确滚动到这
            item(ScrollBottomKey) {
                Spacer(
                    Modifier
                        .fillMaxWidth()
                        .height(ScrollBottomSpacerHeight)
                )
            }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            // 错误消息卡片
            ErrorCardsDisplay(
                errors = errors,
                onDismissError = onDismissError,
                onClearAllErrors = onClearAllErrors,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .zIndex(5f)
            )

            // 完成选择
            val allIds = remember(conversation.messageNodes) {
                conversation.messageNodes.map { it.id }
            }
            ChatSelectionToolbar(
                state = selectionState,
                allIds = allIds,
                onDelete = onDeleteSelected,
                canDelete = !loading,
                onConfirm = {
                    selectionState.selecting = false
                    if (conversationUpdated.messageNodes.any { it.id in selectedItems }) {
                        showExportSheet = true
                    }
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .offset(y = -(48).dp),
            )

            // 导出对话框
            ChatExportSheet(
                visible = showExportSheet,
                onDismissRequest = {
                    showExportSheet = false
                    selectedItems.clear()
                },
                conversation = conversation,
                selectedMessages = if (showExportSheet) {
                    conversation.messageNodes.filter { it.id in selectedItems }
                        .map { it.currentMessage }
                } else {
                    emptyList()
                }
            )

            val captureProgress = LocalScrollCaptureInProgress.current

            // 消息快速跳转
            MessageJumper(
                show = isRecentScroll && !state.isScrollInProgress && settings.displaySetting.showMessageJumper && !captureProgress,
                onLeft = settings.displaySetting.messageJumperOnLeft,
                scope = scope,
                state = state,
                onScrollUp = {
                    revealController.reset()
                    autoScrollState.onUserScrolledUpProgrammatically()
                },
                onScrollToBottom = {
                    scrollAnchor.clearAnchor()
                    revealController.reset()
                    autoScrollState.onScrollToBottomRequested()
                    scope.launch {
                        val totalItemsCount = state.layoutInfo.totalItemsCount
                        if (totalItemsCount > 0) {
                            state.scrollToItem(totalItemsCount - 1, scrollBottomSpacerHeightPx)
                        }
                    }
                },
            )

            // Suggestion
            if (conversation.chatSuggestions.isNotEmpty() && !captureProgress) {
                ChatSuggestionsRow(
                    conversation = conversation,
                    onClickSuggestion = onClickSuggestion,
                    modifier = Modifier.align(Alignment.BottomCenter)
                )
            }
        }
    }
}

// 压缩时也用这一行，processingStatus 显示的是压缩中
@Composable
private fun ChatLoadingIndicator(processingStatus: String?, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .testTag("chat_stream_indicator")
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ContainedLoadingIndicator(
            modifier = Modifier.size(28.dp)
        )
        AnimatedVisibility(
            visible = processingStatus != null,
        ) {
            Text(
                text = processingStatus ?: "",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
