package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource

private const val OVERSCROLL_BOTTOM_THRESHOLD_PX = -0.5f

/**
 * 聊天消息列表流式自动跟随底部状态机。
 *
 * - 默认开启自动跟随；
 * - 用户主动向上拖动（手指向下移动，`deltaY > 0`）时立即关闭自动跟随，避免与用户抢滚动；
 * - 用户点击“回到底部”按钮、手动下滑触底或在底部停止下滑时，恢复自动跟随。
 */
@Stable
internal class ChatStreamAutoScrollState(
    initialAutoFollow: Boolean = true,
) {
    var autoFollowEnabled: Boolean by mutableStateOf(initialAutoFollow)
        private set

    private var userScrollGestureActive = false
    private var lastUserScrollWasUpward = false

    fun onUserScrollDelta(deltaY: Float) {
        if (deltaY == 0f) return
        userScrollGestureActive = true
        if (deltaY > 0f) {
            // 手指向下拖 = 列表向历史消息方向（上方）滚动，立即取消自动跟随
            lastUserScrollWasUpward = true
            autoFollowEnabled = false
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
     * 仅在用户主动向下滑并停在底部容差内时恢复自动跟随。
     * 返回 true 表示此次停止在底部恢复了自动跟随。
     */
    fun onScrollIdle(isAtBottom: Boolean): Boolean {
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
        userScrollGestureActive = false
        lastUserScrollWasUpward = false
    }

    /** 点击回顶部/上一条、音量键上翻或从概览跳转到非末尾消息时调用。 */
    fun onUserScrolledUpProgrammatically() {
        autoFollowEnabled = false
        userScrollGestureActive = false
        lastUserScrollWasUpward = true
    }

    fun shouldAutoScrollToBottom(
        loading: Boolean,
        isScrollInProgress: Boolean,
        canScrollForward: Boolean,
        hasScrollAnchor: Boolean,
        totalItemsCount: Int,
    ): Boolean =
        autoFollowEnabled &&
            loading &&
            !isScrollInProgress &&
            !hasScrollAnchor &&
            canScrollForward &&
            totalItemsCount > 0

    fun createNestedScrollConnection(
        onReachedBottom: () -> Unit = {},
    ): NestedScrollConnection = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            if (source == NestedScrollSource.UserInput && available.y != 0f) {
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

internal data class StreamAutoScrollSnapshot(
    val isScrollInProgress: Boolean,
    val canScrollForward: Boolean,
    val loading: Boolean,
    val hasScrollAnchor: Boolean,
    val autoFollowEnabled: Boolean,
    val totalItemsCount: Int,
    val lastVisibleItemIndex: Int,
    val lastVisibleItemEndOffset: Int,
)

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
