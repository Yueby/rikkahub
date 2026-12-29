package me.rerere.rikkahub.enhancement.cards

import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import android.content.Context
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.math.abs
import me.rerere.ai.core.MessageRole
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Eye
import me.rerere.hugeicons.stroke.Moon02
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.WebDesign01
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.toCssHex

internal class CardRuntime(val hasListHost: Boolean) {
    val pool = CardPoolManager()
    val scheduler = CardLoadScheduler()
    var settledVisibleNodes: Set<String> = emptySet()
    val viewportBoundsFlow = MutableStateFlow<VerticalBounds?>(null)
    val viewportBounds: VerticalBounds? get() = viewportBoundsFlow.value
    var settledEdge: ScrollEdge = ScrollEdge.NONE
    var stableViewportHeightPx: Float = 0f
    var isScrolling: Boolean = false
    var latestAssistantNodeId: String? = null
    private val retainedCards = mutableMapOf<CardKey, RetainedCard>()

    fun peekRetained(
        slotKey: CardKey,
        webKey: CardWebViewKey,
        activation: Any?,
        reloadEpoch: Int,
        context: Context,
    ): RetainedCard? {
        val retained = retainedCards[slotKey] ?: return null
        return retained.takeIf {
            isRetainedCardReusable(
                storedWebKey = it.webKey,
                storedActivation = it.activation,
                storedReloadEpoch = it.reloadEpoch,
                webKey = webKey,
                activation = activation,
                reloadEpoch = reloadEpoch,
                isDestroyed = it.card.isDestroyed,
            ) && it.card.view.context === context
        }
    }

    fun putRetained(slotKey: CardKey, entry: RetainedCard) {
        retainedCards[slotKey] = entry
    }

    fun isCurrentRetained(slotKey: CardKey, entry: RetainedCard): Boolean =
        retainedCards[slotKey] === entry

    fun removeRetained(slotKey: CardKey, entry: RetainedCard) {
        if (retainedCards[slotKey] === entry) {
            retainedCards.remove(slotKey)
        }
    }

    fun pruneMessagePart(messagePart: String, retainedKeys: Set<CardKey>) {
        val pruned = pool.pruneMessagePart(messagePart, retainedKeys)
        pruned.forEach { retainedCards.remove(it)?.dispose?.invoke() }
        if (pruned.isNotEmpty()) pool.scheduleReconcile()
    }

    fun pruneRemovedMessageParts(messagePrefix: String, activeMessageParts: Set<String>) {
        val pruned = pool.pruneRemovedMessageParts(messagePrefix, activeMessageParts)
        pruned.forEach { retainedCards.remove(it)?.dispose?.invoke() }
        if (pruned.isNotEmpty()) pool.scheduleReconcile()
    }

    fun disposeAll() {
        pool.disposeAll()
        val leftover = retainedCards.values.toList()
        retainedCards.clear()
        leftover.forEach { it.dispose() }
    }
}

private data class ScrollStateSnapshot(
    val scrolling: Boolean,
    val firstItemIndex: Int,
    val firstItemOffset: Int,
    val visibleKeys: Set<String>,
    val edge: ScrollEdge,
    val imeBottomPx: Int,
)

private data class ScrollReconcileSnapshot(
    val scrolling: Boolean,
    val firstItemIndex: Int,
    val firstItemOffset: Int,
    val visibleKeys: Set<String>,
    val viewport: VerticalBounds?,
    val edge: ScrollEdge,
    val imeBottomPx: Int,
    val boundsVersion: Int,
    val reconcileVersion: Long,
)

internal val LocalCardRuntime = staticCompositionLocalOf<CardRuntime?> { null }

@Composable
internal fun HtmlCardHost(
    conversationId: String,
    allowExternalResources: Boolean,
    maxActiveCards: Int,
    listState: LazyListState? = null,
    contentPadding: PaddingValues = PaddingValues(),
    messageNodes: List<MessageNode> = emptyList(),
    activeReplyNodeId: String? = null,
    content: @Composable () -> Unit,
) {
    val runtime = remember(conversationId, allowExternalResources, listState != null) {
        CardRuntime(hasListHost = listState != null)
    }
    DisposableEffect(runtime) {
        onDispose {
            runtime.disposeAll()
        }
    }
    val density = LocalDensity.current
    val ime = WindowInsets.ime
    val topInsetPx by rememberUpdatedState(with(density) { contentPadding.calculateTopPadding().toPx() })
    val bottomInsetPx by rememberUpdatedState(with(density) { contentPadding.calculateBottomPadding().toPx() })
    val latestMessageNodes by rememberUpdatedState(messageNodes)
    val protectedNodeId = activeReplyNodeId
        ?: latestMessageNodes.lastOrNull { it.currentMessage.role == MessageRole.ASSISTANT }?.id?.toString()
    SideEffect {
        if (runtime.latestAssistantNodeId != protectedNodeId) {
            runtime.latestAssistantNodeId = protectedNodeId
            runtime.pool.scheduleReconcile()
        }
    }
    if (listState != null) {
        LaunchedEffect(runtime) {
            runtime.pool.hasDetachedCardsFlow.collectLatest { hasDetached ->
                if (!hasDetached) return@collectLatest
                snapshotFlow {
                    latestMessageNodes.map { it.id to it.currentMessage.id }
                }.distinctUntilChanged().drop(1).collect {
                    runtime.pool.scheduleReconcile()
                }
            }
        }
        LaunchedEffect(runtime, listState, maxActiveCards) {
            runtime.isScrolling = listState.isScrollInProgress
            var reconciledProtectedNodeId: String? = null
            val scrollFlow = snapshotFlow {
                val edge = when {
                    !listState.canScrollForward -> ScrollEdge.BOTTOM
                    !listState.canScrollBackward -> ScrollEdge.TOP
                    else -> ScrollEdge.NONE
                }
                ScrollStateSnapshot(
                    scrolling = listState.isScrollInProgress,
                    firstItemIndex = listState.firstVisibleItemIndex,
                    firstItemOffset = listState.firstVisibleItemScrollOffset,
                    visibleKeys = listState.layoutInfo.visibleItemsInfo.map { it.key.toString() }.toSet(),
                    edge = edge,
                    imeBottomPx = ime.getBottom(density),
                )
            }
            combine(
                scrollFlow,
                runtime.viewportBoundsFlow,
                runtime.pool.boundsVersionFlow,
                runtime.pool.reconcileVersionFlow,
            ) { scroll, viewport, boundsVersion, reconcileVersion ->
                runtime.isScrolling = scroll.scrolling
                ScrollReconcileSnapshot(
                    scrolling = scroll.scrolling,
                    firstItemIndex = scroll.firstItemIndex,
                    firstItemOffset = scroll.firstItemOffset,
                    visibleKeys = scroll.visibleKeys,
                    viewport = viewport,
                    edge = scroll.edge,
                    imeBottomPx = scroll.imeBottomPx,
                    boundsVersion = boundsVersion,
                    reconcileVersion = reconcileVersion,
                )
            }.collectLatest { state ->
                val protectedNodeId = runtime.latestAssistantNodeId
                val protectionChanged = reconciledProtectedNodeId != protectedNodeId
                if (!state.scrolling || protectionChanged) {
                    val canWakeHistoricalCard = runtime.pool.hasPendingCandidates() &&
                        runtime.pool.historicalActiveCount(protectedNodeId) < maxActiveCards.coerceIn(1, 4)
                    if (protectionChanged || runtime.pool.hasPendingProtectedCandidates(protectedNodeId) ||
                        canWakeHistoricalCard
                    ) {
                        withFrameNanos { }
                    } else {
                        delay(180L)
                    }
                    val imeVisible = state.imeBottomPx > 0
                    val viewport = state.viewport
                    if (!imeVisible && viewport != null && viewport.height > 0f) {
                        runtime.stableViewportHeightPx = viewport.height
                    }
                    val referenceHeight = maxOf(
                        viewport?.height ?: 0f,
                        runtime.stableViewportHeightPx,
                        (viewport?.height ?: 0f) + state.imeBottomPx,
                    )
                    val keepAliveMarginPx = referenceHeight * DEFAULT_KEEP_ALIVE_VIEWPORT_MULTIPLIER
                    val nodesSnapshot = if (runtime.pool.hasDetachedCards) latestMessageNodes else null
                    val nodeIndexById = nodesSnapshot?.withIndex()?.associate { (index, node) ->
                        node.id.toString() to index
                    }
                    val activeMessageIds = nodesSnapshot?.mapTo(HashSet(nodesSnapshot.size)) {
                        it.currentMessage.id.toString()
                    }
                    runtime.settledVisibleNodes = state.visibleKeys
                    runtime.settledEdge = state.edge
                    runtime.pool.reconcileVisible(
                        visibleNodeIds = state.visibleKeys,
                        limit = maxActiveCards,
                        viewport = viewport,
                        edge = state.edge,
                        keepAliveMarginPx = keepAliveMarginPx,
                        nodeIndexById = nodeIndexById,
                        activeMessageIds = activeMessageIds,
                        preserveActiveDuringIme = imeVisible,
                        protectedNodeId = protectedNodeId,
                    )
                    reconciledProtectedNodeId = protectedNodeId
                }
            }
        }
    }
    CompositionLocalProvider(LocalCardRuntime provides runtime) {
        Box(
            modifier = Modifier.fillMaxSize().onGloballyPositioned { coords ->
                if (!coords.isAttached) return@onGloballyPositioned
                val rect = coords.boundsInRoot()
                val next = if (rect.height > 0f) {
                    val top = rect.top + topInsetPx
                    val bottom = rect.bottom - bottomInsetPx
                    if (bottom > top) VerticalBounds(top, bottom) else VerticalBounds(rect.top, rect.bottom)
                } else {
                    null
                }
                val prev = runtime.viewportBoundsFlow.value
                val unchanged = prev == next || (
                    prev != null && next != null &&
                        abs(prev.top - next.top) <= 2f &&
                        abs(prev.bottom - next.bottom) <= 2f
                    )
                if (!unchanged) {
                    runtime.viewportBoundsFlow.value = next
                }
            },
        ) {
            content()
        }
    }
}

@Composable
internal fun ChatCardBlock(
    piece: MessagePiece.HtmlCard,
    cardKey: CardKey,
    config: CardRenderConfig,
    messageDepth: Int = 0,
) {
    val runtime = LocalCardRuntime.current
    val slotKey = remember(cardKey.messagePart, cardKey.pieceIndex) { CardKey.slot(cardKey.messagePart, cardKey.pieceIndex) }
    var expanded by rememberSaveable(slotKey.messagePart, slotKey.pieceIndex) { mutableStateOf(!piece.collapsedByDefault) }
    var source by rememberSaveable(slotKey.messagePart, slotKey.pieceIndex) { mutableStateOf(false) }
    var fullscreen by rememberSaveable(slotKey.messagePart, slotKey.pieceIndex) { mutableStateOf(false) }
    var reloadEpoch by rememberSaveable(slotKey.messagePart, slotKey.pieceIndex) { mutableIntStateOf(0) }
    var reloadRequested by remember(slotKey) { mutableStateOf(false) }

    LaunchedEffect(runtime, slotKey, expanded, fullscreen) {
        if (!expanded || fullscreen) {
            runtime?.pool?.unregisterCandidate(slotKey)
        }
    }

    val showBody = expanded && !fullscreen
    val bodyMode = when {
        !showBody -> CardBodyMode.HIDDEN
        source -> CardBodyMode.SOURCE
        else -> CardBodyMode.PREVIEW
    }
    val bodyInstance = remember(bodyMode) { Any() }
    val cardTitle = piece.localizedTitle()
    val titleTooltipState = rememberTooltipState()
    var menuExpanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .combinedClickable(
                        onClick = { expanded = !expanded },
                        onLongClick = { scope.launch { titleTooltipState.show() } },
                    )
                    .padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = HugeIcons.WebDesign01,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    TooltipBox(
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                        tooltip = {
                            PlainTooltip {
                                Text(cardTitle)
                            }
                        },
                        state = titleTooltipState,
                        enableUserInput = false,
                    ) {
                        Text(
                            text = cardTitle,
                            modifier = Modifier.fillMaxWidth(),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.MoreVertical,
                            contentDescription = stringResource(R.string.more_options),
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    DropdownMenuPopup(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                    ) {
                        DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 1)) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ex_card_fullscreen)) },
                                onClick = {
                                    menuExpanded = false
                                    fullscreen = true
                                },
                                shape = MenuDefaults.itemShape(index = 0, count = 3).shape,
                                leadingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Eye,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        stringResource(
                                            if (source) R.string.ex_card_return_to_preview else R.string.ex_card_view_source,
                                        ),
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    source = !source
                                    expanded = true
                                },
                                shape = MenuDefaults.itemShape(index = 1, count = 3).shape,
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (source) HugeIcons.View else HugeIcons.Code,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.ex_card_reload)) },
                                onClick = {
                                    menuExpanded = false
                                    reloadEpoch++
                                    reloadRequested = true
                                    source = false
                                    expanded = true
                                },
                                shape = MenuDefaults.itemShape(index = 2, count = 3).shape,
                                leadingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Refresh03,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp),
                                    )
                                },
                            )
                        }
                    }
                }
                IconButton(
                    onClick = { expanded = !expanded },
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = if (expanded) stringResource(R.string.ex_card_collapse) else stringResource(R.string.ex_card_expand),
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            SafeCardSlotLayout(
                visible = bodyMode != CardBodyMode.HIDDEN,
                slotToken = bodyInstance,
                modifier = Modifier.fillMaxWidth(),
            ) {
                when (bodyMode) {
                    CardBodyMode.HIDDEN -> Unit
                    CardBodyMode.SOURCE -> CardSource(
                        html = piece.html,
                        language = piece.sourceLanguage,
                        modifier = Modifier.padding(8.dp),
                    )
                    CardBodyMode.PREVIEW -> CardPreview(
                        html = piece.html,
                        sourceLanguage = piece.sourceLanguage,
                        cardKey = cardKey,
                        config = config,
                        title = cardTitle,
                        reloadEpoch = reloadEpoch,
                        reloadRequested = reloadRequested,
                        onReloadHandled = { reloadRequested = false },
                        messageDepth = messageDepth,
                        onRequestExpand = { fullscreen = true },
                    )
                }
            }
        }
    }
    if (fullscreen) {
        CardFullscreenDialog(piece, cardKey.copy(messagePart = cardKey.messagePart + ":fullscreen"), config) {
            fullscreen = false
        }
    }
}

@Composable
internal fun MessagePiece.HtmlCard.localizedTitle(): String =
    when (title) {
        "HTML 卡片" -> stringResource(R.string.ex_card_title)
        "SVG 卡片" -> stringResource(R.string.ex_card_svg_title)
        else -> title
    }

@Composable
internal fun CardSource(html: String, language: String = "html", modifier: Modifier = Modifier) {
    HighlightCodeBlock(code = html, language = language, modifier = modifier.fillMaxWidth(), allowPreview = false)
}

@Composable
internal fun CardPreview(
    html: String,
    cardKey: CardKey,
    config: CardRenderConfig,
    fullscreen: Boolean = false,
    modifier: Modifier = Modifier,
    title: String? = null,
    reloadEpoch: Int = 0,
    reloadRequested: Boolean = false,
    onReloadHandled: () -> Unit = {},
    messageDepth: Int = 0,
    onRequestExpand: () -> Unit = {},
    onWebViewChanged: ((WebView?) -> Unit)? = null,
    sourceLanguage: String = "html",
) {
    val runtime = LocalCardRuntime.current ?: remember(config.allowExternalResources) {
        CardRuntime(hasListHost = false)
    }
    val pool = runtime.pool
    val hostActions = LocalCardHostActions.current
    val focusManager = LocalFocusManager.current
    val latestHostActions by rememberUpdatedState(hostActions)
    val latestTitle by rememberUpdatedState(title ?: stringResource(R.string.ex_card_title))
    val latestExpand by rememberUpdatedState(onRequestExpand)
    val slotKey = remember(cardKey.messagePart, cardKey.pieceIndex) { CardKey.slot(cardKey.messagePart, cardKey.pieceIndex) }
    val lifecycle = remember(runtime, slotKey) { CardPreviewLifecycle() }
    val cardConfig = remember(config, html) { config.forCard(html) }
    val webKey = CardWebViewKey(
        card = slotKey,
        allowExternalResources = config.allowExternalResources,
        interaction = config.enableInteraction && hostActions != null,
        communityCompat = config.enableInteraction && config.enableCommunityCompat,
        conversationId = hostActions?.conversationId,
        allowedImageUrls = cardConfig.allowedImageUrls,
        allowFakeIp = cardConfig.allowFakeIp,
    )
    var crashed by remember(webKey, reloadEpoch) { mutableStateOf(false) }
    var attempt by remember(webKey) { mutableIntStateOf(0) }
    var height by remember(webKey, pool) { mutableIntStateOf(pool.height(slotKey) ?: pool.height(cardKey) ?: 132) }
    val activation = pool.activationOf(slotKey)
    val isSleeping = pool.isSleeping(slotKey)
    val cap = (LocalConfiguration.current.screenHeightDp * if (fullscreen) 0.86f else 0.65f)
        .toInt().coerceIn(48, 800)
    val cachedHeightDp = pool.height(slotKey) ?: pool.height(cardKey)
    val placeholderHeightModifier = if (cachedHeightDp != null) {
        Modifier.height(cachedHeightDp.coerceIn(minOf(80, cap), cap).dp)
    } else {
        Modifier.heightIn(min = 96.dp)
    }
    val reportBounds = if (fullscreen) Modifier else Modifier.onGloballyPositioned { coords ->
        if (!lifecycle.disposed && coords.isAttached) {
            // Keep un-clipped bounds so a narrow sliver does not count as the entire card.
            val rect = coords.findRootCoordinates().localBoundingBoxOf(coords, clipBounds = false)
            if (rect.height > 0f) pool.updateBounds(slotKey, rect.top, rect.bottom)
        }
    }

    fun activatePreview() {
        val activated = pool.tryActivateImmediately(
            slotKey,
            config.maxActiveCards,
            messageDepth,
            runtime.isScrolling,
            runtime.latestAssistantNodeId,
        )
        if (!activated) {
            if (runtime.hasListHost) {
                pool.scheduleReconcile()
            } else {
                pool.reconcileVisible(
                    runtime.settledVisibleNodes,
                    config.maxActiveCards,
                    runtime.viewportBounds,
                    runtime.settledEdge,
                    protectedNodeId = runtime.latestAssistantNodeId,
                )
            }
        }
    }

    DisposableEffect(runtime, slotKey) {
        lifecycle.disposed = false
        if (fullscreen) {
            pool.activateManual(slotKey, config.maxActiveCards, messageDepth, runtime.latestAssistantNodeId)
        } else {
            activatePreview()
        }
        onDispose {
            lifecycle.disposed = true
            if (fullscreen || !runtime.hasListHost) {
                pool.unregisterCandidate(slotKey)
            } else {
                pool.detachCandidate(slotKey)
            }
            // 绝不在 onDispose 内同步修改兄弟卡片的 active 状态，交由协程在下一帧统一协调
            pool.scheduleReconcile()
        }
    }
    LaunchedEffect(runtime, slotKey, messageDepth) {
        if (!fullscreen && !crashed) activatePreview()
    }
    var handledReloadEpoch by remember(runtime, slotKey) { mutableIntStateOf(reloadEpoch) }
    LaunchedEffect(runtime, slotKey, reloadEpoch, reloadRequested) {
        if (reloadRequested || (fullscreen && reloadEpoch != handledReloadEpoch)) {
            pool.activateManual(slotKey, config.maxActiveCards, messageDepth, runtime.latestAssistantNodeId)
            handledReloadEpoch = reloadEpoch
            onReloadHandled()
        }
    }

    val previewSlotToken = remember(crashed, activation, isSleeping) { Any() }
    val previewHostModifier = if (fullscreen && modifier != Modifier) {
        Modifier.fillMaxSize()
    } else {
        Modifier.fillMaxWidth()
    }

    SafeCardSlotLayout(
        visible = true,
        slotToken = previewSlotToken,
        modifier = previewHostModifier,
        contentModifier = previewHostModifier,
    ) {
        when {
            crashed -> {
                Column(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Alert02,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(R.string.ex_card_renderer_exited),
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f),
                            )
                            FilledTonalButton(
                                onClick = {
                                    crashed = false
                                    attempt++
                                    pool.activateManual(slotKey, config.maxActiveCards, messageDepth, runtime.latestAssistantNodeId)
                                },
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.Refresh03,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.ex_core_retry), style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                    CardSource(html, language = sourceLanguage)
                }
            }

            activation == null && !isSleeping -> {
                Box(
                    modifier = modifier.fillMaxWidth().then(placeholderHeightModifier).then(reportBounds),
                    contentAlignment = Alignment.Center,
                ) {
                    CardRenderingPill()
                }
            }

            activation == null -> {
                Box(
                    modifier = modifier
                        .then(reportBounds)
                        .fillMaxWidth()
                        .then(placeholderHeightModifier)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        onClick = {
                            attempt++
                            pool.activateManual(slotKey, config.maxActiveCards, messageDepth, runtime.latestAssistantNodeId)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CardGroupIcon(
                                icon = HugeIcons.Moon02,
                                containerColor = MaterialTheme.colorScheme.secondaryContainer,
                                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.ex_card_sleeping),
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.ex_card_wake_hint),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.primaryContainer,
                                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        imageVector = HugeIcons.Play,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.ex_card_wake),
                                        style = MaterialTheme.typography.labelMedium,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            else -> {
                val context = LocalContext.current
                val reusable = remember(runtime, slotKey, activation, webKey, reloadEpoch, context) {
                    runtime.peekRetained(slotKey, webKey, activation, reloadEpoch, context)
                }
                var permitted by remember(activation, webKey, reloadEpoch, attempt) { mutableStateOf(reusable != null) }
                var contentReady by remember(activation, webKey, reloadEpoch, attempt) {
                    mutableStateOf(reusable?.card?.isReady == true)
                }
                LaunchedEffect(activation, webKey, reloadEpoch, attempt) {
                    if (!permitted) {
                        runtime.scheduler.awaitMount()
                        permitted = true
                    }
                }
                LaunchedEffect(permitted, activation, webKey, reloadEpoch, attempt) {
                    if (permitted && !contentReady) {
                        delay(1500)
                        contentReady = true
                    }
                }

                val previewModifier = when {
                    fullscreen && modifier != Modifier -> modifier.fillMaxWidth()
                    fullscreen -> Modifier.fillMaxWidth().height(cap.dp)
                    else -> modifier.fillMaxWidth().height(height.coerceIn(48, cap).dp)
                }

                val theme = currentCardTheme()
                val webSlotToken = remember(permitted, activation, webKey, reloadEpoch, attempt) { Any() }

                Box(modifier = previewModifier.then(reportBounds)) {
                    SafeCardSlotLayout(
                        visible = permitted,
                        slotToken = webSlotToken,
                        modifier = Modifier.fillMaxSize(),
                        contentModifier = Modifier.fillMaxSize(),
                    ) {
                        val slot = remember { MountedCard() }
                        fun attachOrUpdate(container: FrameLayout) {
                            val current = slot.retained
                            val needsAttach = current == null ||
                                current.card.isDestroyed ||
                                current.card.view.parent !== container
                            if (needsAttach) {
                                val viewContext = container.context
                                val retained = runtime.peekRetained(
                                    slotKey,
                                    webKey,
                                    activation,
                                    reloadEpoch,
                                    viewContext,
                                )
                                val entry = if (retained != null) {
                                    retained.callbacks?.rebind(
                                        title = { latestTitle },
                                        actions = {
                                            latestHostActions?.takeIf { it.conversationId == webKey.conversationId }
                                        },
                                        onExpand = { latestExpand() },
                                    )
                                    retained
                                } else {
                                    var createdCard: CardWebView? = null
                                    val callbacks = if (webKey.interaction) {
                                        CardBridgeCallbackRef(
                                            title = { latestTitle },
                                            actions = {
                                                latestHostActions?.takeIf { it.conversationId == webKey.conversationId }
                                            },
                                            onExpand = { latestExpand() },
                                        )
                                    } else {
                                        null
                                    }
                                    val bridge = if (callbacks != null) {
                                        val messagePart = if (fullscreen) {
                                            cardKey.messagePart.removeSuffix(":fullscreen")
                                        } else {
                                            cardKey.messagePart
                                        }
                                        CardBridgeDispatcher(
                                            store = CardStateStore.forContext(viewContext),
                                            cardStateId = "$messagePart:${slotKey.pieceIndex}",
                                            cardTitle = { callbacks.title() },
                                            enableCommunityCompat = webKey.communityCompat,
                                            actions = {
                                                requireNotNull(callbacks.actions()) { "Card interaction is unavailable" }
                                            },
                                            onExpand = { callbacks.onExpand() },
                                            allowExternalResources = cardConfig.hasNetworkAccess,
                                            consumeRecentUserInteraction = {
                                                createdCard?.consumeRecentUserInteraction() == true
                                            },
                                            isAttached = { callbacks.attached },
                                        )
                                    } else {
                                        null
                                    }
                                    val card = CardWebView(
                                        viewContext,
                                        html,
                                        theme,
                                        config.allowExternalResources,
                                        focusManager,
                                        bridge,
                                        webKey.communityCompat,
                                        webKey.allowedImageUrls,
                                        webKey.allowFakeIp,
                                    )
                                    createdCard = card
                                    val created = RetainedCard(
                                        webKey = webKey,
                                        activation = activation,
                                        reloadEpoch = reloadEpoch,
                                        card = card,
                                        callbacks = callbacks,
                                        onDispose = { runtime.removeRetained(slotKey, it) },
                                    )
                                    if (!pool.mount(slotKey, activation, created.dispose)) {
                                        created.dispose()
                                        return
                                    }
                                    runtime.putRetained(slotKey, created)
                                    created
                                }
                                slot.retained = entry
                                val card = entry.card
                                if (card.view.parent !== container) {
                                    card.removeFromParent()
                                    // A reused container may still hold a different focused WebView.
                                    if (container.isAttachedToWindow && container.focusedChild != null) {
                                        focusManager.clearFocus(force = true)
                                    }
                                    container.removeAllViews()
                                    container.addView(card.view, FrameLayout.LayoutParams(-1, -1))
                                }
                                if (retained != null) {
                                    card.resumeForAttach()
                                }
                                onWebViewChanged?.invoke(card.view)
                                if (card.height > 0 && card.height != height) {
                                    height = card.height
                                    pool.saveHeight(slotKey, card.height)
                                }
                                if (card.isReady) {
                                    contentReady = true
                                }
                                card.onResize = {
                                    if (!lifecycle.disposed) {
                                        height = it
                                        pool.saveHeight(slotKey, it)
                                        contentReady = true
                                    }
                                }
                                card.onTouch = {
                                    if (!lifecycle.disposed) pool.touch(slotKey)
                                }
                                card.onCrash = {
                                    if (!lifecycle.disposed) {
                                        crashed = true
                                    }
                                    pool.unregisterCandidate(slotKey)
                                }
                            }
                            slot.retained?.card?.let { card ->
                                card.heightCapped = fullscreen || height >= cap
                                card.applyTheme(theme)
                                card.updateHtml(html)
                            }
                        }
                        fun detachFromContainer(container: FrameLayout) {
                            onWebViewChanged?.invoke(null)
                            val entry = slot.retained
                            slot.retained = null
                            if (entry != null) {
                                if (!fullscreen &&
                                    runtime.hasListHost &&
                                    pool.isActive(slotKey) &&
                                    runtime.isCurrentRetained(slotKey, entry)
                                ) {
                                    entry.detachFromHost(
                                        expectedParent = container,
                                        onDetachedCrash = { pool.unregisterCandidate(slotKey) },
                                    )
                                } else {
                                    val parent = entry.card.view.parent as? ViewGroup
                                    if (parent == null || parent === container) {
                                        pool.unmount(slotKey, entry.dispose)
                                    }
                                }
                            }
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { viewContext ->
                                FrameLayout(viewContext).also(::attachOrUpdate)
                            },
                            update = ::attachOrUpdate,
                            onReset = ::detachFromContainer,
                            onRelease = ::detachFromContainer,
                        )
                    }

                    AnimatedVisibility(
                        visible = !permitted || !contentReady,
                        modifier = Modifier.matchParentSize(),
                        enter = fadeIn(MaterialTheme.motionScheme.fastEffectsSpec()),
                        exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.surfaceContainerLow),
                            contentAlignment = Alignment.Center,
                        ) {
                            CardRenderingPill()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CardRenderingPill() {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
            Text(
                text = stringResource(R.string.ex_card_rendering),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

private enum class CardBodyMode {
    HIDDEN,
    PREVIEW,
    SOURCE,
}

private class CardPreviewLifecycle {
    var disposed: Boolean = false
}

internal class CardBridgeCallbackRef(
    @Volatile var title: () -> String,
    @Volatile var actions: () -> CardHostActions?,
    @Volatile var onExpand: () -> Unit,
) {
    @Volatile
    var attached: Boolean = true

    fun rebind(
        title: () -> String,
        actions: () -> CardHostActions?,
        onExpand: () -> Unit,
    ) {
        this.title = title
        this.actions = actions
        this.onExpand = onExpand
        this.attached = true
    }

    fun clearForDetach() {
        attached = false
        actions = { null }
        onExpand = {}
    }
}

internal class RetainedCard(
    val webKey: CardWebViewKey,
    val activation: Any,
    val reloadEpoch: Int,
    val card: CardWebView,
    val callbacks: CardBridgeCallbackRef?,
    private val onDispose: (RetainedCard) -> Unit,
) {
    fun detachFromHost(
        expectedParent: ViewGroup? = null,
        onDetachedCrash: () -> Unit,
    ) {
        val currentParent = card.view.parent as? ViewGroup
        if (expectedParent != null && currentParent != null && currentParent !== expectedParent) return
        card.onResize = null
        card.onTouch = null
        card.onCrash = onDetachedCrash
        callbacks?.clearForDetach()
        card.pauseForDetach(expectedParent)
    }

    val dispose: () -> Unit = {
        onDispose(this)
        callbacks?.clearForDetach()
        card.dispose()
    }
}

private class MountedCard {
    var retained: RetainedCard? = null
}

@Composable
private fun currentCardTheme(): CardTheme {
    val scheme = MaterialTheme.colorScheme
    val dark = LocalDarkMode.current
    return remember(scheme, dark) {
        CardTheme(dark, mapOf(
            "--md-background" to scheme.background.toCssHex(),
            "--md-on-background" to scheme.onBackground.toCssHex(),
            "--md-surface" to scheme.surface.toCssHex(),
            "--md-surface-container-lowest" to scheme.surfaceContainerLowest.toCssHex(),
            "--md-surface-container-low" to scheme.surfaceContainerLow.toCssHex(),
            "--md-surface-container" to scheme.surfaceContainer.toCssHex(),
            "--md-surface-container-high" to scheme.surfaceContainerHigh.toCssHex(),
            "--md-surface-container-highest" to scheme.surfaceContainerHighest.toCssHex(),
            "--md-on-surface" to scheme.onSurface.toCssHex(),
            "--md-on-surface-variant" to scheme.onSurfaceVariant.toCssHex(),
            "--md-primary" to scheme.primary.toCssHex(),
            "--md-on-primary" to scheme.onPrimary.toCssHex(),
            "--md-primary-container" to scheme.primaryContainer.toCssHex(),
            "--md-on-primary-container" to scheme.onPrimaryContainer.toCssHex(),
            "--md-secondary" to scheme.secondary.toCssHex(),
            "--md-on-secondary" to scheme.onSecondary.toCssHex(),
            "--md-secondary-container" to scheme.secondaryContainer.toCssHex(),
            "--md-on-secondary-container" to scheme.onSecondaryContainer.toCssHex(),
            "--md-tertiary" to scheme.tertiary.toCssHex(),
            "--md-on-tertiary" to scheme.onTertiary.toCssHex(),
            "--md-tertiary-container" to scheme.tertiaryContainer.toCssHex(),
            "--md-on-tertiary-container" to scheme.onTertiaryContainer.toCssHex(),
            "--md-outline" to scheme.outline.toCssHex(),
            "--md-outline-variant" to scheme.outlineVariant.toCssHex(),
            "--md-error" to scheme.error.toCssHex(),
            "--md-on-error" to scheme.onError.toCssHex(),
            "--md-error-container" to scheme.errorContainer.toCssHex(),
            "--md-on-error-container" to scheme.onErrorContainer.toCssHex(),
        ))
    }
}
