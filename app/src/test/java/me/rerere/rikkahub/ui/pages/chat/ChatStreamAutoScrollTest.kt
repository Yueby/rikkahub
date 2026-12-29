package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.uuid.Uuid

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

        assertTrue(
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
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
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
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
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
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
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun emptyListDoesNotAutoFollow() {
        val state = ChatStreamAutoScrollState()

        assertFalse(
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 0,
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
            state.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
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
    fun nestedScrollConnectionIgnoresNonUserPreScrollAndTriggersCallbacks() {
        val state = ChatStreamAutoScrollState()
        var reachedBottomCount = 0
        val userDeltas = mutableListOf<Float>()
        val connection = state.createNestedScrollConnection(
            onReachedBottom = { reachedBottomCount++ },
            onUserScrollStart = { userDeltas += it },
        )

        // 非用户输入（如 SideEffect / 程序滚动）的 onPreScroll 不应取消自动跟随
        connection.onPreScroll(
            available = Offset(0f, 30f),
            source = NestedScrollSource.SideEffect,
        )
        assertTrue(state.autoFollowEnabled)
        assertTrue(userDeltas.isEmpty())

        // 用户向上滑取消自动跟随并触发开始回调
        connection.onPreScroll(
            available = Offset(0f, 30f),
            source = NestedScrollSource.UserInput,
        )
        assertFalse(state.autoFollowEnabled)
        assertEquals(listOf(30f), userDeltas)

        // 用户向下滑并触底过滚，恢复自动跟随并触发 onReachedBottom 回调
        connection.onPreScroll(
            available = Offset(0f, -30f),
            source = NestedScrollSource.UserInput,
        )
        connection.onPostScroll(
            consumed = Offset(0f, -20f),
            available = Offset(0f, -10f),
            source = NestedScrollSource.UserInput,
        )
        assertTrue(state.autoFollowEnabled)
        assertEquals(1, reachedBottomCount)
        assertEquals(listOf(30f, -30f), userDeltas)
    }

    @Test
    fun smoothFollowerGlidesLongBurstWithoutSingleFrameSnapAndLandsAtExactTarget() {
        val follower = ChatStreamSmoothScrollFollower()
        var remaining = 420f
        val frameDt = 1f / 60f
        val steps = mutableListOf<Float>()

        var frames = 0
        while (remaining > 0f && frames < 40) {
            val step = follower.nextStepPx(
                remainingPx = remaining,
                dtSeconds = frameDt,
            )
            assertTrue("Step must make positive progress: $step", step > 0f)
            assertTrue("Step must never overshoot remaining ($step > $remaining)", step <= remaining)
            steps += step
            remaining -= step
            frames++
        }

        // 首帧不应把长串文本一次性瞬跳到目标高度
        assertTrue("First frame should ease in smoothly instead of snapping", steps.first() < 80f)
        // 应在有限帧数内平滑收敛至精确目标，且结束时速度归零
        assertEquals(0f, remaining, 0.001f)
        assertTrue("Should settle promptly across multiple frames, got $frames", frames in 8..30)
        assertEquals(0f, follower.velocityPxPerSec, 0.001f)
    }

    @Test
    fun hugeBurstKeepsFrameTravelBounded() {
        val follower = ChatStreamSmoothScrollFollower()
        repeat(5) {
            val step = follower.nextStepPx(100_000f, 0.05f, viewportHeight = 800)
            assertTrue("Bounded travel expected in [1, 200], got $step", step in 1f..200f)
        }
    }

    @Test
    fun smoothFollowerProgressIsConsistentAcross60HzAnd120Hz() {
        val follower60 = ChatStreamSmoothScrollFollower()
        var remaining60 = 300f
        repeat(6) {
            remaining60 -= follower60.nextStepPx(
                remainingPx = remaining60,
                dtSeconds = 1f / 60f,
            )
        }

        val follower120 = ChatStreamSmoothScrollFollower()
        var remaining120 = 300f
        repeat(12) {
            remaining120 -= follower120.nextStepPx(
                remainingPx = remaining120,
                dtSeconds = 1f / 120f,
            )
        }

        val moved60 = 300f - remaining60
        val moved120 = 300f - remaining120
        assertTrue(
            "60Hz ($moved60) and 120Hz ($moved120) should advance consistently over 100ms",
            abs(moved60 - moved120) < 10f,
        )
    }

    @Test
    fun smoothFollowerPreservesVelocityAcrossContinuousBurstsWithoutLagBacklog() {
        val follower = ChatStreamSmoothScrollFollower()
        var remaining = 0f
        val frameDt = 1f / 60f

        // 模拟每 6 帧（100ms）涌入 120px 新文本块，持续 1 秒（共 1200px）
        repeat(10) { burstIndex ->
            remaining += 120f
            if (burstIndex > 0) {
                assertTrue(
                    "Continuous streaming should preserve momentum instead of restarting from 0",
                    follower.velocityPxPerSec > 0f,
                )
            }
            repeat(6) {
                val step = follower.nextStepPx(
                    remainingPx = remaining,
                    dtSeconds = frameDt,
                )
                remaining -= step
            }
        }

        // 流式揭示过程不应积压成多屏延迟
        assertTrue("Remaining gap after steady bursts should stay bounded, was $remaining", remaining < 140f)

        // 停止新增文本后继续平滑收尾至 0
        var settleFrames = 0
        while (remaining > 0f && settleFrames < 30) {
            remaining -= follower.nextStepPx(
                remainingPx = remaining,
                dtSeconds = frameDt,
            )
            settleFrames++
        }
        assertEquals(0f, remaining, 0.001f)
        assertEquals(0f, follower.velocityPxPerSec, 0.001f)
    }

    @Test
    fun smoothFollowerClampsLargeFrameDropsAndHandlesNonMonotonicTimestamps() {
        val follower = ChatStreamSmoothScrollFollower()

        // 首帧使用默认帧时长
        val firstDt = follower.computeFrameDeltaSeconds(frameTimeNanos = 1_000_000_000L, previousFrameNanos = 0L)
        assertEquals(1f / 60f, firstDt, 0.0001f)

        // 重复或倒退的时间戳返回 0，避免异常步进
        assertEquals(0f, follower.computeFrameDeltaSeconds(1_000_000_000L, 1_000_000_000L), 0.0001f)
        assertEquals(0f, follower.computeFrameDeltaSeconds(900_000_000L, 1_000_000_000L), 0.0001f)

        // 250ms 掉帧被钳位至 50ms，恢复帧仍平滑推进而不瞬跳整段
        val stalledDt = follower.computeFrameDeltaSeconds(
            frameTimeNanos = 1_250_000_000L,
            previousFrameNanos = 1_000_000_000L,
        )
        assertEquals(0.050f, stalledDt, 0.0001f)

        val recoveryStep = follower.nextStepPx(
            remainingPx = 500f,
            dtSeconds = stalledDt,
        )
        assertTrue(
            "Recovery step should advance meaningfully without snapping all 500px: $recoveryStep",
            recoveryStep in 100f..250f,
        )
    }

    @Test
    fun smoothFollowerNeverOvershootsWhenStreamingContentShrinksMidChase() {
        val follower = ChatStreamSmoothScrollFollower()
        // 先加速追赶大段新内容
        repeat(3) {
            follower.nextStepPx(remainingPx = 500f, dtSeconds = 1f / 60f)
        }
        assertTrue(follower.velocityPxPerSec > 1000f)

        // 思考块折叠导致剩余高度骤降到 18px，绝不可超调或出现负步长
        val step = follower.nextStepPx(
            remainingPx = 18f,
            dtSeconds = 1f / 60f,
        )
        assertTrue("Step must stay within (0, 18], got $step", step > 0f && step <= 18f)
    }

    @Test
    fun revealControllerHoldsBurstOnMeasureFrameAndRevealsSmoothlyAcrossFrames() {
        var wakeCount = 0
        val controller = ChatStreamRevealController(
            onRevealNeeded = { wakeCount++ },
        )

        // 首次测量直接返回真实高度，短内容不被隐藏
        assertEquals(80, controller.onMeasure(key = "msg-1", measuredHeightPx = 80, enabled = true))
        assertFalse(controller.hasPendingReveal)
        assertEquals(0, wakeCount)

        // 一次到达大量文本（80 -> 680）：当帧保持 80px，唤醒逐帧平滑揭示，不向下挤出加载行
        assertEquals(80, controller.onMeasure(key = "msg-1", measuredHeightPx = 680, enabled = true))
        assertTrue(controller.hasPendingReveal)
        assertEquals(1, wakeCount)

        val heights = mutableListOf<Int>()
        var frames = 0
        while (controller.hasPendingReveal && frames < 40) {
            val delta = controller.advanceFrame(dtSeconds = 1f / 60f, viewportHeight = 800)
            assertTrue("Each reveal frame should strictly increase height: $delta", delta > 0)
            val measured = controller.onMeasure(key = "msg-1", measuredHeightPx = 680, enabled = true)
            heights += measured
            frames++
        }

        assertEquals(680, controller.currentDisplayedHeightPx)
        assertFalse(controller.hasPendingReveal)
        assertTrue("Burst should reveal across multiple intermediate heights: $heights", heights.size in 8..30)
        assertTrue("First frame should advance gradually, got ${heights.first()}", heights.first() < 200)
    }

    @Test
    fun revealControllerSnapsOnShrinkBranchSwitchOrDisableWithoutBlankGap() {
        val controller = ChatStreamRevealController()
        assertEquals(100, controller.onMeasure(key = "msg-1", measuredHeightPx = 100, enabled = true))
        assertEquals(100, controller.onMeasure(key = "msg-1", measuredHeightPx = 500, enabled = true))
        assertTrue(controller.hasPendingReveal)

        // 推进几帧到中间高度
        repeat(3) {
            controller.advanceFrame(dtSeconds = 1f / 60f, viewportHeight = 800)
        }
        val midHeight = controller.currentDisplayedHeightPx
        assertTrue(midHeight in 101..499)

        // 1. 思考块折叠导致高度变短 -> 立即回落到真实高度，不留底部空白
        assertEquals(120, controller.onMeasure(key = "msg-1", measuredHeightPx = 120, enabled = true))
        assertFalse(controller.hasPendingReveal)

        // 2. 再次增高后切换回复分支 -> 直接显示新分支真实高度
        assertEquals(120, controller.onMeasure(key = "msg-1", measuredHeightPx = 420, enabled = true))
        assertEquals(260, controller.onMeasure(key = "msg-2", measuredHeightPx = 260, enabled = true))
        assertFalse(controller.hasPendingReveal)

        // 3. 增高途中取消自动跟随（上滑/锚点）或 reset -> 立即释放裁剪
        assertEquals(260, controller.onMeasure(key = "msg-2", measuredHeightPx = 700, enabled = true))
        val revisionBeforeReset = controller.layoutHeightRevision
        controller.reset()
        assertEquals(revisionBeforeReset + 1, controller.layoutHeightRevision)
        assertEquals(700, controller.onMeasure(key = "msg-2", measuredHeightPx = 700, enabled = false))
    }

    @Test
    fun revealControllerResetIfTrackingDoesNotClobberNewLastMessage() {
        val controller = ChatStreamRevealController()
        assertEquals(100, controller.onMeasure(key = "msg-1", measuredHeightPx = 100, enabled = true))
        // 新消息接管末尾并开始平滑揭示
        assertEquals(60, controller.onMeasure(key = "msg-2", measuredHeightPx = 60, enabled = true))
        assertEquals(60, controller.onMeasure(key = "msg-2", measuredHeightPx = 300, enabled = true))
        assertTrue(controller.hasPendingReveal)

        // 旧消息节点 detach 不得清掉 msg-2 的揭示状态
        controller.resetIfTracking("msg-1")
        assertTrue(controller.hasPendingReveal)
        assertEquals(60, controller.currentDisplayedHeightPx)

        // 当前跟踪的消息节点 detach 时才重置
        controller.resetIfTracking("msg-2")
        assertFalse(controller.hasPendingReveal)
    }

    @Test
    fun revealControllerLookaheadMatchesRevealedHeightReadOnlyWithoutPrematureJump() {
        var wakeCount = 0
        val controller = ChatStreamRevealController(
            onRevealNeeded = { wakeCount++ },
        )

        // 首次测量前 lookahead 直接返回真实高度，且不写入状态或唤醒
        assertEquals(120, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 120, enabled = true))
        assertFalse(controller.hasPendingReveal)
        assertEquals(0, controller.currentDisplayedHeightPx)
        assertEquals(0, wakeCount)

        // 实际首次测量建立基准高度 120
        assertEquals(120, controller.onMeasure(key = "msg-1", measuredHeightPx = 120, enabled = true))
        assertEquals(0, wakeCount)

        // 新分块到达（120 -> 294，+174px）：lookahead 必须保持已揭示高度 120，且只读不触发唤醒
        assertEquals(120, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 294, enabled = true))
        assertFalse(controller.hasPendingReveal)
        assertEquals(0, wakeCount)

        // 实际测量负责写入目标高度并唤醒逐帧揭示，返回一致的 120
        assertEquals(120, controller.onMeasure(key = "msg-1", measuredHeightPx = 294, enabled = true))
        assertTrue(controller.hasPendingReveal)
        assertEquals(1, wakeCount)

        // 推进一帧后，lookahead 与实际测量同步递增到同一已揭示高度
        val delta = controller.advanceFrame(dtSeconds = 1f / 60f, viewportHeight = 800)
        assertTrue(delta > 0)
        val expectedHeight = 120 + delta
        assertEquals(
            expectedHeight,
            controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 294, enabled = true)
        )
        assertEquals(expectedHeight, controller.onMeasure(key = "msg-1", measuredHeightPx = 294, enabled = true))

        // 内容变短（如思考块折叠）时，lookahead 取 min(已揭示, 实测) 且不改写控制器内部状态
        assertEquals(90, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 90, enabled = true))
        assertEquals(expectedHeight, controller.currentDisplayedHeightPx)
        assertTrue(controller.hasPendingReveal)

        // 切换消息、停用跟随或重置后，lookahead 直接透传实测高度
        assertEquals(400, controller.peekLookaheadHeight(key = "msg-2", measuredHeightPx = 400, enabled = true))
        assertEquals(294, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 294, enabled = false))
        controller.reset()
        assertEquals(294, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = 294, enabled = true))
        assertEquals(0, controller.peekLookaheadHeight(key = "msg-1", measuredHeightPx = -12, enabled = true))
    }

    @Test
    fun bottomPlacementCompensationRespectsTailSpacerSpacingUnfilledAndHistoryBrowsing() {
        // 1. 未满屏（canScrollForward = false）绝不补偿
        assertEquals(
            0,
            computeBottomPlacementCompensationPx(
                canScrollForward = false,
                totalItemsCount = 3,
                lastVisibleItemIndex = 2,
                lastVisibleItemEndOffset = 320,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                mainAxisItemSpacing = 36,
                tailSpacerHeightPx = 15,
            ),
        )

        // 2. 尾占位（最后一项）仍在视口内时，精确补偿其超出 bottomEdge 的像素
        // bottomEdge = 900 - 160 = 740, overflow = 795 - 740 = 55
        assertEquals(
            55,
            computeBottomPlacementCompensationPx(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 4,
                lastVisibleItemEndOffset = 795,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                mainAxisItemSpacing = 36,
                tailSpacerHeightPx = 15,
            ),
        )

        // 3. 固定尾占位被挤出视口外，但最后消息项（totalItemsCount - 2）可见时，
        //    必须计入 mainAxisItemSpacing + tailSpacerHeightPx 精确对齐到底部
        // bottomEdge = 740, trueEnd = 860 + 36 + 15 = 911, overflow = 171 <= maxSafe (160 + 36 + 15 = 211)
        assertEquals(
            171,
            computeBottomPlacementCompensationPx(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 3,
                lastVisibleItemEndOffset = 860,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                mainAxisItemSpacing = 36,
                tailSpacerHeightPx = 15,
            ),
        )

        // 4. 极端单帧大幅溢出超过安全缓冲时，钳位到 afterContentPadding + spacing + tailSpacer，
        //    防止列表底部裁剪边界上移到可见区露白
        assertEquals(
            211,
            computeBottomPlacementCompensationPx(
                canScrollForward = true,
                totalItemsCount = 5,
                lastVisibleItemIndex = 3,
                lastVisibleItemEndOffset = 1200,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                mainAxisItemSpacing = 36,
                tailSpacerHeightPx = 15,
            ),
        )

        // 5. 手动翻历史（倒数第二项都不在视口内）绝不补偿
        assertEquals(
            0,
            computeBottomPlacementCompensationPx(
                canScrollForward = true,
                totalItemsCount = 10,
                lastVisibleItemIndex = 4,
                lastVisibleItemEndOffset = 920,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                mainAxisItemSpacing = 36,
                tailSpacerHeightPx = 15,
            ),
        )
    }

    @Test
    fun willGrowthOverflowBottomDetectsShortToFullViewportCrossing() {
        // 短对话增高后仍未到 bottomEdge (900 - 160 = 740) -> 无需滚动
        assertFalse(
            willGrowthOverflowBottom(
                canScrollForward = false,
                totalItemsCount = 2,
                lastVisibleItemIndex = 1,
                lastVisibleItemEndOffset = 400,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                addedHeightPx = 120,
            ),
        )

        // 本帧揭示高度刚好跨过 bottomEdge (700 + 80 = 780 > 740) -> 同帧触发贴底同步
        assertTrue(
            willGrowthOverflowBottom(
                canScrollForward = false,
                totalItemsCount = 2,
                lastVisibleItemIndex = 1,
                lastVisibleItemEndOffset = 700,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                addedHeightPx = 80,
            ),
        )

        // 已贴底时哪怕增长 1px 也立即同步
        assertTrue(
            willGrowthOverflowBottom(
                canScrollForward = false,
                totalItemsCount = 2,
                lastVisibleItemIndex = 1,
                lastVisibleItemEndOffset = 740,
                viewportEndOffset = 900,
                afterContentPadding = 160,
                addedHeightPx = 1,
            ),
        )
    }

    @Test
    fun bottomAlignStateConsumesPendingCompensationOnceForTouchHandoff() {
        val alignState = ChatStreamBottomAlignState()
        alignState.lastCompensationPx = 148
        assertEquals(148, alignState.consumeCompensationPx())
        assertEquals(0, alignState.consumeCompensationPx())
    }

    @Test
    fun streamFinishSettlesSmoothlyOnlyWhenActivelyFollowingAndStopsAfterLanding() {
        val state = ChatStreamAutoScrollState()

        // 流式进行中处于自动跟随
        state.onStreamObservation(loading = true, hasScrollAnchor = false)

        // loading 刚翻转为 false 但副作用尚未切入 settlingAfterStream 的当帧，布局窗口仍无缝衔接
        assertTrue(
            state.isFollowWindowActive(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
        assertTrue(
            state.isRevealWindowActive(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
            ),
        )

        // 副作用观测到流式结束，切入收尾状态，允许剩余揭示和结束后的操作栏/尾项继续平滑贴底
        state.onStreamObservation(loading = false, hasScrollAnchor = false)
        assertTrue(state.settlingAfterStream)
        assertTrue(
            state.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )

        // 贴底完成后结束收尾，后续非流式阶段（如手动展开卡片）不再误触发自动滚底
        state.onSettledAtBottom()
        state.onStreamObservation(loading = false, hasScrollAnchor = false)
        assertFalse(state.settlingAfterStream)
        assertFalse(
            state.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
        assertFalse(
            state.isFollowWindowActive(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun streamFinishDoesNotSettleWhenPausedByUserOrAnchoredOrInterruptedByGesture() {
        // 1. 流式途中用户已上滑暂停 -> 流式结束时不拉回底部
        val pausedState = ChatStreamAutoScrollState()
        pausedState.onStreamObservation(loading = true, hasScrollAnchor = false)
        pausedState.onUserScrollDelta(deltaY = 24f)
        pausedState.onStreamObservation(loading = false, hasScrollAnchor = false)
        assertFalse(
            pausedState.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )

        // 2. 置顶用户消息模式下 -> 流式结束时不破坏锚点
        val anchoredState = ChatStreamAutoScrollState()
        anchoredState.onStreamObservation(loading = true, hasScrollAnchor = true)
        anchoredState.onStreamObservation(loading = false, hasScrollAnchor = true)
        assertFalse(
            anchoredState.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )

        // 3. 收尾滑行期间用户主动介入拖动 -> 立即让出滚动权
        val interruptedState = ChatStreamAutoScrollState()
        interruptedState.onStreamObservation(loading = true, hasScrollAnchor = false)
        interruptedState.onStreamObservation(loading = false, hasScrollAnchor = false)
        interruptedState.onUserScrollDelta(deltaY = -12f)
        assertFalse(
            interruptedState.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 5,
            ),
        )
    }

    @Test
    fun initialOpenToBottomKeepsFollowingAcrossMultipleAsyncResizesWithoutRevealClipping() {
        val state = ChatStreamAutoScrollState()
        assertFalse(state.initialBottomPinned)

        state.onInitialOpenToBottom()
        assertTrue(state.initialBottomPinned)
        assertTrue(state.autoFollowEnabled)

        // 模拟打开旧对话后末条 HTML 卡片多次异步增高，每次贴底后仍保持首次打开贴底状态
        repeat(3) {
            state.onStreamObservation(loading = false, hasScrollAnchor = false)
            assertTrue(
                state.shouldAutoFollow(
                    loading = false,
                    isScrollInProgress = false,
                    hasScrollAnchor = false,
                    totalItemsCount = 7,
                ),
            )
            // 非流式首次贴底绝不启用平滑揭示裁剪或 placement 位移补偿
            assertFalse(
                state.isRevealWindowActive(
                    loading = false,
                    isScrollInProgress = false,
                    hasScrollAnchor = false,
                ),
            )
            assertFalse(
                state.isFollowWindowActive(
                    loading = false,
                    isScrollInProgress = false,
                    hasScrollAnchor = false,
                    totalItemsCount = 7,
                ),
            )
            state.onSettledAtBottom()
            assertTrue(state.initialBottomPinned)
        }
    }

    @Test
    fun initialBottomPinStopsOnUserScrollUpTouchProgrammaticOrScrollAway() {
        // 1. 用户向上滑动（手指向下拖 deltaY > 0）立即退出首次贴底且不再抢焦点
        val draggedUp = ChatStreamAutoScrollState()
        draggedUp.onInitialOpenToBottom()
        draggedUp.onUserScrollDelta(deltaY = 16f)
        assertFalse(draggedUp.initialBottomPinned)
        assertFalse(draggedUp.autoFollowEnabled)
        assertFalse(
            draggedUp.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )

        // 2. 用户点击/触摸列表（如展开思考链、切换卡片源码或操作交互卡片）立即解除首次贴底，但不误伤流式跟随开关
        val touchedList = ChatStreamAutoScrollState()
        touchedList.onInitialOpenToBottom()
        touchedList.onUserListInteraction()
        assertFalse(touchedList.initialBottomPinned)
        assertTrue(touchedList.autoFollowEnabled)
        assertFalse(
            touchedList.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )

        // 3. 程序化向上跳转（回顶部/上一条/音量键上翻/概览跳转）立即解除首次贴底
        val jumpedUp = ChatStreamAutoScrollState()
        jumpedUp.onInitialOpenToBottom()
        jumpedUp.onUserScrolledUpProgrammatically()
        assertFalse(jumpedUp.initialBottomPinned)
        assertFalse(
            jumpedUp.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )

        // 4. 非触摸滚动停在非底部位置（例如辅助功能/按键/scrollToItem 离开底部）解除首次贴底
        val scrolledAway = ChatStreamAutoScrollState()
        scrolledAway.onInitialOpenToBottom()
        scrolledAway.onScrollIdle(isAtBottom = false)
        assertFalse(scrolledAway.initialBottomPinned)
        assertFalse(
            scrolledAway.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )

        // 5. 显式回底/概览跳末轮语义不残留首次打开贴底
        val bottomRequested = ChatStreamAutoScrollState()
        bottomRequested.onInitialOpenToBottom()
        bottomRequested.onScrollToBottomRequested()
        assertFalse(bottomRequested.initialBottomPinned)
        assertTrue(bottomRequested.autoFollowEnabled)
    }

    @Test
    fun initialBottomPinYieldsToScrollAnchorAndStreamingHandoff() {
        // 1. 置顶消息锚点激活时立即让出首次打开贴底
        val anchored = ChatStreamAutoScrollState()
        anchored.onInitialOpenToBottom()
        anchored.onStreamObservation(loading = false, hasScrollAnchor = true)
        assertFalse(anchored.initialBottomPinned)
        assertFalse(
            anchored.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )

        // 2. 进入流式输出后平滑交棒给流式跟随，流式收尾落地后彻底停止，不会退回首次打开贴底
        val streaming = ChatStreamAutoScrollState()
        streaming.onInitialOpenToBottom()
        streaming.onStreamObservation(loading = true, hasScrollAnchor = false)
        assertFalse(streaming.initialBottomPinned)
        assertTrue(
            streaming.shouldAutoFollow(
                loading = true,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )
        streaming.onStreamObservation(loading = false, hasScrollAnchor = false)
        assertTrue(streaming.settlingAfterStream)
        streaming.onSettledAtBottom()
        assertFalse(streaming.settlingAfterStream)
        assertFalse(streaming.initialBottomPinned)
        assertFalse(
            streaming.shouldAutoFollow(
                loading = false,
                isScrollInProgress = false,
                hasScrollAnchor = false,
                totalItemsCount = 7,
            ),
        )
    }

    @Test
    fun hasSavedChatScrollPositionDetectsRestoredNonZeroSnapshot() {
        assertFalse(
            hasSavedChatScrollPosition(
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertTrue(
            hasSavedChatScrollPosition(
                firstVisibleItemIndex = 1,
                firstVisibleItemScrollOffset = 0,
            ),
        )
        assertTrue(
            hasSavedChatScrollPosition(
                firstVisibleItemIndex = 0,
                firstVisibleItemScrollOffset = 96,
            ),
        )
        assertTrue(
            hasSavedChatScrollPosition(
                firstVisibleItemIndex = 2,
                firstVisibleItemScrollOffset = 48,
            ),
        )
    }

    @Test
    fun resolveInitialChatScrollActionHandlesDefaultOpenExplicitJumpAndAnchor() {
        fun messageNode(text: String) = MessageNode(
            id = Uuid.random(),
            messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text(text)))),
        )
        val nodes = listOf(messageNode("m0"), messageNode("m1"), messageNode("m2"))

        // 空列表等待加载，不做初始化
        assertEquals(
            InitialChatScrollAction.None,
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = emptyList(),
                targetNodeId = null,
                hasActiveOrPendingAnchor = false,
            ),
        )

        // 已初始化过（含切页返回、旋转或进程重建恢复的历史阅读位置，即使在列表顶部 (0, 0)）不再重新滚动
        assertEquals(
            InitialChatScrollAction.None,
            resolveInitialChatScrollAction(
                alreadyInitialized = true,
                nodes = nodes,
                targetNodeId = null,
                hasActiveOrPendingAnchor = false,
            ),
        )

        // 默认首次打开旧会话 -> 打开底部
        assertEquals(
            InitialChatScrollAction.OpenAtBottom,
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = nodes,
                targetNodeId = null,
                hasActiveOrPendingAnchor = false,
            ),
        )

        // 显式指定 nodeId（历史消息或最后一条消息）-> 跳转到对应节点，不走打开底部
        assertEquals(
            InitialChatScrollAction.JumpToNode(1),
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = nodes,
                targetNodeId = nodes[1].id,
                hasActiveOrPendingAnchor = false,
            ),
        )
        assertEquals(
            InitialChatScrollAction.JumpToNode(2),
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = nodes,
                targetNodeId = nodes[2].id,
                hasActiveOrPendingAnchor = false,
            ),
        )

        // 显式指定不存在的 nodeId -> 仅标记初始化，不误拉到底部
        assertEquals(
            InitialChatScrollAction.MarkInitializedOnly,
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = nodes,
                targetNodeId = Uuid.random(),
                hasActiveOrPendingAnchor = false,
            ),
        )

        // 已有或待落位的用户消息置顶锚点 -> 让出控制权，仅标记初始化
        assertEquals(
            InitialChatScrollAction.MarkInitializedOnly,
            resolveInitialChatScrollAction(
                alreadyInitialized = false,
                nodes = nodes,
                targetNodeId = null,
                hasActiveOrPendingAnchor = true,
            ),
        )
    }

    @Test
    fun resolveBottomScrollTargetIndexHandlesUnmeasuredAndMeasuredLayouts() {
        // 首次尚未测量或仍停留在空会话的单个 ScrollBottomKey 时，避免误滚到 index 0
        assertEquals(11, resolveBottomScrollTargetIndex(layoutTotalItemsCount = 0, messageCount = 6))
        assertEquals(11, resolveBottomScrollTargetIndex(layoutTotalItemsCount = 1, messageCount = 6))
        assertEquals(6, resolveBottomScrollTargetIndex(layoutTotalItemsCount = 1, messageCount = 1))

        // 布局已包含全部消息 + 尾占位（以及可选的 ConversationSystemPrompt）时，精确瞄准最后一项
        assertEquals(6, resolveBottomScrollTargetIndex(layoutTotalItemsCount = 7, messageCount = 6))
        assertEquals(7, resolveBottomScrollTargetIndex(layoutTotalItemsCount = 8, messageCount = 6))
    }

    @Test
    fun scrollAnchorHasActiveOrPendingAnchorDistinguishesPinMessageFromFollowReply() {
        val userNode = MessageNode(
            messages = listOf(UIMessage(role = MessageRole.USER, parts = listOf(UIMessagePart.Text("hi")))),
        )

        val pinAnchor = ChatScrollAnchorState(followReply = false)
        assertFalse(pinAnchor.hasActiveOrPendingAnchor)
        pinAnchor.anchorNextUserMessage(emptyList())
        assertTrue(pinAnchor.hasActiveOrPendingAnchor)
        pinAnchor.onMessagesChanged(listOf(userNode))
        assertTrue(pinAnchor.hasActiveOrPendingAnchor)
        pinAnchor.clearAnchor()
        assertFalse(pinAnchor.hasActiveOrPendingAnchor)

        val followAnchor = ChatScrollAnchorState(followReply = true)
        assertFalse(followAnchor.hasActiveOrPendingAnchor)
        followAnchor.anchorNextUserMessage(emptyList())
        assertFalse(followAnchor.hasActiveOrPendingAnchor)
        followAnchor.onMessagesChanged(listOf(userNode))
        assertFalse(followAnchor.hasActiveOrPendingAnchor)
    }
}
