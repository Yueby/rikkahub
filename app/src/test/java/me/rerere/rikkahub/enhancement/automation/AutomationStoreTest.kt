package me.rerere.rikkahub.enhancement.automation

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.ZoneOffset
import kotlin.uuid.Uuid

class AutomationStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private fun sampleTask(assistantId: String = "assistant") = AutomationTask(
        name = "Daily Summary",
        assistantId = assistantId,
        prompt = "Summarize today's updates",
    )

    @Test
    fun restoreDisablesEveryTaskWithoutChangingDefinitionsOrHistory() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        assertTrue(AutomationStore.disableAllOnDisk(file, Json).isEmpty())
        assertFalse(file.exists())
        val store = AutomationStore(file, Json) { 123L }
        val first = sampleTask().copy(
            unlockBeforeRun = true,
            approvalMode = ToolApprovalMode.FULL,
            fixedConversationId = "fixed",
            lastRunAt = 42L,
            lastStatus = AutomationRunStatus.SUCCESS,
            lastSummary = "done",
            lastConversationId = "last",
        )
        store.upsert(first)
        store.upsert(sampleTask("other"))
        store.upsert(sampleTask().copy(enabled = false, configRevision = 4))
        val initial = store.load()
        val expected = initial.map { it.copy(enabled = false, configRevision = it.configRevision + 2) }
        repeat(2) { assertEquals(initial.map { it.id }, AutomationStore.disableAllOnDisk(file, Json)) }
        assertEquals(expected, AutomationStore(file, Json).load())
        assertEquals(listOf("tasks.json"), temporaryFolder.root.list()!!.toList())
    }

    @Test
    fun assistantDeletionDisablesOnlyMatchingEnabledTasks() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val store = AutomationStore(file, Json) { 0L }
        val first = sampleTask().copy(lastSummary = "done", lastConversationId = "last")
        val second = sampleTask()
        val disabled = sampleTask().copy(enabled = false)
        val other = sampleTask("other")
        listOf(first, second, disabled, other).forEach { store.upsert(it) }
        assertEquals(2, store.disableTasksOfAssistant(first.assistantId))
        assertEquals(0, store.disableTasksOfAssistant(first.assistantId))
        val expected = listOf(first.copy(enabled = false), second.copy(enabled = false), disabled, other)
        assertEquals(expected, store.tasksFlow.value)
        assertEquals(expected, AutomationStore(file, Json).load())
    }

    @Test
    fun editingAndClearingTurnOverridesPreservesActivation() = runBlocking {
        val file = temporaryFolder.newFile("tasks.json")
        file.writeText("""[{"name":"old","assistantId":"a","prompt":"run","scheduleActivatedAtMillis":100}]""")
        val store = AutomationStore(file, Json) { 200L }
        val original = store.load().single()
        assertEquals(0L, original.configRevision)
        assertNull(original.lastConsumedTriggerAtMillis)
        assertNull(original.modelIdOverride)
        assertNull(original.reasoningLevelOverride)
        assertEquals(AutomationHolidayMode.NONE, original.cnHolidayMode)
        assertEquals(0, original.randomOffsetMinutes)
        assertFalse(original.retryOnFailure)
        assertFalse(original.guardWhenScreenActive)
        assertNull(original.skipNextTriggerAtMillis)
        assertTrue(original.recentRuns.isEmpty())
        val edit = original.copy(
            modelIdOverride = Uuid.random().toString(),
            reasoningLevelOverride = ReasoningLevel.HIGH
        )
        store.saveEdits(edit)
        assertEquals(edit.copy(configRevision = 1L), AutomationStore(file, Json).load().single())
        store.saveEdits(edit.copy(name = "new"))
        assertEquals(edit.copy(name = "new", configRevision = 2L), AutomationStore(file, Json).load().single())
        store.saveEdits(original)
        assertEquals(original.copy(configRevision = 3L), AutomationStore(file, Json).load().single())
    }

    @Test
    fun activationIsPersistedOnlyWhenScheduleChangesOrIsReEnabled() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        var now = 100L
        val store = AutomationStore(file, Json) { now }
        val task = sampleTask("assistant")
        store.upsert(task)
        now = 200L
        store.setEnabled(task.id, true)
        store.saveEdits(task.copy(name = "rename"))
        assertEquals(100L, AutomationStore(file, Json).getById(task.id)?.scheduleActivatedAtMillis)
        store.setEnabled(task.id, false)
        store.setEnabled(task.id, true)
        assertEquals(200L, store.getById(task.id)?.scheduleActivatedAtMillis)
        now = 300L
        store.saveEdits(task.copy(times = listOf(AutomationTimeOfDay(18, 15))))
        assertEquals(300L, AutomationStore(file, Json).getById(task.id)?.scheduleActivatedAtMillis)
    }

    @Test
    fun claimedOneShotSurvivesWaitingMoreThanFiveMinutesBehindAnotherTask() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val store = AutomationStore(file, Json) { 0L }
        val queued = sampleTask("assistant").copy(
            scheduleType = AutomationScheduleType.ONCE,
            oneShotEpochMillis = 10L,
        )
        store.upsert(queued)
        store.upsert(queued.copy(id = "running", lastStatus = AutomationRunStatus.RUNNING))
        store.upsert(queued.copy(id = "missed"))
        store.expireMissedTasks(360_010L, protectedTaskIds = setOf("running", queued.id))
        assertEquals(queued, AutomationStore(file, Json).getById(queued.id))
        assertEquals(AutomationRunStatus.SKIPPED, store.getById("missed")?.lastStatus)
        store.expireMissedTasks(360_011L)
        assertEquals(AutomationRunStatus.SKIPPED, store.getById(queued.id)?.lastStatus)
    }

    @Test
    fun interruptedRunsAreRecoveredOnceWithoutLosingHistory() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val active = sampleTask("assistant").copy(
            lastStatus = AutomationRunStatus.RUNNING,
            lastRunAt = 11L,
            lastConversationId = "conversation"
        )
        val done = active.copy(id = "done", lastStatus = AutomationRunStatus.SUCCESS)
        val previous = AutomationStore(file, Json) { 0L }
        previous.upsert(active)
        previous.upsert(done)
        val store = AutomationStore(file, Json) { 200L }
        store.recoverInterruptedRuns { active.id }
        assertEquals(active, store.getById(active.id))
        store.recoverInterruptedRuns()
        store.recoverInterruptedRuns()
        val (recovered, unchanged) = AutomationStore(file, Json).load()
        val record = recovered.recentRuns.single()
        assertEquals(AutomationRunStatus.FAILED, recovered.lastStatus)
        assertEquals("上次执行因进程中断未完成", recovered.lastSummary)
        assertEquals(recovered.lastSummary, record.summary)
        assertEquals(recovered.lastStatus, record.status)
        assertEquals(11L, record.startedAt)
        assertEquals(200L, record.finishedAt)
        assertEquals("conversation", record.conversationId)
        assertEquals(done, unchanged)
    }

    @Test
    fun editsKeepRuntimeStateAndOnlyClearBindingOnAssistantChange() = runBlocking {
        val store = AutomationStore(File(temporaryFolder.root, "tasks.json"), Json) { 0L }
        val original = sampleTask("assistant")
        val latest = original.copy(
            enabled = false,
            fixedConversationId = "fixed",
            lastRunAt = 42L,
            lastStatus = AutomationRunStatus.SUCCESS,
            lastSummary = "done",
            lastConversationId = "last"
        )
        store.upsert(latest)
        val edit = original.copy(name = "new", prompt = "edited", timeoutSeconds = 55)
        store.saveEdits(edit)
        val expected = latest.copy(name = "new", prompt = "edited", timeoutSeconds = 55, configRevision = 1L)
        assertEquals(expected, store.getById(original.id))
        store.saveEdits(edit.copy(assistantId = "other"))
        assertEquals(
            expected.copy(
                assistantId = "other",
                fixedConversationId = null,
                lastRunAssistantId = original.assistantId,
                configRevision = 2L,
            ),
            store.getById(original.id),
        )
        store.delete(original.id)
        store.saveEdits(edit)
        assertNull(store.getById(original.id))
    }

    @Test
    fun expiredOnceIsDisabledAndMarkedSkipped() = runBlocking {
        val store = AutomationStore(File(temporaryFolder.root, "tasks.json"), Json) { 0L }
        val once = sampleTask("assistant").copy(
            scheduleType = AutomationScheduleType.ONCE,
            oneShotEpochMillis = 10L
        )
        store.upsert(once)
        store.expireMissedTasks(300_011L)
        assertEquals(
            once.copy(enabled = false, lastStatus = AutomationRunStatus.SKIPPED, lastSummary = "已错过计划时间"),
            store.getById(once.id)
        )
    }

    @Test
    fun atomicRoundTripPublishesOnlyTheFinalFile() = runBlocking {
        val file = File(temporaryFolder.root, "automation/tasks.json")
        val store = AutomationStore(file, Json) { 0L }
        val task = sampleTask("assistant").copy(
            approvalMode = ToolApprovalMode.AUTO,
            lastStatus = AutomationRunStatus.SUCCESS,
            lastSummary = "Completed"
        )

        assertEquals(emptyList<AutomationTask>(), store.load())
        store.upsert(task)

        assertEquals(listOf(task), store.tasksFlow.value)
        assertEquals(listOf(task), AutomationStore(file, Json).load())
        assertEquals(listOf("tasks.json"), file.parentFile!!.list()!!.toList())
    }

    @Test
    fun skipIsIdempotentAndPersistsUntilClearedExpiredOrScheduleChanges() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val now = Instant.parse("2027-02-04T12:00:00Z").toEpochMilli()
        val store = AutomationStore(file, Json) { now }
        val task = sampleTask()
        store.upsert(task)
        val skip = Instant.parse("2027-02-04T18:05:00Z").toEpochMilli()
        assertEquals(skip, store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        assertEquals(skip, store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        store.saveEdits(task.copy(retryOnFailure = true, guardWhenScreenActive = true))
        val edited = AutomationStore(file, Json).getById(task.id)!!
        assertEquals(skip, edited.skipNextTriggerAtMillis)
        assertTrue(edited.retryOnFailure && edited.guardWhenScreenActive)
        store.expireMissedTasks(skip + AutomationScheduleCalculator.GRACE_MS)
        assertEquals(skip, store.getById(task.id)?.skipNextTriggerAtMillis)
        store.expireMissedTasks(skip + AutomationScheduleCalculator.GRACE_MS + 1)
        assertNull(store.getById(task.id)?.skipNextTriggerAtMillis)

        store.skipNextOccurrence(task.id, now, ZoneOffset.UTC)
        store.saveEdits(edited.copy(cnHolidayMode = AutomationHolidayMode.WORKDAYS_ONLY))
        assertNull(store.getById(task.id)?.skipNextTriggerAtMillis)
        store.skipNextOccurrence(task.id, now, ZoneOffset.UTC)
        store.saveEdits(store.getById(task.id)!!.copy(randomOffsetMinutes = 30))
        assertNull(store.getById(task.id)?.skipNextTriggerAtMillis)
        assertEquals(30, store.getById(task.id)?.randomOffsetMinutes)
        store.skipNextOccurrence(task.id, now, ZoneOffset.UTC)
        store.setEnabled(task.id, false)
        assertNull(store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        store.setEnabled(task.id, true)
        assertNull(store.getById(task.id)?.skipNextTriggerAtMillis)
        store.skipNextOccurrence(task.id, now, ZoneOffset.UTC)
        store.clearSkipNext(task.id)
        assertNull(store.getById(task.id)?.skipNextTriggerAtMillis)
        store.saveEdits(task.copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = skip))
        assertNull(store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        assertNull(store.skipNextOccurrence("missing", now, ZoneOffset.UTC))
    }

    @Test
    fun retainsLatestFifteenRunRecordsAcrossEditsAndReloads() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val store = AutomationStore(file, Json) { 0L }
        val task = sampleTask()
        store.upsert(task)
        repeat(20) { index ->
            store.updateTask(task.id) {
                val record = AutomationRunRecord(
                    startedAt = index.toLong(),
                    finishedAt = index + 1L,
                    status = AutomationRunStatus.SUCCESS,
                    summary = "Run $index",
                )
                it.copy(recentRuns = AutomationStore.appendRunRecord(it.recentRuns, record))
            }
        }
        store.saveEdits(task.copy(name = "Edited"))
        val saved = AutomationStore(file, Json).getById(task.id)!!
        assertEquals("Edited", saved.name)
        assertEquals((19L downTo 5L).toList(), saved.recentRuns.map { it.startedAt })
        assertEquals(15, saved.recentRuns.map { it.id }.toSet().size)
    }

    @Test
    fun changingASkipAfterItsTriggerDoesNotResurrectItInTheCatchUpWindow() = runBlocking {
        val trigger = Instant.parse("2027-02-04T18:05:00Z").toEpochMilli()
        var now = trigger - 1_000L
        val store = AutomationStore(File(temporaryFolder.root, "tasks.json"), Json) { now }
        val task = sampleTask()
        store.upsert(task)
        assertEquals(trigger, store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        now = trigger + 1_000L
        assertEquals(trigger + 86_400_000L, store.skipNextOccurrence(task.id, now, ZoneOffset.UTC))
        store.clearSkipNext(task.id)
        assertTrue(AutomationScheduleCalculator.dueTriggers(store.load(), now, ZoneOffset.UTC).isEmpty())
    }

    @Test
    fun preservesOneShotWithPendingFollowUpAndCancelsWhenDisabledOrDeleted() = runBlocking {
        val pending = mutableSetOf("retry", "deleted")
        val cancelled = mutableListOf<String>()
        val store = AutomationStore(
            File(temporaryFolder.root, "tasks.json"),
            Json,
            nowMillis = { 0L },
            cancelFollowUps = {
                cancelled += it
                pending -= it
            },
            hasFollowUp = pending::contains,
        )
        val task = sampleTask().copy(
            id = "retry",
            scheduleType = AutomationScheduleType.ONCE,
            oneShotEpochMillis = 10L,
            lastRunAt = 10L,
            lastStatus = AutomationRunStatus.FAILED,
        )
        store.upsert(task)
        store.upsert(task.copy(id = "deleted"))
        store.expireMissedTasks(600_000L)
        assertEquals(task, store.getById(task.id))
        assertTrue(store.getById("deleted")!!.enabled)
        store.setEnabled(task.id, false)
        store.delete("deleted")
        assertEquals(listOf("retry", "deleted"), cancelled)
        assertTrue(pending.isEmpty())
    }

    @Test
    fun editsInvalidateFollowUpsAndOldRunFinalizationWhileRuntimeUpdatesKeepRevision() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val cancelled = mutableListOf<String>()
        val store = AutomationStore(file, Json, { 0L }, { cancelled += it }, { false })
        val task = sampleTask().copy(scheduleType = AutomationScheduleType.ONCE, oneShotEpochMillis = 50L)
        store.upsert(task)
        store.updateTask(task.id) { it.copy(lastStatus = AutomationRunStatus.RUNNING, fixedConversationId = "fixed") }
        assertTrue(store.getById(task.id)!!.acceptsFollowUp(task.configRevision))
        assertTrue(cancelled.isEmpty())

        store.saveEdits(task.copy(assistantId = "new", oneShotEpochMillis = 100L))
        val edited = AutomationStore(file, Json).getById(task.id)!!
        assertEquals(1L, edited.configRevision)
        assertEquals(listOf(task.id), cancelled)
        assertFalse(edited.acceptsFollowUp(task.configRevision))
        assertTrue(edited.acceptsFollowUp(edited.configRevision))

        store.setEnabled(task.id, false)
        store.setEnabled(task.id, true)
        val reenabled = store.getById(task.id)!!
        assertEquals(2L, reenabled.configRevision)
        assertFalse(reenabled.acceptsFollowUp(edited.configRevision))
        assertEquals(listOf(task.id, task.id, task.id), cancelled)
    }

    @Test
    fun savingSkipUsesEditedScheduleAndOneClockReadingPerMutation() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        var clockReads = 0
        val now = Instant.parse("2027-03-04T09:00:00Z").toEpochMilli()
        val persistedOnEdit = mutableListOf<AutomationTask>()
        val store = AutomationStore(
            file,
            Json,
            nowMillis = {
                clockReads++
                now
            },
            cancelFollowUps = {
                persistedOnEdit += Json.decodeFromString<List<AutomationTask>>(file.readText()).single()
            },
            hasFollowUp = { false },
        )
        val task = sampleTask().copy(scheduleType = AutomationScheduleType.DAILY)
        store.upsert(task, skipNext = true)
        val created = store.getById(task.id)!!
        assertEquals(1, clockReads)
        assertEquals(
            AutomationScheduleCalculator.nextUnskippedTriggerAtMillis(created, now),
            created.skipNextTriggerAtMillis
        )

        store.saveEdits(task.copy(times = listOf(AutomationTimeOfDay(22, 0))), skipNext = true)
        val edited = store.getById(task.id)!!
        assertEquals(2, clockReads)
        assertEquals(
            AutomationScheduleCalculator.nextUnskippedTriggerAtMillis(edited, now),
            edited.skipNextTriggerAtMillis
        )
        assertFalse(created.skipNextTriggerAtMillis == edited.skipNextTriggerAtMillis)
        assertEquals(listOf(edited), persistedOnEdit)
        store.saveEdits(edited.copy(name = "Renamed"), skipNext = false)
        assertEquals(3, clockReads)
        val cleared = persistedOnEdit.last()
        assertEquals("Renamed", cleared.name)
        assertNull(cleared.skipNextTriggerAtMillis)
    }

    @Test
    fun updatesDeleteAndConcurrentMutationsPreserveOtherFields() = runBlocking {
        val file = File(temporaryFolder.root, "tasks.json")
        val store = AutomationStore(file, Json) { 0L }
        val task = sampleTask("assistant")
        val other = task.copy(id = "other")
        store.upsert(task)
        store.upsert(task.copy(name = "Updated"))
        store.upsert(other)

        coroutineScope {
            launch { store.setEnabled(task.id, false) }
            launch { store.updateTask(task.id) { it.copy(lastRunAt = 42L) } }
        }
        val updated = store.getById(task.id)!!
        assertEquals("Updated", updated.name)
        assertEquals(42L, updated.lastRunAt)
        assertFalse(updated.enabled)
        assertEquals(other, store.getById(other.id))

        store.delete(task.id)
        assertNull(store.getById(task.id))
        assertEquals(listOf(other), AutomationStore(file, Json).load())
    }

    @Test
    fun corruptJsonLoadsEmptyAndAcceptsNewTasks() = runBlocking {
        val file = temporaryFolder.newFile("tasks.json")
        file.writeText("{broken")
        val store = AutomationStore(file, Json) { 0L }
        val task = sampleTask("assistant")

        assertEquals(emptyList<AutomationTask>(), store.load())
        store.upsert(task)
        assertEquals(listOf(task), AutomationStore(file, Json).load())
    }
}
