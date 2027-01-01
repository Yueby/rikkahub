package me.rerere.rikkahub.enhancement.automation

import android.app.NotificationManager
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AutomationRunPolicyTest {
    private val task = AutomationTask(name = "Test", assistantId = "assistant", prompt = "Check")

    @Test
    fun followUpIgnoresLastRunCutoffButRequiresAnEnabledTask() {
        val once = task.copy(
            scheduleType = AutomationScheduleType.ONCE,
            oneShotEpochMillis = 100L,
            lastRunAt = 100L,
            configRevision = 3L,
        )
        assertFalse(once.acceptsRun(100L, isManual = false, isRetry = false, isSnooze = false))
        for ((isRetry, isSnooze) in listOf(true to false, false to true, true to true)) {
            assertTrue(once.acceptsRun(100L, false, isRetry, isSnooze, expectedConfigRevision = 3L))
            assertFalse(once.acceptsRun(100L, false, isRetry, isSnooze, expectedConfigRevision = 2L))
            assertFalse(once.acceptsRun(100L, false, isRetry, isSnooze))
            assertFalse(
                once.copy(enabled = false).acceptsRun(100L, false, isRetry, isSnooze, expectedConfigRevision = 3L)
            )
        }
        assertTrue(once.copy(enabled = false).acceptsRun(0L, isManual = true, isRetry = false, isSnooze = false))
    }

    @Test
    fun screenGuardSkipsWhenNotificationsOrItsChannelAreUnavailable() {
        val skip = GuardDecision.NOTIFICATIONS_UNAVAILABLE
        assertEquals(skip, automationGuardNotificationDecision(false, NotificationManager.IMPORTANCE_HIGH))
        assertEquals(skip, automationGuardNotificationDecision(true, NotificationManager.IMPORTANCE_NONE))
        assertEquals(skip, automationGuardNotificationDecision(true, null))
        assertNull(automationGuardNotificationDecision(true, NotificationManager.IMPORTANCE_HIGH))
        assertEquals("亮屏保护已开启，但通知权限或亮屏提示渠道未开启，已跳过本次执行", skip.summary)
    }

    @Test
    fun onlyFirstAutomaticFailureOrTimeoutCanRetry() {
        val enabled = task.copy(retryOnFailure = true)
        for (status in AutomationRunStatus.entries) {
            assertEquals(
                status == AutomationRunStatus.FAILED || status == AutomationRunStatus.TIMEOUT,
                enabled.shouldRetryRun(status, isManual = false, isRetry = false, awaitingApproval = false),
            )
            assertFalse(enabled.shouldRetryRun(status, isManual = true, isRetry = false, awaitingApproval = false))
            assertFalse(enabled.shouldRetryRun(status, isManual = false, isRetry = true, awaitingApproval = false))
            assertFalse(enabled.shouldRetryRun(status, isManual = false, isRetry = false, awaitingApproval = true))
            assertFalse(task.shouldRetryRun(status, isManual = false, isRetry = false, awaitingApproval = false))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun screenPromptTimesOutAndAcceptsOnlyItsFirstMatchingAction() = runTest {
        val guard = AutomationScreenGuard(task.id)
        val result = async { guard.awaitDecision() }
        guard.decide(task.id, "old-notification", GuardDecision.SKIP)
        guard.decide("other-task", guard.id, GuardDecision.SKIP)
        advanceTimeBy(4_999L)
        assertFalse(result.isCompleted)
        guard.decide(task.id, guard.id, GuardDecision.SNOOZE)
        guard.decide(task.id, guard.id, GuardDecision.SKIP)
        assertEquals(GuardDecision.SNOOZE, result.await())

        val next = AutomationScreenGuard(task.id)
        val timedOut = async { next.awaitDecision() }
        advanceTimeBy(4_999L)
        assertFalse(timedOut.isCompleted)
        advanceTimeBy(2L)
        assertNull(timedOut.await())
    }
}
