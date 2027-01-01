package me.rerere.rikkahub.enhancement.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset

class AutomationScheduleCalculatorTest {
    private val task = AutomationTask(name = "Test", assistantId = "assistant", prompt = "Prompt")

    @Test
    fun delayedRecurringTriggerMustBelongToCurrentActivation() {
        val trigger = timestamp("2026-03-06T18:05:00Z")
        val now = timestamp("2026-03-06T18:08:00Z")
        val newlyActive = task.copy(scheduleActivatedAtMillis = now)
        val reEnabled = newlyActive.copy(id = "enabled", lastRunAt = trigger - 86_400_000L)
        val active = task.copy(id = "active", scheduleActivatedAtMillis = trigger - 1L)
        val exact = task.copy(id = "exact", scheduleActivatedAtMillis = trigger)
        assertEquals(
            listOf(active to trigger, exact to trigger),
            AutomationScheduleCalculator.dueTriggers(listOf(newlyActive, reEnabled, active, exact), now, ZoneOffset.UTC)
        )
        val twoTimes = newlyActive.copy(times = listOf(AutomationTimeOfDay(18, 5), AutomationTimeOfDay(18, 8)))
        assertEquals(
            listOf(twoTimes to now),
            AutomationScheduleCalculator.dueTriggers(listOf(twoTimes), now, ZoneOffset.UTC)
        )
    }

    @Test
    fun delayedAlarmFindsAllDueTasksOnceInTriggerOrder() {
        val start = timestamp("2026-03-06T18:00:00Z")
        val first = task.copy(times = listOf(AutomationTimeOfDay(18, 0)))
        val second = task.copy(id = "second", times = listOf(AutomationTimeOfDay(18, 1)))
        val alreadyRan = first.copy(id = "ran", lastRunAt = start)
        val later = second.copy(id = "later", times = listOf(AutomationTimeOfDay(18, 4)))
        assertEquals(
            listOf(first to start, second to (start + 60_000L)),
            AutomationScheduleCalculator.dueTriggers(
                listOf(second, first, alreadyRan, later),
                start + 180_000L,
                ZoneOffset.UTC
            )
        )
        assertEquals(
            emptyList<Pair<AutomationTask, Long>>(),
            AutomationScheduleCalculator.dueTriggers(listOf(first, second), start + 360_001L, ZoneOffset.UTC)
        )
    }

    @Test
    fun onceGraceIncludesExactlyFiveMinutesAndCrossesMidnight() {
        val start = timestamp("2026-03-06T23:59:00Z")
        val once = task.copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = start)
        val recurring = task.copy(times = listOf(AutomationTimeOfDay(23, 59)))
        assertTrue(once.matchesScheduledTrigger(start))
        assertFalse(once.copy(lastRunAt = start).matchesScheduledTrigger(start))
        val due = AutomationScheduleCalculator.dueTriggers(listOf(once, recurring), start + 300_000L, ZoneOffset.UTC)
        assertEquals(listOf(once to start, recurring to start), due)
        assertFalse(AutomationScheduleCalculator.isExpiredOnce(once, start + 300_000L))
        assertTrue(AutomationScheduleCalculator.isExpiredOnce(once, start + 300_001L))
        assertFalse(AutomationScheduleCalculator.isExpiredOnce(once.copy(enabled = false), start + 300_001L))
        assertFalse(AutomationScheduleCalculator.isExpiredOnce(recurring, start + 300_001L))
    }

    @Test
    fun onceRunsOnlyWhenEnabledAndStrictlyInTheFuture() {
        val whenToRun = timestamp("2026-03-06T18:05:00Z")
        val once = task.copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = whenToRun)

        assertEquals(whenToRun, next(once, "2026-03-06T18:04:59Z"))
        assertNull(next(once, "2026-03-06T18:05:00Z"))
        assertNull(next(once, "2026-03-07T00:00:00Z"))
        assertNull(next(once.copy(enabled = false), "2026-03-06T18:04:59Z"))
        assertNull(next(once.copy(oneShotEpochMillis = null), "2026-03-06T18:04:59Z"))
    }

    @Test
    fun followUpsAtAdjacentTimesDoNotConsumeRegularTriggersOrReplaceEachOther() {
        val first = timestamp("2026-03-06T09:00:00Z")
        val second = timestamp("2026-03-06T09:05:00Z")
        val daily = task.copy(
            scheduleType = AutomationScheduleType.DAILY,
            times = listOf(AutomationTimeOfDay(9, 0), AutomationTimeOfDay(9, 5)),
        )
        val afterFirst = daily.withRunStartedAt(first + 1_000, scheduledTrigger = first)
        val snoozed = afterFirst.withRunStartedAt(second + 1_000, scheduledTrigger = null)
        assertEquals(first, snoozed.lastConsumedTriggerAtMillis)
        assertEquals(second + 1_000, snoozed.lastRunAt)
        assertFalse(snoozed.matchesScheduledTrigger(first, ZoneOffset.UTC))
        assertTrue(snoozed.matchesScheduledTrigger(second, ZoneOffset.UTC))
        assertEquals(
            listOf(snoozed to second),
            AutomationScheduleCalculator.dueTriggers(listOf(snoozed), second + 1_000, ZoneOffset.UTC)
        )

        val afterSecond = snoozed.withRunStartedAt(second + 2_000, scheduledTrigger = second)
        assertTrue(
            AutomationScheduleCalculator.dueTriggers(listOf(afterSecond), second + 2_000, ZoneOffset.UTC).isEmpty()
        )
        assertFalse(automationFollowUpAlarmKey(2205, first, 1L) == automationFollowUpAlarmKey(2205, second, 1L))
        assertFalse(automationFollowUpAlarmKey(2205, first, 1L) == automationFollowUpAlarmKey(2205, first, 2L))
    }

    @Test
    fun manualRunPreservesTheLegacyConsumptionBoundary() {
        val trigger = timestamp("2026-03-06T18:05:00Z")
        val legacy = task.copy(lastRunAt = trigger - 60_000L)
        for (before in listOf(task, legacy)) {
            val manuallyRun = before.withRunStartedAt(trigger + 1_000L, scheduledTrigger = null)
            assertEquals(before.consumedTriggerBoundary, manuallyRun.consumedTriggerBoundary)
            assertTrue(manuallyRun.matchesScheduledTrigger(trigger, ZoneOffset.UTC))
        }
    }

    @Test
    fun changingZonesInvalidatesTheSkipMarkerAndItsLabel() {
        val now = timestamp("2026-03-06T17:00:00Z")
        val skipped = task.copy(skipNextTriggerAtMillis = timestamp("2026-03-06T18:05:00Z"))
        val newZone = ZoneId.of("America/New_York")
        assertTrue(AutomationScheduleCalculator.hasActiveSkip(skipped, now, ZoneOffset.UTC))
        assertFalse(AutomationScheduleCalculator.hasActiveSkip(skipped, now, newZone))
        assertFalse(
            AutomationScheduleCalculator.hasActiveSkip(skipped, skipped.skipNextTriggerAtMillis!!, ZoneOffset.UTC)
        )
        assertTrue(formatNextTrigger(skipped, now, ZoneOffset.UTC).startsWith("已跳过下次"))
        assertTrue(formatNextTrigger(skipped, now, newZone).startsWith("下次"))
    }

    @Test
    fun dailySelectsEarliestValidTimeAndWrapsAtMidnight() {
        val daily = task.copy(
            scheduleType = AutomationScheduleType.DAILY,
            times = listOf(AutomationTimeOfDay(18, 5), AutomationTimeOfDay(24, 0), AutomationTimeOfDay(0, 1))
        )

        assertEquals(timestamp("2026-03-06T00:01:00Z"), next(daily, "2026-03-06T00:00:00Z"))
        assertEquals(timestamp("2026-03-06T18:05:00Z"), next(daily, "2026-03-06T00:01:00Z"))
        assertEquals(timestamp("2026-03-07T00:01:00Z"), next(daily, "2026-03-06T23:59:00Z"))
        assertNull(next(daily.copy(times = listOf(AutomationTimeOfDay(0, -1))), "2026-03-06T23:59:00Z"))
    }

    @Test
    fun weeklySkipsWeekendsAndWrapsToNextWeek() {
        assertEquals(timestamp("2026-03-09T18:05:00Z"), next(task, "2026-03-06T18:06:00Z"))
        val sunday = task.copy(daysOfWeek = setOf(7))
        assertEquals(timestamp("2026-03-08T18:05:00Z"), next(sunday, "2026-03-07T12:00:00Z"))
        assertEquals(timestamp("2026-03-15T18:05:00Z"), next(sunday, "2026-03-08T18:05:00Z"))
        assertNull(next(task.copy(daysOfWeek = emptySet()), "2026-03-06T00:00:00Z"))
        assertNull(next(task.copy(times = emptyList()), "2026-03-06T00:00:00Z"))
    }

    @Test
    fun dailyTimeFollowsZoneRulesAcrossDaylightSavingTransitions() {
        val zone = ZoneId.of("America/New_York")
        val daily = task.copy(scheduleType = AutomationScheduleType.DAILY, times = listOf(AutomationTimeOfDay(2, 30)))

        assertEquals(timestamp("2026-03-08T07:30:00Z"), next(daily, "2026-03-08T06:00:00Z", zone))
        assertEquals(timestamp("2026-03-09T06:30:00Z"), next(daily, "2026-03-08T07:30:00Z", zone))
        val overlap = daily.copy(times = listOf(AutomationTimeOfDay(1, 30)))
        assertEquals(timestamp("2026-11-01T05:30:00Z"), next(overlap, "2026-11-01T05:00:00Z", zone))
        assertEquals(timestamp("2026-11-02T06:30:00Z"), next(overlap, "2026-11-01T05:31:00Z", zone))
    }

    @Test
    fun findsEarliestEnabledTask() {
        val now = timestamp("2026-03-06T00:00:00Z")
        val once = task.copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = now + 10_000L)
        val disabled = once.copy(enabled = false, oneShotEpochMillis = now + 1000L)

        assertEquals(
            once to (now + 10_000L),
            AutomationScheduleCalculator.findNextScheduledTask(listOf(task, disabled, once), now, ZoneOffset.UTC)
        )
        assertNull(AutomationScheduleCalculator.findNextScheduledTask(listOf(disabled), now, ZoneOffset.UTC))
    }

    @Test
    fun weeklyWorkdaysSkipSpringFestivalAndIncludeSundayMakeup() {
        val workdays = task.copy(cnHolidayMode = AutomationHolidayMode.WORKDAYS_ONLY)
        for ((after, expected) in listOf(
            "2026-02-14T18:05:00Z" to "2026-02-24T18:05:00Z",
            "2027-02-04T18:05:00Z" to "2027-02-14T18:05:00Z",
            "2028-01-07T18:05:00Z" to "2028-01-10T18:05:00Z",
        )) {
            assertEquals(timestamp(expected), next(workdays, after))
        }
        val fridays = workdays.copy(daysOfWeek = setOf(5))
        val makeupSkipped = fridays.copy(skipNextTriggerAtMillis = timestamp("2027-02-14T18:05:00Z"))
        assertEquals(timestamp("2027-02-19T18:05:00Z"), next(makeupSkipped, "2027-02-04T18:05:00Z"))
        assertEquals(timestamp("2027-02-05T18:05:00Z"), next(task, "2027-02-04T18:05:00Z"))
    }

    @Test
    fun deterministicForwardOffsetIsStillFoundAfterMidnight() {
        val daily = task.copy(
            id = "midnight",
            scheduleType = AutomationScheduleType.DAILY,
            times = listOf(AutomationTimeOfDay(23, 59)),
            randomOffsetMinutes = 30,
        )
        val base = timestamp("2026-03-06T23:59:00Z")
        val trigger = next(daily, "2026-03-06T23:58:00Z")!!
        assertTrue(trigger in (base + 60_001L)..(base + 30 * 60_000L))
        assertEquals(trigger, next(daily.copy(randomOffsetMinutes = 90), "2026-03-07T00:00:00Z"))
        assertEquals(trigger, next(daily.copy(), "2026-03-07T00:00:00Z"))
        assertEquals(
            listOf(daily to trigger),
            AutomationScheduleCalculator.dueTriggers(listOf(daily), trigger, ZoneOffset.UTC)
        )
        assertTrue(daily.matchesScheduledTrigger(trigger, ZoneOffset.UTC))

        val tomorrow = next(daily, "2026-03-07T23:58:00Z")!!
        assertTrue(tomorrow in (base + 86_400_000L)..(base + 86_400_000L + 30 * 60_000L))
        assertTrue(tomorrow - trigger != 86_400_000L)
        assertEquals(base, next(daily.copy(randomOffsetMinutes = -1), "2026-03-06T23:58:00Z"))
        val once = daily.copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = base)
        assertEquals(base, next(once, "2026-03-06T23:58:00Z"))
    }

    @Test
    fun skipMatchesTheEffectiveTriggerAcrossDueAndFutureSearches() {
        val weekly = task.copy(daysOfWeek = setOf(5), randomOffsetMinutes = 10)
        val now = timestamp("2026-03-06T18:00:00Z")
        val trigger = AutomationScheduleCalculator.nextTriggerAtMillis(weekly, now, ZoneOffset.UTC)!!
        val skipped = weekly.copy(skipNextTriggerAtMillis = trigger)
        assertEquals(trigger, AutomationScheduleCalculator.nextUnskippedTriggerAtMillis(skipped, now, ZoneOffset.UTC))
        assertEquals(
            AutomationScheduleCalculator.nextTriggerAtMillis(weekly, trigger, ZoneOffset.UTC),
            AutomationScheduleCalculator.nextTriggerAtMillis(skipped, now, ZoneOffset.UTC),
        )
        assertFalse(skipped.matchesScheduledTrigger(trigger, ZoneOffset.UTC))
        assertTrue(AutomationScheduleCalculator.dueTriggers(listOf(skipped), trigger, ZoneOffset.UTC).isEmpty())
    }

    private fun next(task: AutomationTask, now: String, zone: ZoneId = ZoneOffset.UTC): Long? =
        AutomationScheduleCalculator.nextTriggerAtMillis(task, timestamp(now), zone)

    private fun timestamp(value: String) = Instant.parse(value).toEpochMilli()
}
