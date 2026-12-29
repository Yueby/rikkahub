package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateMeasurement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.constrainHeight
import me.rerere.rikkahub.data.model.MessageNode
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.uuid.Uuid

private const val OVERSCROLL_BOTTOM_THRESHOLD_PX = -0.5f
private const val SMOOTH_TIME_SECONDS = 0.080f
private const val DEFAULT_FRAME_DT_SECONDS = 1f / 60f
private const val MAX_FRAME_DT_SECONDS = 0.050f
private const val SNAP_THRESHOLD_PX = 1.5f
private const val MIN_STEP_PX = 1f

/**
 * 聊天消息列表流式自动跟随底部状态机。
 *
 * - 默认开启自动跟随；
 * - 首次默认打开旧会话底部时开启贴底，等待末条异步卡片等高度变化完成后稳定停在最底；
 * - 用户主动向上拖动（手指向下移动，`deltaY > 0`）时立即关闭自动跟随，避免与用户抢滚动；
 * - 用户点击“回到底部”按钮、手动下滑触底或在底部停止下滑时，恢复自动跟随；
 * - 流式刚结束若平滑揭示或底部对齐尚未完成，允许自然收尾贴底，贴底或用户介入后立即停止。
 */
@Stable
internal class ChatStreamAutoScrollState(
    initialAutoFollow: Boolean = true,
) {
    var autoFollowEnabled: Boolean by mutableStateOf(initialAutoFollow)
        private set

    var settlingAfterStream: Boolean by mutableStateOf(false)
        private set

    var initialBottomPinned: Boolean by mutableStateOf(false)
        private set

    private var activeStreamObserved: Boolean by mutableStateOf(false)
    private var userScrollGestureActive = false
    private var lastUserScrollWasUpward = false

    /** 流式刚结束但尚未完成收尾，或已观察到活跃流式时为 true，供最后消息保持揭示裁剪。 */
    internal val hasActiveOrSettlingStream: Boolean
        get() = settlingAfterStream || activeStreamObserved

    /** 首次默认打开会话底部时开启贴底，在异步卡片多次高度变化期间持续保持底部对齐。 */
    fun onInitialOpenToBottom() {
        autoFollowEnabled = true
        initialBottomPinned = true
        userScrollGestureActive = false
        lastUserScrollWasUpward = false
        settlingAfterStream = false
    }

    /** 用户触摸列表区域（如展开思考链、切换源码、操作卡片或开始拖动）时立即解除首次打开贴底。 */
    fun onUserListInteraction() {
        initialBottomPinned = false
    }

    /** 显式跳转、恢复历史阅读位置或消息锚点接管时解除首次打开贴底。 */
    fun clearInitialBottomPin() {
        initialBottomPinned = false
    }

    fun onUserScrollDelta(deltaY: Float) {
        if (deltaY == 0f) return
        userScrollGestureActive = true
        settlingAfterStream = false
        if (deltaY > 0f) {
            // 手指向下拖 = 列表向历史消息方向（上方）滚动，立即取消自动跟随与首次贴底
            lastUserScrollWasUpward = true
            autoFollowEnabled = false
            initialBottomPinned = false
            activeStreamObserved = false
        } else {
            // 手指向上拖 = 列表向最新消息方向（下方）滚动
            lastUserScrollWasUpward = false
        }
    }

    /**
     * 用户向下拖/甩触到底部边界时，产生未消耗的负向 `unconsumedDeltaY`。
     * 返回 true 表示此次触底恢复了自动跟随（调用方可同步清除置顶锚点）。
     */
    fun onUserOverscrollAtBottom(unconsumedDeltaY: Float): Boolean {
        if (userScrollGestureActive && !lastUserScrollWasUpward && unconsumedDeltaY < OVERSCROLL_BOTTOM_THRESHOLD_PX) {
            autoFollowEnabled = true
            return true
        }
        return false
    }

    /**
     * 列表滚动停止（`isScrollInProgress` 从 true 变为 false）时调用。
     * 仅在用户主动向下滑并停在底部容差内时恢复自动跟随；
     * 若停在非底部位置（例如辅助功能/按键/程序化离开底部），同步解除首次打开贴底。
     * 返回 true 表示此次停止在底部恢复了自动跟随。
     */
    fun onScrollIdle(isAtBottom: Boolean): Boolean {
        if (!isAtBottom) {
            initialBottomPinned = false
        }
        val resumed = if (userScrollGestureActive && !lastUserScrollWasUpward && isAtBottom) {
            autoFollowEnabled = true
            true
        } else {
            false
        }
        userScrollGestureActive = false
        return resumed
    }

    /** 点击“回到底部”按钮、或 FOLLOW_REPLY 模式发送新消息时调用。 */
    fun onScrollToBottomRequested() {
        autoFollowEnabled = true
        initialBottomPinned = false
        userScrollGestureActive = false
        lastUserScrollWasUpward = false
        settlingAfterStream = false
    }

    /** 点击回顶部/上一条、音量键上翻或从概览跳转到非末尾消息时调用。 */
    fun onUserScrolledUpProgrammatically() {
        autoFollowEnabled = false
        initialBottomPinned = false
        userScrollGestureActive = false
        lastUserScrollWasUpward = true
        activeStreamObserved = false
        settlingAfterStream = false
    }

    /**
     * 在状态观测点同步流式状态：
     * 流式从活跃转为结束时，若之前正处于自动跟随底部，进入收尾阶段，
     * 允许剩余平滑揭示及结束后出现的操作栏/尾项继续贴底，贴底后停止。
     * 一旦进入流式或存在置顶锚点，立即交出首次打开贴底控制权。
     */
    internal fun onStreamObservation(
        loading: Boolean,
        hasScrollAnchor: Boolean,
    ) {
        if (loading) {
            initialBottomPinned = false
            activeStreamObserved = autoFollowEnabled && !hasScrollAnchor
            settlingAfterStream = false
        } else {
            if (hasScrollAnchor) {
                initialBottomPinned = false
            }
            if (activeStreamObserved && autoFollowEnabled && !hasScrollAnchor) {
                settlingAfterStream = true
            } else if (!autoFollowEnabled || hasScrollAnchor) {
                settlingAfterStream = false
            }
            activeStreamObserved = false
        }
    }

    /** 揭示与贴底均完成后结束收尾状态。 */
    internal fun onSettledAtBottom() {
        settlingAfterStream = false
    }

    fun shouldAutoFollow(
        loading: Boolean,
        isScrollInProgress: Boolean,
        hasScrollAnchor: Boolean,
        totalItemsCount: Int,
    ): Boolean =
        (
            (autoFollowEnabled && (loading || settlingAfterStream)) ||
                initialBottomPinned
            ) &&
            !isScrollInProgress &&
            !hasScrollAnchor &&
            totalItemsCount > 0

    /**
     * 布局 placement 阶段使用的跟随窗口判断：
     * 在 `loading` 刚转为 false 而副作用尚未切入 `settlingAfterStream` 的当帧，
     * 借助 `activeStreamObserved` 无缝衔接，避免末端瞬跳。
     */
    internal fun isFollowWindowActive(
        loading: Boolean,
        isScrollInProgress: Boolean,
        hasScrollAnchor: Boolean,
        totalItemsCount: Int,
    ): Boolean =
        autoFollowEnabled &&
            (loading || settlingAfterStream || activeStreamObserved) &&
            !isScrollInProgress &&
            !hasScrollAnchor &&
            totalItemsCount > 0

    /** 最后一条消息测量阶段的平滑揭示开关（不读取 LazyListLayoutInfo，避免触发重入测量）。 */
    internal fun isRevealWindowActive(
        loading: Boolean,
        isScrollInProgress: Boolean,
        hasScrollAnchor: Boolean,
    ): Boolean =
        autoFollowEnabled &&
            (loading || settlingAfterStream || activeStreamObserved) &&
            !isScrollInProgress &&
            !hasScrollAnchor

    fun createNestedScrollConnection(
        onReachedBottom: () -> Unit = {},
        onUserScrollStart: (deltaY: Float) -> Unit = {},
    ): NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available.y != 0f) {
                onUserScrollStart(available.y)
                onUserScrollDelta(available.y)
            }
            return Offset.Zero
        }

        override fun onPostScroll(
            consumed: Offset,
            available: Offset,
            source: NestedScrollSource,
        ): Offset {
            if (onUserOverscrollAtBottom(available.y)) {
                onReachedBottom()
            }
            return Offset.Zero
        }
    }
}

internal data class StreamAutoScrollLayoutSignature(
    val totalItemsCount: Int,
    val firstVisibleItemIndex: Int,
    val firstVisibleItemScrollOffset: Int,
    val lastVisibleItemIndex: Int,
    val lastVisibleItemEndOffset: Int,
    val viewportEndOffset: Int,
    val afterContentPadding: Int,
)

internal fun LazyListLayoutInfo.toAutoScrollLayoutSignature(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): StreamAutoScrollLayoutSignature {
    val lastVisible = visibleItemsInfo.lastOrNull()
    return StreamAutoScrollLayoutSignature(
        totalItemsCount = totalItemsCount,
        firstVisibleItemIndex = firstVisibleItemIndex,
        firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
        lastVisibleItemIndex = lastVisible?.index ?: -1,
        lastVisibleItemEndOffset = lastVisible?.let { it.offset + it.size } ?: 0,
        viewportEndOffset = viewportEndOffset,
        afterContentPadding = afterContentPadding,
    )
}

internal data class StreamAutoScrollSnapshot(
    val isScrollInProgress: Boolean,
    val canScrollForward: Boolean,
    val loading: Boolean,
    val hasScrollAnchor: Boolean,
    val autoFollowEnabled: Boolean,
    val initialBottomPinned: Boolean,
    val layoutSignature: StreamAutoScrollLayoutSignature,
)

internal sealed interface InitialChatScrollAction {
    data object None : InitialChatScrollAction
    data object OpenAtBottom : InitialChatScrollAction
    data class JumpToNode(val index: Int) : InitialChatScrollAction
    data object MarkInitializedOnly : InitialChatScrollAction
}

internal fun hasSavedChatScrollPosition(
    firstVisibleItemIndex: Int,
    firstVisibleItemScrollOffset: Int,
): Boolean = firstVisibleItemIndex > 0 || firstVisibleItemScrollOffset > 0

internal fun resolveInitialChatScrollAction(
    alreadyInitialized: Boolean,
    nodes: List<MessageNode>,
    targetNodeId: Uuid?,
    hasActiveOrPendingAnchor: Boolean,
): InitialChatScrollAction {
    if (alreadyInitialized || nodes.isEmpty()) return InitialChatScrollAction.None
    if (targetNodeId != null) {
        val index = nodes.indexOfFirst { it.id == targetNodeId }
        return if (index >= 0) {
            InitialChatScrollAction.JumpToNode(index)
        } else {
            InitialChatScrollAction.MarkInitializedOnly
        }
    }
    if (hasActiveOrPendingAnchor) {
        return InitialChatScrollAction.MarkInitializedOnly
    }
    return InitialChatScrollAction.OpenAtBottom
}

/**
 * 计算打开底部时传给 `requestScrollToItem` 的目标下标：
 * - 若当前布局已包含全部消息及尾部占位项（`totalItemsCount - 1 >= messageCount`），直接瞄准最后一项；
 * - 若列表刚从空会话切入消息、布局尚未重测新条目，用 `messageCount + 5` 交由 Compose 钳位到真正末尾。
 */
internal fun resolveBottomScrollTargetIndex(
    layoutTotalItemsCount: Int,
    messageCount: Int,
): Int {
    val layoutLastIndex = layoutTotalItemsCount - 1
    return if (layoutLastIndex >= messageCount) {
        layoutLastIndex
    } else {
        messageCount + 5
    }
}

/**
 * 基于临界阻尼追赶（critically-damped pursuit）的每帧平滑步进控制器。
 *
 * - 用于平滑推进最后一条流式消息的可见揭示高度，让长段新内容逐帧平滑上移而不瞬跳；
 * - 严格单调且不超调，帧率无关（60/90/120Hz 表现一致），并在掉帧时钳位 dt 避免瞬跳与积压；
 * - 接近目标高度时在亚像素阈值内干净收尾，避免尾段抖动或空转。
 */
internal class ChatStreamSmoothScrollFollower(
    private val smoothTimeSeconds: Float = SMOOTH_TIME_SECONDS,
    private val maxFrameDtSeconds: Float = MAX_FRAME_DT_SECONDS,
    private val defaultFrameDtSeconds: Float = DEFAULT_FRAME_DT_SECONDS,
    private val snapThresholdPx: Float = SNAP_THRESHOLD_PX,
    private val minStepPx: Float = MIN_STEP_PX,
) {
    private val omega: Float = 2f / smoothTimeSeconds

    var velocityPxPerSec: Float = 0f
        private set

    fun reset() {
        velocityPxPerSec = 0f
    }

    fun computeFrameDeltaSeconds(
        frameTimeNanos: Long,
        previousFrameNanos: Long,
    ): Float {
        if (previousFrameNanos == 0L) {
            return defaultFrameDtSeconds.coerceAtMost(maxFrameDtSeconds)
        }
        val deltaNanos = frameTimeNanos - previousFrameNanos
        if (deltaNanos <= 0L) return 0f
        return (deltaNanos / 1_000_000_000f).coerceAtMost(maxFrameDtSeconds)
    }

    fun nextStepPx(
        remainingPx: Float,
        dtSeconds: Float,
        viewportHeight: Int = Int.MAX_VALUE,
    ): Float {
        if (remainingPx <= 0f || !remainingPx.isFinite()) {
            velocityPxPerSec = 0f
            return 0f
        }
        if (remainingPx <= snapThresholdPx) {
            velocityPxPerSec = 0f
            return remainingPx
        }
        if (dtSeconds <= 0f || !dtSeconds.isFinite()) {
            return 0f
        }

        val dt = dtSeconds.coerceAtMost(maxFrameDtSeconds)
        // 速度钳位在无超调临界上界 omega * remainingPx 内：
        // 即使流式内容中途变短（如思考块折叠），也能平滑减速而不超调或回弹。
        val clampedVelocity = velocityPxPerSec.coerceIn(0f, omega * remainingPx)
        val decay = exp(-omega * dt)
        val b = omega * remainingPx - clampedVelocity
        val nextRemaining = (remainingPx + b * dt) * decay
        val rawStep = (remainingPx - nextRemaining).coerceIn(0f, remainingPx)
        val nextVelocity = ((clampedVelocity + omega * b * dt) * decay).coerceAtLeast(0f)

        // 大段代码块可能跨越多屏，即使掉帧也要限制单帧可见增长幅度。
        val maxTravel = viewportHeight.coerceAtLeast(1) * minOf(12f * dt, 0.25f)
        val step = rawStep.coerceAtMost(maxTravel).coerceAtLeast(minStepPx).coerceAtMost(remainingPx)
        velocityPxPerSec = if (remainingPx - step <= 0.01f) {
            0f
        } else {
            nextVelocity
        }
        return step
    }
}

/**
 * 最后一条流式消息的可见高度平滑揭示控制器。
 *
 * - 首次测量、切换消息/分支、取消跟随或内容变短时直接返回真实高度，不裁剪也不留白；
 * - 同一消息在自动跟随期间增高时，保持当帧可见高度不变并唤醒逐帧推进，
 *   由协程在下一帧 `withFrameNanos` 中推进可见高度并同步将列表对齐到底部，
 *   从而保证文末加载行始终贴底且正文平滑移动。
 */
@Stable
internal class ChatStreamRevealController(
    private val follower: ChatStreamSmoothScrollFollower = ChatStreamSmoothScrollFollower(),
    private val onRevealNeeded: () -> Unit = {},
) {
    private var trackedKey: Any? = null
    private var active: Boolean = false
    private var targetHeightPx: Int = 0
    private var displayedHeightFloat: Float = 0f
    private var lastReportedHeightPx: Int = 0

    var layoutHeightRevision: Int by mutableIntStateOf(0)
        private set

    val currentDisplayedHeightPx: Int
        get() = lastReportedHeightPx

    val hasPendingReveal: Boolean
        get() = active && targetHeightPx > lastReportedHeightPx

    fun resetIfTracking(key: Any) {
        if (trackedKey == key) {
            reset(notifyLayout = false)
        }
    }

    fun reset(notifyLayout: Boolean = true) {
        val wasClipping = active && lastReportedHeightPx < targetHeightPx
        trackedKey = null
        active = false
        targetHeightPx = 0
        displayedHeightFloat = 0f
        lastReportedHeightPx = 0
        follower.reset()
        if (notifyLayout && wasClipping) {
            layoutHeightRevision++
        }
    }

    /**
     * Lookahead 阶段只读查询应上报的布局高度：
     * - 同一消息处于平滑揭示窗口内时，返回 `min(lastReportedHeightPx, measuredHeightPx)`，
     *   使全局 `SharedTransitionLayout` 下的 `LazyListState.layoutInfo` 与实际渲染高度逐帧一致；
     * - 不写入目标高度、不修改控制器状态也不触发唤醒，均交由实际测量 `onMeasure` 负责。
     */
    fun peekLookaheadHeight(
        key: Any,
        measuredHeightPx: Int,
        enabled: Boolean,
    ): Int {
        val safeHeight = measuredHeightPx.coerceAtLeast(0)
        if (!enabled || !active || trackedKey != key) {
            return safeHeight
        }
        return lastReportedHeightPx.coerceIn(0, safeHeight)
    }

    fun onMeasure(
        key: Any,
        measuredHeightPx: Int,
        enabled: Boolean,
    ): Int {
        val safeHeight = measuredHeightPx.coerceAtLeast(0)
        if (!enabled) {
            trackedKey = key
            active = false
            targetHeightPx = safeHeight
            displayedHeightFloat = safeHeight.toFloat()
            lastReportedHeightPx = safeHeight
            follower.reset()
            return safeHeight
        }

        if (!active || trackedKey != key) {
            trackedKey = key
            active = true
            targetHeightPx = safeHeight
            displayedHeightFloat = safeHeight.toFloat()
            lastReportedHeightPx = safeHeight
            follower.reset()
            return safeHeight
        }

        targetHeightPx = safeHeight
        if (safeHeight <= lastReportedHeightPx || safeHeight.toFloat() <= displayedHeightFloat) {
            val shrank = safeHeight < lastReportedHeightPx
            displayedHeightFloat = safeHeight.toFloat()
            lastReportedHeightPx = safeHeight
            if (shrank) {
                follower.reset()
            }
            return safeHeight
        }

        onRevealNeeded()
        return lastReportedHeightPx.coerceIn(0, safeHeight)
    }

    fun computeFrameDeltaSeconds(
        frameTimeNanos: Long,
        previousFrameNanos: Long,
    ): Float = follower.computeFrameDeltaSeconds(
        frameTimeNanos = frameTimeNanos,
        previousFrameNanos = previousFrameNanos,
    )

    /** 推进一帧平滑揭示高度，返回本帧新增的整数像素高度（>= 0）。 */
    fun advanceFrame(
        dtSeconds: Float,
        viewportHeight: Int,
    ): Int {
        if (!active) return 0
        val remaining = targetHeightPx.toFloat() - displayedHeightFloat
        if (remaining <= 0f) {
            if (lastReportedHeightPx < targetHeightPx) {
                val delta = targetHeightPx - lastReportedHeightPx
                lastReportedHeightPx = targetHeightPx
                displayedHeightFloat = targetHeightPx.toFloat()
                layoutHeightRevision++
                return delta
            }
            return 0
        }

        val step = follower.nextStepPx(
            remainingPx = remaining,
            dtSeconds = dtSeconds,
            viewportHeight = viewportHeight,
        )
        if (step <= 0f) return 0

        val nextDisplayed = (displayedHeightFloat + step).coerceAtMost(targetHeightPx.toFloat())
        displayedHeightFloat = nextDisplayed
        val nextInt = nextDisplayed.roundToInt().coerceIn(lastReportedHeightPx, targetHeightPx)
        val delta = nextInt - lastReportedHeightPx
        if (delta > 0) {
            lastReportedHeightPx = nextInt
            layoutHeightRevision++
        }
        return delta
    }
}

/** 记录当帧 placement 已施加的底部补偿量，便于用户突然介入触摸时无缝交给 LazyListState。 */
@Stable
internal class ChatStreamBottomAlignState {
    var lastCompensationPx: Int = 0

    fun consumeCompensationPx(): Int {
        val value = lastCompensationPx
        lastCompensationPx = 0
        return value
    }

    fun clear() {
        lastCompensationPx = 0
    }
}

internal fun Modifier.chatStreamRevealHeight(
    controller: ChatStreamRevealController,
    messageKey: Any,
    clip: Boolean,
    isEnabled: () -> Boolean,
): Modifier {
    val base = if (clip) this.clipToBounds() else this
    return base then ChatStreamRevealHeightElement(
        controller = controller,
        messageKey = messageKey,
        isEnabled = isEnabled,
    )
}

private data class ChatStreamRevealHeightElement(
    val controller: ChatStreamRevealController,
    val messageKey: Any,
    val isEnabled: () -> Boolean,
) : ModifierNodeElement<ChatStreamRevealHeightNode>() {
    override fun create(): ChatStreamRevealHeightNode = ChatStreamRevealHeightNode(
        controller = controller,
        messageKey = messageKey,
        isEnabled = isEnabled,
    )

    override fun update(node: ChatStreamRevealHeightNode) {
        val keyChanged = node.controller !== controller || node.messageKey != messageKey
        node.controller = controller
        node.messageKey = messageKey
        node.isEnabled = isEnabled
        if (keyChanged) {
            node.invalidateMeasurement()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chatStreamRevealHeight"
        properties["messageKey"] = messageKey
    }
}

private class ChatStreamRevealHeightNode(
    var controller: ChatStreamRevealController,
    var messageKey: Any,
    var isEnabled: () -> Boolean,
) : Modifier.Node(), LayoutModifierNode {
    override fun onReset() {
        controller.resetIfTracking(messageKey)
    }

    override fun onDetach() {
        controller.resetIfTracking(messageKey)
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        // 读取版本号与跟随开关，使 lookahead 与实际测量同步重测，不触发消息内容重组
        controller.layoutHeightRevision
        val enabled = isEnabled()
        val resolvedHeight = if (isLookingAhead) {
            controller.peekLookaheadHeight(
                key = messageKey,
                measuredHeightPx = placeable.height,
                enabled = enabled,
            )
        } else {
            controller.onMeasure(
                key = messageKey,
                measuredHeightPx = placeable.height,
                enabled = enabled,
            )
        }
        val layoutHeight = constraints.constrainHeight(resolvedHeight)
        return layout(placeable.width, layoutHeight) {
            placeable.placeRelative(0, 0)
        }
    }
}

internal fun Modifier.chatStreamBottomAlign(
    listState: LazyListState,
    alignState: ChatStreamBottomAlignState,
    tailSpacerHeightPx: Int,
    isEnabled: () -> Boolean,
    onOverflowDetected: () -> Unit,
): Modifier = this then ChatStreamBottomAlignElement(
    listState = listState,
    alignState = alignState,
    tailSpacerHeightPx = tailSpacerHeightPx,
    isEnabled = isEnabled,
    onOverflowDetected = onOverflowDetected,
)

private data class ChatStreamBottomAlignElement(
    val listState: LazyListState,
    val alignState: ChatStreamBottomAlignState,
    val tailSpacerHeightPx: Int,
    val isEnabled: () -> Boolean,
    val onOverflowDetected: () -> Unit,
) : ModifierNodeElement<ChatStreamBottomAlignNode>() {
    override fun create(): ChatStreamBottomAlignNode = ChatStreamBottomAlignNode(
        listState = listState,
        alignState = alignState,
        tailSpacerHeightPx = tailSpacerHeightPx,
        isEnabled = isEnabled,
        onOverflowDetected = onOverflowDetected,
    )

    override fun update(node: ChatStreamBottomAlignNode) {
        val layoutInputsChanged = node.listState !== listState ||
            node.alignState !== alignState ||
            node.tailSpacerHeightPx != tailSpacerHeightPx
        node.listState = listState
        node.alignState = alignState
        node.tailSpacerHeightPx = tailSpacerHeightPx
        node.isEnabled = isEnabled
        node.onOverflowDetected = onOverflowDetected
        if (layoutInputsChanged) {
            node.invalidateMeasurement()
        }
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "chatStreamBottomAlign"
        properties["tailSpacerHeightPx"] = tailSpacerHeightPx
    }
}

private class ChatStreamBottomAlignNode(
    var listState: LazyListState,
    var alignState: ChatStreamBottomAlignState,
    var tailSpacerHeightPx: Int,
    var isEnabled: () -> Boolean,
    var onOverflowDetected: () -> Unit,
) : Modifier.Node(), LayoutModifierNode {
    override fun onReset() {
        alignState.clear()
    }

    override fun onDetach() {
        alignState.clear()
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        if (isLookingAhead) {
            return layout(placeable.width, placeable.height) {
                placeable.place(0, 0)
            }
        }
        return layout(placeable.width, placeable.height) {
            // 仅在 placement 阶段读取 LazyListLayoutInfo（此时测量已结束），避免重入 measure
            val compensationPx = if (isEnabled()) {
                computeBottomPlacementCompensationPx(
                    layoutInfo = listState.layoutInfo,
                    canScrollForward = listState.canScrollForward,
                    tailSpacerHeightPx = tailSpacerHeightPx,
                )
            } else {
                0
            }
            alignState.lastCompensationPx = compensationPx
            if (compensationPx > 0) {
                onOverflowDetected()
            }
            placeable.place(0, -compensationPx)
        }
    }
}

/**
 * 计算当帧 placement 需要向上补偿的末端溢出像素：
 * - 未满屏（`!canScrollForward`）或手动停在历史消息（最后消息项不在视口内）时返回 0；
 * - 固定尾占位项已被挤出视口外但倒数第二项（最后消息或提示项）可见时，
 *   按 `mainAxisItemSpacing + tailSpacerHeightPx` 精确补齐末端位置；
 * - 补偿上限钳位在 `afterContentPadding + mainAxisItemSpacing + tailSpacerHeightPx`，
 *   确保列表底部裁剪边界不会上移到可见内容区造成底部露白。
 */
internal fun computeBottomPlacementCompensationPx(
    layoutInfo: LazyListLayoutInfo,
    canScrollForward: Boolean,
    tailSpacerHeightPx: Int,
): Int {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    return computeBottomPlacementCompensationPx(
        canScrollForward = canScrollForward,
        totalItemsCount = layoutInfo.totalItemsCount,
        lastVisibleItemIndex = lastVisible?.index,
        lastVisibleItemEndOffset = lastVisible?.let { it.offset + it.size },
        viewportEndOffset = layoutInfo.viewportEndOffset,
        afterContentPadding = layoutInfo.afterContentPadding,
        mainAxisItemSpacing = layoutInfo.mainAxisItemSpacing,
        tailSpacerHeightPx = tailSpacerHeightPx,
    )
}

internal fun computeBottomPlacementCompensationPx(
    canScrollForward: Boolean,
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemEndOffset: Int?,
    viewportEndOffset: Int,
    afterContentPadding: Int,
    mainAxisItemSpacing: Int,
    tailSpacerHeightPx: Int,
): Int {
    if (!canScrollForward || totalItemsCount <= 0) return 0
    if (lastVisibleItemIndex == null || lastVisibleItemEndOffset == null) return 0
    val lastItemIndex = totalItemsCount - 1
    val spacing = mainAxisItemSpacing.coerceAtLeast(0)
    val spacer = tailSpacerHeightPx.coerceAtLeast(0)
    val trueEndOffset = when {
        lastVisibleItemIndex >= lastItemIndex -> lastVisibleItemEndOffset
        lastVisibleItemIndex == lastItemIndex - 1 -> lastVisibleItemEndOffset + spacing + spacer
        else -> return 0
    }
    val bottomEdge = viewportEndOffset - afterContentPadding
    val overflow = (trueEndOffset - bottomEdge).coerceAtLeast(0)
    val maxSafeCompensation = (afterContentPadding + spacing + spacer).coerceAtLeast(0)
    return overflow.coerceAtMost(maxSafeCompensation)
}

/**
 * 判断最后一条消息本帧增高 `addedHeightPx` 后是否会越过底部内容边界。
 * 未满屏且增高后仍不越界时无需触发 `LazyListState` 同步滚底。
 */
internal fun willGrowthOverflowBottom(
    layoutInfo: LazyListLayoutInfo,
    canScrollForward: Boolean,
    addedHeightPx: Int,
): Boolean {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    return willGrowthOverflowBottom(
        canScrollForward = canScrollForward,
        totalItemsCount = layoutInfo.totalItemsCount,
        lastVisibleItemIndex = lastVisible?.index,
        lastVisibleItemEndOffset = lastVisible?.let { it.offset + it.size },
        viewportEndOffset = layoutInfo.viewportEndOffset,
        afterContentPadding = layoutInfo.afterContentPadding,
        addedHeightPx = addedHeightPx,
    )
}

internal fun willGrowthOverflowBottom(
    canScrollForward: Boolean,
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemEndOffset: Int?,
    viewportEndOffset: Int,
    afterContentPadding: Int,
    addedHeightPx: Int,
): Boolean {
    if (totalItemsCount <= 0) return false
    if (canScrollForward) return true
    if (addedHeightPx <= 0) return false
    if (lastVisibleItemIndex == null || lastVisibleItemEndOffset == null) return false
    if (lastVisibleItemIndex < totalItemsCount - 1) return true
    val bottomEdge = viewportEndOffset - afterContentPadding
    return lastVisibleItemEndOffset + addedHeightPx > bottomEdge
}

internal fun isListAtBottom(
    layoutInfo: LazyListLayoutInfo,
    canScrollForward: Boolean,
    tolerancePx: Int,
): Boolean {
    val lastVisible = layoutInfo.visibleItemsInfo.lastOrNull()
    return isListAtBottom(
        canScrollForward = canScrollForward,
        totalItemsCount = layoutInfo.totalItemsCount,
        lastVisibleItemIndex = lastVisible?.index,
        lastVisibleItemEndOffset = lastVisible?.let { it.offset + it.size },
        viewportEndOffset = layoutInfo.viewportEndOffset,
        afterContentPadding = layoutInfo.afterContentPadding,
        tolerancePx = tolerancePx,
    )
}

internal fun isListAtBottom(
    canScrollForward: Boolean,
    totalItemsCount: Int,
    lastVisibleItemIndex: Int?,
    lastVisibleItemEndOffset: Int?,
    viewportEndOffset: Int,
    afterContentPadding: Int,
    tolerancePx: Int,
): Boolean {
    if (totalItemsCount <= 0) return true
    if (!canScrollForward) return true
    if (lastVisibleItemIndex == null || lastVisibleItemEndOffset == null) return false
    if (lastVisibleItemIndex < totalItemsCount - 1) return false
    val bottomEdge = viewportEndOffset - afterContentPadding
    return lastVisibleItemEndOffset <= bottomEdge + tolerancePx
}
