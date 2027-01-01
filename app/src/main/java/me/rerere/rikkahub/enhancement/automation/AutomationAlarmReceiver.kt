package me.rerere.rikkahub.enhancement.automation

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import org.koin.core.component.KoinComponent
import org.koin.core.component.get

class AutomationAlarmReceiver : BroadcastReceiver(), KoinComponent {
    override fun onReceive(context: Context, intent: Intent) {
        val taskIds = intent.getStringArrayListExtra(EXTRA_TASK_IDS)
            ?: listOfNotNull(intent.getStringExtra(EXTRA_TASK_ID))
        val manual = intent.getBooleanExtra(EXTRA_MANUAL, false)
        val triggerAt = intent.getLongExtra(EXTRA_TRIGGER_AT, 0L)
        val isRetry = intent.getBooleanExtra(EXTRA_IS_RETRY, false)
        val isSnooze = intent.getBooleanExtra(EXTRA_IS_SNOOZE, false)
        val expectedConfigRevision = intent.automationConfigRevision()
        val unlockTest = intent.action == ACTION_TEST_UNLOCK
        if (!unlockTest && (intent.action != ACTION_SCHEDULED_TASK || taskIds.isEmpty())) return

        try {
            if (unlockTest) {
                AutomationForegroundService.startUnlockTest(context)
            } else {
                AutomationForegroundService.startTasks(
                    context,
                    taskIds,
                    manual,
                    triggerAt,
                    isRetry,
                    isSnooze,
                    expectedConfigRevision
                )
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to start automation foreground service", e)
            val pending = goAsync()
            get<AppScope>().launch(Dispatchers.IO) {
                try {
                    recordAutomationStartFailure(
                        context,
                        get(),
                        get(),
                        if (unlockTest) emptyList() else taskIds,
                        manual,
                        triggerAt,
                        isRetry,
                        isSnooze,
                        expectedConfigRevision,
                    )
                } finally {
                    pending.finish()
                }
            }
        }
    }

    companion object {
        private const val TAG = "AutomationAlarmReceiver"
        const val ACTION_SCHEDULED_TASK = "me.rerere.rikkahub.action.AUTOMATION_SCHEDULED_TASK"
        const val ACTION_TEST_UNLOCK = "me.rerere.rikkahub.action.AUTOMATION_TEST_UNLOCK"
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_MANUAL = "manual"
        internal const val EXTRA_TASK_IDS = "task_ids"
        internal const val EXTRA_TRIGGER_AT = "trigger_at"
        internal const val EXTRA_IS_RETRY = "is_retry"
        internal const val EXTRA_IS_SNOOZE = "is_snooze"
        internal const val EXTRA_CONFIG_REVISION = "config_revision"
    }
}

internal fun Intent.automationConfigRevision(): Long? = getLongExtra(AutomationAlarmReceiver.EXTRA_CONFIG_REVISION, 0L)
    .takeIf { hasExtra(AutomationAlarmReceiver.EXTRA_CONFIG_REVISION) }

internal suspend fun recordAutomationStartFailure(
    context: Context,
    store: AutomationStore,
    scheduler: AutomationScheduler,
    taskIds: List<String>,
    isManual: Boolean,
    triggerAt: Long,
    isRetry: Boolean = false,
    isSnooze: Boolean = false,
    expectedConfigRevision: Long? = null,
) {
    val summary = "系统阻止了后台执行，请检查精确闹钟权限和电池优化设置"
    val isScheduled = !isManual && !isRetry && !isSnooze && triggerAt > 0L
    var recordedFailure = false
    try {
        if (taskIds.isEmpty()) {
            AutomationForegroundService.postResult(context, "锁屏解锁测试", summary)
        }
        val failed = if (isScheduled) {
            scheduler.consumeAlarm()
        } else {
            taskIds.mapNotNull { id -> store.getById(id)?.let { it to triggerAt } }
        }
        failed.forEach { (task, scheduledAt) ->
            val id = task.id
            var recorded = false
            store.updateTask(id) {
                scheduler.consumeFollowUpAlarm(id, scheduledAt, isRetry, isSnooze, expectedConfigRevision)
                if (!it.acceptsRun(
                        scheduledAt,
                        isManual,
                        isRetry,
                        isSnooze,
                        expectedConfigRevision
                    )) {
                    return@updateTask it
                }
                val completedOnce = !isManual && it.scheduleType == AutomationScheduleType.ONCE
                val now = System.currentTimeMillis()
                recorded = true
                it.withRunStartedAt(now, scheduledAt.takeIf { isScheduled }).copy(
                    enabled = it.enabled && !completedOnce,
                    lastStatus = AutomationRunStatus.FAILED,
                    lastSummary = summary,
                    lastConversationId = null,
                    lastRunAssistantId = it.assistantId,
                    recentRuns = AutomationStore.appendRunRecord(
                        it.recentRuns,
                        AutomationRunRecord(
                            startedAt = now,
                            finishedAt = now,
                            status = AutomationRunStatus.FAILED,
                            summary = summary,
                            isManual = isManual,
                            isRetry = isRetry,
                            ownerAssistantId = it.assistantId,
                        ),
                    ),
                )
            }
            if (recorded) {
                recordedFailure = true
                AutomationForegroundService.postResult(context, task.name, summary, notificationKey = id)
            }
        }
    } catch (e: Exception) {
        Log.w("AutomationAlarmReceiver", "Unable to record automation startup failure", e)
    } finally {
        try {
            if (recordedFailure || (!isRetry && !isSnooze)) {
                scheduler.maintainSchedule(triggerAt.takeIf { isScheduled })
            }
        } catch (e: Exception) {
            Log.w("AutomationAlarmReceiver", "Unable to reschedule automation", e)
        }
    }
}
