package me.rerere.rikkahub.ui.pages.chat

import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatStreamAutoScrollTest {
    @Test
    fun clickingScrollToBottomAfterScrollingUpResumesAutoFollowDuringStreaming() {
        val state = ChatStreamAutoScrollState()

        // 用户上滑取消自动跟随
        state.onUserScrollDelta(deltaY = 24f)
        state.onScrollIdle(isAtBottom = false)
        assertFalse(state.autoFollowEnabled)

        // 用户点击“回到底部”按钮
        state.onScrollToBottomRequested()
        assertTrue(state.autoFollowEnabled)

        // 流式输出单帧大幅增高（例如代码块/工具卡片使末尾超出 48dp），仍应继续自动跟随
        assertTrue(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun manualScrollBackToBottomResumesAutoFollowDuringStreaming() {
        val state = ChatStreamAutoScrollState()

        // 用户上滑取消自动跟随
        state.onUserScrollDelta(deltaY = 40f)
        state.onScrollIdle(isAtBottom = false)
        assertFalse(state.autoFollowEnabled)

        // 用户只向下滑到一半（未到底），不应恢复自动跟随
        state.onUserScrollDelta(deltaY = -30f)
        state.onScrollIdle(isAtBottom = false)
        assertFalse(state.autoFollowEnabled)

        // 用户继续向下滑到底部并停止
        state.onUserScrollDelta(deltaY = -30f)
        state.onScrollIdle(isAtBottom = true)
        assertTrue(state.autoFollowEnabled)
        assertTrue(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun manualFlingHittingBottomEdgeResumesAutoFollowEvenIfStreamingGrewDuringFling() {
        val state = ChatStreamAutoScrollState()

        // 用户上滑取消自动跟随
        state.onUserScrollDelta(deltaY = 50f)
        state.onScrollIdle(isAtBottom = false)
        assertFalse(state.autoFollowEnabled)

        // 用户向下滑并触底过滚（未消耗的负 deltaY），随后流式内容在滑停前又长出一段导致滑停时 isAtBottom=false
        state.onUserScrollDelta(deltaY = -60f)
        state.onUserOverscrollAtBottom(unconsumedDeltaY = -12f)
        state.onScrollIdle(isAtBottom = false)

        assertTrue(state.autoFollowEnabled)
        assertTrue(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun smallUpwardDragNearBottomStillCancelsAutoFollow() {
        val state = ChatStreamAutoScrollState()

        // 用户在底部轻轻向上滑（虽然滑停时仍在底部容差范围内，但用户意图是向上看，不能强行拉回）
        state.onUserScrollDelta(deltaY = 10f)
        state.onScrollIdle(isAtBottom = true)

        assertFalse(state.autoFollowEnabled)
        assertFalse(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun shortConversationAtBottomDoesNotRequestRedundantScroll() {
        val state = ChatStreamAutoScrollState()

        // 短对话无法继续向下滚动时，不应重复触发 requestScrollToItem
        assertFalse(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = false,
                hasScrollAnchor = false,
                totalItemsCount = 3,
            ),
        )
    }

    @Test
    fun isListAtBottomUsesLiveAfterContentPaddingAndChecksLastItemIndex() {
        // 已经到底（canScrollForward = false）
        assertTrue(
            isListAtBottom(
                canScrollForward = false,
                totalItemsCount = 5,
                lastVisibleItemIndex = 4,
                lastVisibleItemEndOffset = 700,
                viewportEndOffset = 900,
                afterContentPadding = 200,
                tolerancePx = 48,
            ),
        )
        // 最后一项不在可见列表中（用户停在历史消息处）
        assertFalse(
            isListAtBottom(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 2,
                lastVisibleItemEndOffset = 700,
                viewportEndOffset = 900,
                afterContentPadding = 200,
                tolerancePx = 48,
            ),
        )
        // 最后一项在容差范围内
        assertTrue(
            isListAtBottom(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 4,
                lastVisibleItemEndOffset = 720,
                viewportEndOffset = 900,
                afterContentPadding = 200,
                tolerancePx = 48,
            ),
        )
        // 最后一项超出容差范围
        assertFalse(
            isListAtBottom(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 4,
                lastVisibleItemEndOffset = 780,
                viewportEndOffset = 900,
                afterContentPadding = 200,
                tolerancePx = 48,
            ),
        )
    }

    @Test
    fun scrollAnchorCanBeClearedWhenUserReturnsToBottom() {
        val anchor = ChatScrollAnchorState(followReply = false)
        val userNode = MessageNode(
            messages = listOf(
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Text("hello")),
                ),
            ),
        )
        anchor.anchorNextUserMessage(emptyList())
        anchor.onMessagesChanged(listOf(userNode))
        assertTrue(anchor.nodeId == userNode.id)

        // 用户主动点击“回到底部”或手动滑到底部时，应可清除置顶锚点以恢复流式跟随
        anchor.clearAnchor()
        assertNull(anchor.nodeId)
        assertFalse(anchor.pinned)
    }

    @Test
    fun programmaticScrollUpDisablesAutoFollowUntilScrollToBottomRequested() {
        val state = ChatStreamAutoScrollState()

        state.onUserScrolledUpProgrammatically()
        assertFalse(state.autoFollowEnabled)
        assertFalse(
            state.shouldAutoScrollToBottom(
                loading = true,
                isScrollInProgress = false,
                canScrollForward = true,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )

        // 非手势滑动结束不应误开启自动跟随
        assertFalse(state.onScrollIdle(isAtBottom = true))
        assertFalse(state.autoFollowEnabled)

        // 点击回到底部后恢复
        state.onScrollToBottomRequested()
        assertTrue(state.autoFollowEnabled)
    }

    @Test
    fun nestedScrollConnectionIgnoresNonUserPreScrollAndTriggersCallbackOnBottomOverscroll() {
        val state = ChatStreamAutoScrollState()
        var reachedBottomCount = 0
        val connection = state.createNestedScrollConnection(
            onReachedBottom = { reachedBottomCount++ },
        )

        // 非用户输入（如 SideEffect / 程序滚动）的 onPreScroll 不应取消自动跟随
        connection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, 30f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.SideEffect,
        )
        assertTrue(state.autoFollowEnabled)

        // 用户向上滑取消自动跟随
        connection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, 30f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput,
        )
        assertFalse(state.autoFollowEnabled)

        // 用户向下滑并触底过滚，恢复自动跟随并触发 onReachedBottom 回调
        connection.onPreScroll(
            available = androidx.compose.ui.geometry.Offset(0f, -30f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput,
        )
        connection.onPostScroll(
            consumed = androidx.compose.ui.geometry.Offset(0f, -20f),
            available = androidx.compose.ui.geometry.Offset(0f, -10f),
            source = androidx.compose.ui.input.nestedscroll.NestedScrollSource.UserInput,
        )
        assertTrue(state.autoFollowEnabled)
        assertTrue(reachedBottomCount == 1)
    }
}
