package me.rerere.rikkahub.service

import me.rerere.rikkahub.service.ChatFloatingTracker.Action
import me.rerere.rikkahub.service.ChatFloatingTracker.TrackingState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import kotlin.uuid.Uuid

class ChatFloatingTrackerTest {
    private val a = Uuid.random()
    private val b = Uuid.random()

    private fun reduce(vararg actions: Action): TrackingState =
        actions.fold(TrackingState()) { state, action -> state.reduce(action) }

    @Test
    fun `conversation already generating when going to background becomes the target`() {
        val state = reduce(Action.JobsChanged(setOf(a)))
        assertEquals(FloatingChatWindow(a, expanded = false), state.window)
    }

    @Test
    fun `visible conversation already waiting for approval before going to background becomes the target`() {
        val state = reduce(Action.JobsChanged(emptySet(), awaitingApprovalOnEntry = a))
        assertEquals(FloatingChatWindow(a, expanded = false), state.window)
    }

    @Test
    fun `visible pending approval takes priority over existing background jobs`() {
        val state = reduce(Action.JobsChanged(setOf(b), awaitingApprovalOnEntry = a))
        assertEquals(FloatingChatWindow(a, expanded = false), state.window)
    }

    @Test
    fun `dismissed pending approval does not reopen when existing jobs finish`() {
        val state = reduce(
            Action.JobsChanged(setOf(b), awaitingApprovalOnEntry = a),
            Action.Dismiss,
            Action.JobsChanged(setOf(b)),
            Action.JobsChanged(emptySet()),
        )

        assertNull(state.window)
        assertEquals(a, state.reduce(Action.JobsChanged(setOf(a))).window?.conversationId)
    }

    @Test
    fun `target stays after its generation finishes so the user can reply`() {
        val state = reduce(Action.JobsChanged(setOf(a)), Action.JobsChanged(emptySet()))
        assertEquals(a, state.window?.conversationId)
    }

    @Test
    fun `newly started conversation replaces the target`() {
        val state = reduce(Action.JobsChanged(setOf(a)), Action.JobsChanged(setOf(a, b)))
        assertEquals(b, state.window?.conversationId)
    }

    @Test
    fun `dismissed conversation does not come back until a generation starts`() {
        val dismissed = reduce(Action.JobsChanged(setOf(a, b)), Action.Dismiss)
        assertNull(dismissed.window)
        // 只是别的会话结束了，不算开始新的生成
        assertNull(dismissed.reduce(Action.JobsChanged(setOf(a))).window)
        // 回复推进后重新开始生成
        val restarted = dismissed.reduce(Action.JobsChanged(emptySet())).reduce(Action.JobsChanged(setOf(a)))
        assertEquals(a, restarted.window?.conversationId)
    }

    @Test
    fun `expanding requires a target and dismiss collapses the panel`() {
        assertNull(reduce(Action.Expand).window)
        assertEquals(false, reduce(Action.Expand, Action.JobsChanged(setOf(a))).window?.expanded)

        val expanded = reduce(Action.JobsChanged(setOf(a)), Action.Expand)
        assertEquals(true, expanded.window?.expanded)
        assertEquals(false, expanded.reduce(Action.Collapse).window?.expanded)

        val restarted = expanded.reduce(Action.Dismiss)
            .reduce(Action.JobsChanged(emptySet()))
            .reduce(Action.JobsChanged(setOf(a)))
        assertEquals(false, restarted.window?.expanded)
    }

    @Test
    fun `panel expands when a phone use turn of the target finishes`() {
        val running = reduce(Action.JobsChanged(setOf(a)))
        assertEquals(true, running.reduce(Action.JobsChanged(emptySet())) { it == a }.window?.expanded)
        // 普通聊天结束不打扰
        assertEquals(false, running.reduce(Action.JobsChanged(emptySet())) { false }.window?.expanded)
    }

    @Test
    fun `finishing a conversation that is not the target does not expand`() {
        // b 后开始，是目标；a 结束与悬浮窗无关
        val state = reduce(Action.JobsChanged(setOf(a)), Action.JobsChanged(setOf(a, b)))
            .reduce(Action.JobsChanged(setOf(b))) { true }
        assertEquals(FloatingChatWindow(b, expanded = false), state.window)
    }

    @Test
    fun `dismissed target does not expand when its turn finishes`() {
        val state = reduce(Action.JobsChanged(setOf(a)), Action.Dismiss)
            .reduce(Action.JobsChanged(emptySet())) { true }
        assertNull(state.window)
    }

    @Test
    fun `silent automation neither opens a bubble nor replaces a manual panel`() {
        val silent = mapOf(a to false)
        assertNull(reduce(Action.JobsChanged(setOf(a), automationRuns = silent)).window)
        val manual = reduce(Action.JobsChanged(setOf(b)), Action.Expand)
        val during = manual.reduce(Action.JobsChanged(setOf(a, b), automationRuns = silent))
        assertEquals(manual.window, during.window)
        assertEquals(manual.window, during.reduce(Action.JobsChanged(setOf(b))).window)
    }

    @Test
    fun `interactive automation opens collapsed and follows normal finish behavior`() {
        val interactive = mapOf(a to true)
        val state = reduce(
            Action.JobsChanged(setOf(b)),
            Action.Expand,
            Action.JobsChanged(setOf(a, b), automationRuns = interactive),
        )
        assertEquals(FloatingChatWindow(a, expanded = false), state.window)
        val finished = state.reduce(Action.JobsChanged(setOf(b), automationRuns = interactive)) { it == a }
        assertEquals(FloatingChatWindow(a, expanded = true), finished.window)
        assertEquals(FloatingChatWindow(a, expanded = true), finished.reduce(Action.JobsChanged(setOf(b))).window)
    }

    @Test
    fun `interactive automation ending before job finishes still expands when phone use completes`() {
        val state = reduce(Action.JobsChanged(setOf(a), automationRuns = mapOf(a to true)))
        val clearedRun = state.reduce(Action.JobsChanged(setOf(a)))
        assertEquals(FloatingChatWindow(a, expanded = false), clearedRun.window)
        val finished = clearedRun.reduce(Action.JobsChanged(emptySet())) { it == a }
        assertEquals(FloatingChatWindow(a, expanded = true), finished.window)
    }

    @Test
    fun `starting phone use mid run opens once and dismissal lasts until the next run`() {
        val interactive = Action.JobsChanged(setOf(a), automationRuns = mapOf(a to true))
        val state = reduce(Action.JobsChanged(setOf(a), automationRuns = mapOf(a to false)), interactive)
        assertEquals(FloatingChatWindow(a, expanded = false), state.window)
        val dismissed = state.reduce(Action.Dismiss).reduce(interactive)
        assertNull(dismissed.window)
        val restarted = dismissed.reduce(Action.JobsChanged(emptySet())).reduce(interactive)
        assertEquals(FloatingChatWindow(a, expanded = false), restarted.window)
    }
}
