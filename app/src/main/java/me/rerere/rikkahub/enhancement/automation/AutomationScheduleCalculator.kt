package me.rerere.rikkahub.enhancement.automation

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

object AutomationScheduleCalculator {
    internal const val GRACE_MS = 5 * 60_000L

    fun isExpiredOnce(task: AutomationTask, nowMillis: Long): Boolean =
        task.enabled && task.scheduleType == AutomationScheduleType.ONCE &&
            task.lastStatus != AutomationRunStatus.RUNNING &&
            task.oneShotEpochMillis?.let { it < nowMillis - GRACE_MS } == true

    fun dueTriggers(
        tasks: List<AutomationTask>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): List<Pair<AutomationTask, Long>> = tasks.mapNotNull { task ->
        val after = maxOf(nowMillis - GRACE_MS - 1, task.consumedTriggerBoundary)
        nextTriggerAtMillis(task, after, zoneId)?.takeIf { it <= nowMillis }?.let { task to it }
    }.sortedBy { it.second }

    fun nextTriggerAtMillis(
        task: AutomationTask,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? = nextTriggerAtMillis(task, nowMillis, zoneId, task.skipNextTriggerAtMillis)

    // The nominal next occurrence, even if the user marked it to be skipped.
    fun nextUnskippedTriggerAtMillis(
        task: AutomationTask,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? = nextTriggerAtMillis(task, nowMillis, zoneId, skipAt = null)

    fun hasActiveSkip(task: AutomationTask, nowMillis: Long, zoneId: ZoneId = ZoneId.systemDefault()): Boolean =
        task.scheduleType != AutomationScheduleType.ONCE &&
            task.skipNextTriggerAtMillis?.let {
                it > nowMillis &&
                    it == nextUnskippedTriggerAtMillis(task, nowMillis, zoneId)
            } ==
            true

    private fun nextTriggerAtMillis(
        task: AutomationTask,
        nowMillis: Long,
        zoneId: ZoneId,
        skipAt: Long?,
    ): Long? {
        if (!task.enabled) return null
        // The search is exclusive, but a trigger exactly at activation is valid.
        val after = maxOf(nowMillis, task.scheduleActivatedAtMillis - 1L)
        if (task.scheduleType == AutomationScheduleType.ONCE) {
            return task.oneShotEpochMillis?.takeIf { it > after && it != skipAt }
        }

        val times = task.times.mapNotNull { time ->
            if (time.hour in 0..23 && time.minute in 0..59) LocalTime.of(time.hour, time.minute) else null
        }
        val today = Instant.ofEpochMilli(after).atZone(zoneId).toLocalDate()
        val daily = task.scheduleType == AutomationScheduleType.DAILY
        val workdaysOnly = !daily && task.cnHolidayMode == AutomationHolidayMode.WORKDAYS_ONLY
        val lastDay = when {
            daily -> 3L
            workdaysOnly -> 30L
            else -> 14L
        }
        val offsetMinutes = task.randomOffsetMinutes.coerceIn(0, 30)
        val digest = if (offsetMinutes > 0) MessageDigest.getInstance("SHA-256") else null
        return (-1L..lastDay).asSequence()
            .map(today::plusDays)
            .filter {
                when {
                    daily -> true
                    workdaysOnly -> ChinaHolidayCalendar.matchesWorkdayRule(it, task.daysOfWeek)
                    else -> it.dayOfWeek.value in task.daysOfWeek
                }
            }
            .flatMap { date ->
                times.asSequence().map { time ->
                    val base = ZonedDateTime.of(date, time, zoneId).toInstant().toEpochMilli()
                    base + (digest?.let { offsetMillis(it, task.id, base, offsetMinutes) } ?: 0L)
                }
            }
            .filter { it > after && it != skipAt }
            .minOrNull()
    }

    private fun offsetMillis(digest: MessageDigest, taskId: String, base: Long, minutes: Int): Long {
        digest.update(taskId.encodeToByteArray())
        val input = ByteBuffer.allocate(Long.SIZE_BYTES + Int.SIZE_BYTES).putLong(base).putInt(minutes)
        val hash = ByteBuffer.wrap(digest.digest(input.array())).long
        return Math.floorMod(hash, minutes * 60L + 1L) * 1000L
    }

    fun findNextScheduledTask(
        tasks: List<AutomationTask>,
        nowMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Pair<AutomationTask, Long>? = tasks.asSequence()
        .mapNotNull { task -> nextTriggerAtMillis(task, nowMillis, zoneId)?.let { task to it } }
        .minByOrNull { it.second }
}

internal val AutomationTask.consumedTriggerBoundary: Long
    get() = lastConsumedTriggerAtMillis ?: lastRunAt ?: Long.MIN_VALUE

internal fun AutomationTask.withRunStartedAt(startedAt: Long, scheduledTrigger: Long?): AutomationTask = copy(
    lastRunAt = startedAt,
    // Freeze the legacy fallback before replacing lastRunAt, even when no scheduled trigger was consumed.
    lastConsumedTriggerAtMillis = if (scheduledTrigger == null) {
        consumedTriggerBoundary
    } else {
        maxOf(lastConsumedTriggerAtMillis ?: Long.MIN_VALUE, scheduledTrigger)
    },
)

internal fun AutomationTask.matchesScheduledTrigger(triggerAt: Long, zoneId: ZoneId = ZoneId.systemDefault()): Boolean =
    enabled && triggerAt != skipNextTriggerAtMillis &&
        (triggerAt == 0L || (consumedTriggerBoundary < triggerAt &&
            AutomationScheduleCalculator.nextTriggerAtMillis(this, triggerAt - 1, zoneId) == triggerAt))
