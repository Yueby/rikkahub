package me.rerere.rikkahub.enhancement.automation

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.rerere.rikkahub.RouteActivity
import java.time.ZoneId

class AutomationScheduler(
    private val context: Context,
    private val store: AutomationStore,
    private val holidaySync: ChinaHolidaySyncManager,
    private val scope: CoroutineScope,
) {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val scheduleMutex = Mutex()
    private var armedTrigger: Long? = null

    fun canScheduleExactAlarms(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarms.canScheduleExactAlarms()

    fun isIgnoringBatteryOptimizations(): Boolean = power.isIgnoringBatteryOptimizations(context.packageName)

    suspend fun rescheduleAll() {
        val tasks = scheduleMutex.withLock { scheduleNext() }
        syncHolidaysInBackground(tasks)
    }

    internal suspend fun maintainSchedule(deliveredTrigger: Long? = null) {
        val tasks = scheduleMutex.withLock {
            // A due alarm may still be awaiting delivery, especially while idle.
            if (deliveredTrigger != null && deliveredTrigger == armedTrigger) armedTrigger = null
            if (armedTrigger == null) scheduleNext() else emptyList()
        }
        syncHolidaysInBackground(tasks)
    }

    internal suspend fun consumeAlarm(
        enqueue: suspend (List<Pair<AutomationTask, Long>>) -> Unit = {},
    ): List<Pair<AutomationTask, Long>> = scheduleMutex.withLock {
        holidaySync.loadCachedYears()
        val now = System.currentTimeMillis()
        store.expireMissedTasks(now, AutomationForegroundService.claimedTaskIdsSnapshot())
        val tasks = store.load()
        val due = AutomationScheduleCalculator.dueTriggers(tasks, now)
        armNext(tasks, now, emptyList())
        // Claim the whole batch before another scheduling pass can expire any of it.
        enqueue(due)
        syncHolidaysInBackground(tasks)
        due
    }

    private suspend fun scheduleNext(): List<AutomationTask> {
        holidaySync.loadCachedYears()
        val now = System.currentTimeMillis()
        store.expireMissedTasks(now, AutomationForegroundService.claimedTaskIdsSnapshot())
        val tasks = store.load()
        armNext(tasks, now, AutomationScheduleCalculator.dueTriggers(tasks, now))
        return tasks
    }

    private fun syncHolidaysInBackground(tasks: List<AutomationTask>) {
        if (!holidaySync.needsSync(tasks, System.currentTimeMillis(), ZoneId.systemDefault())) return
        scope.launch(Dispatchers.IO) {
            if (holidaySync.syncIfNeeded(store.load())) {
                scheduleMutex.withLock { scheduleNext() }
            }
        }
    }

    private fun armNext(tasks: List<AutomationTask>, now: Long, due: List<Pair<AutomationTask, Long>>) {
        val zone = ZoneId.systemDefault()
        val intent = alarmIntent(AutomationAlarmReceiver.ACTION_SCHEDULED_TASK)
        val candidates = due.ifEmpty {
            tasks.mapNotNull { task ->
                AutomationScheduleCalculator.nextTriggerAtMillis(task, now, zone)?.let { task to it }
            }
        }
        val next = candidates.minByOrNull { it.second }
        if (next == null) {
            PendingIntent.getBroadcast(
                context,
                SCHEDULE_REQUEST,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )?.let(alarms::cancel)
            armedTrigger = null
            return
        }

        val trigger = next.second
        val taskIds = if (due.isNotEmpty()) {
            due.map { it.first.id }
        } else {
            candidates.filter { it.second == trigger }.map { it.first.id }
        }
        intent.putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskIds.first())
        intent.putStringArrayListExtra(AutomationAlarmReceiver.EXTRA_TASK_IDS, ArrayList(taskIds))
        intent.putExtra(AutomationAlarmReceiver.EXTRA_TRIGGER_AT, trigger)
        schedule(maxOf(now, trigger), SCHEDULE_REQUEST, intent)
        armedTrigger = trigger
    }

    fun scheduleDelayedTaskRun(taskId: String, delaySeconds: Int) {
        val intent = alarmIntent(AutomationAlarmReceiver.ACTION_SCHEDULED_TASK).apply {
            data = Uri.fromParts("automation-task", taskId, null)
            putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AutomationAlarmReceiver.EXTRA_MANUAL, true)
        }
        schedule(delayedTime(delaySeconds), RUN_TEST_REQUEST, intent)
    }

    fun scheduleRetryTaskRun(taskId: String, originTriggerAt: Long, expectedConfigRevision: Long) =
        scheduleFollowUp(
            taskId,
            originTriggerAt,
            expectedConfigRevision,
            RETRY_DELAY_SECONDS,
            RETRY_REQUEST,
            isRetry = true
        )

    fun scheduleSnoozedTaskRun(
        taskId: String,
        originTriggerAt: Long,
        expectedConfigRevision: Long,
        isRetry: Boolean = false,
    ) = scheduleFollowUp(taskId, originTriggerAt, expectedConfigRevision, SNOOZE_DELAY_SECONDS, SNOOZE_REQUEST, isRetry)

    private fun scheduleFollowUp(
        taskId: String,
        originTriggerAt: Long,
        expectedConfigRevision: Long,
        delaySeconds: Int,
        requestCode: Int,
        isRetry: Boolean,
    ) = synchronized(followUpLock) {
        val key = automationFollowUpAlarmKey(requestCode, originTriggerAt, expectedConfigRevision)
        val intent = followUpIntent(context, taskId, requestCode, key).apply {
            putExtra(AutomationAlarmReceiver.EXTRA_TASK_ID, taskId)
            putExtra(AutomationAlarmReceiver.EXTRA_TRIGGER_AT, originTriggerAt)
            putExtra(AutomationAlarmReceiver.EXTRA_CONFIG_REVISION, expectedConfigRevision)
            putExtra(AutomationAlarmReceiver.EXTRA_IS_RETRY, isRetry)
            putExtra(AutomationAlarmReceiver.EXTRA_IS_SNOOZE, requestCode == SNOOZE_REQUEST)
        }
        val registry = followUpRegistry(context)
        val keys = registry.getStringSet(taskId, emptySet()).orEmpty()
            .filterTo(mutableSetOf()) { pendingFollowUp(context, taskId, it.requestCode(), it) != null }
        check(
            registry.edit().putStringSet(taskId, keys + key).commit()
        ) { "Could not track automation follow-up alarm" }
        try {
            schedule(delayedTime(delaySeconds), requestCode, intent)
        } catch (e: RuntimeException) {
            cancelFollowUp(context, taskId, requestCode, key)
            registry.edit().putStringSet(taskId, keys - key).apply()
            throw e
        }
    }

    internal fun consumeFollowUpAlarm(
        taskId: String,
        originTriggerAt: Long,
        isRetry: Boolean,
        isSnooze: Boolean,
        expectedConfigRevision: Long?,
    ) {
        val request = when {
            isSnooze -> SNOOZE_REQUEST
            isRetry -> RETRY_REQUEST
            else -> return
        }
        synchronized(followUpLock) {
            val key = expectedConfigRevision?.let { automationFollowUpAlarmKey(request, originTriggerAt, it) }
            cancelFollowUp(context, taskId, request, key)
            if (key != null) {
                val registry = followUpRegistry(context)
                val keys = registry.getStringSet(taskId, emptySet()).orEmpty() - key
                val edit = registry.edit()
                if (keys.isEmpty()) edit.remove(taskId) else edit.putStringSet(taskId, keys)
                edit.apply()
            }
        }
    }

    fun scheduleDelayedUnlockTest(delaySeconds: Int) =
        schedule(
            delayedTime(delaySeconds),
            UNLOCK_TEST_REQUEST,
            alarmIntent(AutomationAlarmReceiver.ACTION_TEST_UNLOCK)
        )

    fun runTaskNow(taskId: String) = AutomationForegroundService.startTask(context, taskId, isManual = true)

    fun cancelRunning(taskId: String) = AutomationForegroundService.cancelRunning(context, taskId)

    private fun delayedTime(delaySeconds: Int) = System.currentTimeMillis() + delaySeconds.coerceAtLeast(0) * 1000L

    private fun alarmIntent(action: String): Intent =
        Intent(context, AutomationAlarmReceiver::class.java).setAction(action)

    @SuppressLint("ScheduleExactAlarm")
    private fun schedule(triggerAt: Long, requestCode: Int, intent: Intent) {
        val operation = PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (canScheduleExactAlarms()) {
            try {
                // 使用 setAlarmClock 避开 ColorOS 等厂商对 setExactAndAllowWhileIdle 的对齐延迟与息屏冻结
                alarms.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showIntent()), operation)
                return
            } catch (_: SecurityException) {
                // The permission can change between the check and scheduling.
            }
        }
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
    }

    private fun showIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        SHOW_INTENT_REQUEST,
        Intent(context, RouteActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        internal const val RETRY_DELAY_SECONDS = 120
        internal const val SNOOZE_DELAY_SECONDS = 300
        private const val SCHEDULE_REQUEST = 2200
        private const val RUN_TEST_REQUEST = 2201
        private const val UNLOCK_TEST_REQUEST = 2202
        private const val SHOW_INTENT_REQUEST = 2203
        private const val RETRY_REQUEST = 2204
        private const val SNOOZE_REQUEST = 2205
        private val followUpLock = Any()

        // Keep alarm identities discoverable after a process restart.
        private fun followUpRegistry(context: Context) =
            context.getSharedPreferences("automation_follow_up_alarms", Context.MODE_PRIVATE)

        private fun String.requestCode(): Int = substringBefore('/').toInt()

        private fun followUpIntent(context: Context, taskId: String, requestCode: Int, key: String?): Intent =
            Intent(context, AutomationAlarmReceiver::class.java)
                .setAction(AutomationAlarmReceiver.ACTION_SCHEDULED_TASK)
                .setData(Uri.fromParts(
                    if (requestCode == RETRY_REQUEST) "automation-retry" else "automation-snooze",
                    if (key == null) taskId else "$taskId/$key",
                    null,
                ))

        private fun pendingFollowUp(context: Context, taskId: String, requestCode: Int, key: String?): PendingIntent? =
            PendingIntent.getBroadcast(
                context,
                requestCode,
                followUpIntent(context, taskId, requestCode, key),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
            )

        private fun cancelFollowUp(context: Context, taskId: String, requestCode: Int, key: String?) {
            pendingFollowUp(context, taskId, requestCode, key)?.let {
                context.getSystemService(AlarmManager::class.java).cancel(it)
                it.cancel()
            }
        }

        internal fun hasPendingFollowUpAlarm(context: Context, taskId: String): Boolean = synchronized(followUpLock) {
            followUpRegistry(context).getStringSet(taskId, emptySet()).orEmpty().any {
                pendingFollowUp(context, taskId, it.requestCode(), it) != null
            }
        }

        internal fun cancelPendingFollowUpAlarms(context: Context, taskId: String) = synchronized(followUpLock) {
            val registry = followUpRegistry(context)
            registry.getStringSet(taskId, emptySet()).orEmpty().forEach {
                cancelFollowUp(context, taskId, it.requestCode(), it)
            }
            cancelFollowUp(context, taskId, RETRY_REQUEST, key = null)
            cancelFollowUp(context, taskId, SNOOZE_REQUEST, key = null)
            registry.edit().remove(taskId).apply()
        }
    }
}

internal fun automationFollowUpAlarmKey(requestCode: Int, originTriggerAt: Long, configRevision: Long): String =
    "$requestCode/$originTriggerAt/$configRevision"
