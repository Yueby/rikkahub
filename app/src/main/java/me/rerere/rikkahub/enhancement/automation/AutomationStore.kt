package me.rerere.rikkahub.enhancement.automation

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.ZoneId
import java.util.logging.Level
import java.util.logging.Logger

class AutomationStore internal constructor(
    private val storageFile: File,
    private val json: Json,
    private val nowMillis: () -> Long,
    private val cancelFollowUps: (String) -> Unit,
    private val hasFollowUp: (String) -> Boolean,
) {
    constructor(storageFile: File, json: Json, nowMillis: () -> Long = System::currentTimeMillis) :
        this(storageFile, json, nowMillis, {}, { false })

    constructor(context: Context, json: Json) : this(
        File(context.filesDir, "automation/tasks.json"),
        json,
        System::currentTimeMillis,
        { AutomationScheduler.cancelPendingFollowUpAlarms(context, it) },
        { AutomationScheduler.hasPendingFollowUpAlarm(context, it) },
    )

    private val mutex = Mutex()
    private var loaded = false
    private val tasks = MutableStateFlow<List<AutomationTask>>(emptyList())
    val tasksFlow: StateFlow<List<AutomationTask>> = tasks.asStateFlow()

    suspend fun load(): List<AutomationTask> = withContext(Dispatchers.IO) {
        mutex.withLock { loadLocked() }
    }

    suspend fun getById(taskId: String): AutomationTask? = load().firstOrNull { it.id == taskId }

    suspend fun upsert(task: AutomationTask, skipNext: Boolean? = null) = mutate { current ->
        val now = nowMillis()
        if (current.any { it.id == task.id }) {
            current.map {
                if (it.id == task.id) task.withActivationFrom(it, now).withSkipNext(skipNext, now) else it
            }
        } else {
            current + task.copy(scheduleActivatedAtMillis = now, skipNextTriggerAtMillis = null).withSkipNext(skipNext, now)
        }
    }

    suspend fun delete(taskId: String) = mutate { current -> current.filterNot { it.id == taskId } }

    suspend fun setEnabled(taskId: String, enabled: Boolean) = updateTask(taskId) { it.copy(enabled = enabled) }

    suspend fun disableTasksOfAssistant(assistantId: String): Int {
        var disabled = 0
        mutate { current ->
            current.map { task ->
                if (task.enabled && task.assistantId == assistantId) {
                    disabled++
                    task.copy(enabled = false)
                } else {
                    task
                }
            }
        }
        return disabled
    }

    suspend fun saveEdits(edit: AutomationTask, enabled: Boolean? = null, skipNext: Boolean? = null) =
        updateTaskWithSkip(edit.id, skipNext) { latest ->
            latest.copy(
                enabled = enabled ?: latest.enabled,
                name = edit.name,
                assistantId = edit.assistantId,
                prompt = edit.prompt,
                scheduleType = edit.scheduleType,
                daysOfWeek = edit.daysOfWeek,
                times = edit.times,
                oneShotEpochMillis = edit.oneShotEpochMillis,
                conversationMode = edit.conversationMode,
                fixedConversationId = latest.fixedConversationId.takeIf { latest.assistantId == edit.assistantId },
                approvalMode = edit.approvalMode,
                modelIdOverride = edit.modelIdOverride,
                reasoningLevelOverride = edit.reasoningLevelOverride,
                unlockBeforeRun = edit.unlockBeforeRun,
                relockAfterRun = edit.relockAfterRun,
                timeoutSeconds = edit.timeoutSeconds,
                cnHolidayMode = edit.cnHolidayMode,
                randomOffsetMinutes = edit.randomOffsetMinutes,
                retryOnFailure = edit.retryOnFailure,
                guardWhenScreenActive = edit.guardWhenScreenActive,
            )
        }

    suspend fun skipNextOccurrence(
        taskId: String,
        now: Long = nowMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Long? {
        var skippedAt: Long? = null
        mutate { current ->
            current.map { task ->
                if (task.id != taskId || !task.enabled || task.scheduleType == AutomationScheduleType.ONCE) {
                    return@map task
                }
                val next = AutomationScheduleCalculator.nextUnskippedTriggerAtMillis(task, now, zoneId)
                skippedAt = next
                if (next == null) task else task.replaceSkip(next, now)
            }
        }
        return skippedAt
    }

    suspend fun clearSkipNext(taskId: String) = mutate { current ->
        current.map { if (it.id == taskId) it.replaceSkip(null, nowMillis()) else it }
    }

    private fun AutomationTask.withSkipNext(skipNext: Boolean?, now: Long): AutomationTask = when (skipNext) {
        true -> if (scheduleType != AutomationScheduleType.ONCE) {
            AutomationScheduleCalculator.nextUnskippedTriggerAtMillis(this, now)?.let { replaceSkip(it, now) } ?: this
        } else {
            this
        }
        false -> replaceSkip(null, now)
        null -> this
    }

    private fun AutomationTask.replaceSkip(trigger: Long?, now: Long): AutomationTask {
        val previousSkip = skipNextTriggerAtMillis
        // A skipped time that has already passed must stay excluded from alarm catch-up.
        val activatedAt = if (previousSkip != null && previousSkip <= now && previousSkip != trigger) {
            maxOf(scheduleActivatedAtMillis, previousSkip + 1)
        } else {
            scheduleActivatedAtMillis
        }
        return copy(scheduleActivatedAtMillis = activatedAt, skipNextTriggerAtMillis = trigger)
    }

    suspend fun recoverInterruptedRuns(activeTaskId: () -> String? = { null }) = mutate { current ->
        current.map { task ->
            if (task.lastStatus == AutomationRunStatus.RUNNING && task.id != activeTaskId()) {
                val consumedOnce = task.scheduleType == AutomationScheduleType.ONCE &&
                    task.oneShotEpochMillis?.let { it in task.scheduleActivatedAtMillis..task.consumedTriggerBoundary } == true &&
                    !hasFollowUp(task.id)
                val summary = "上次执行因进程中断未完成"
                val finishedAt = nowMillis()
                task.copy(
                    enabled = task.enabled && !consumedOnce,
                    lastStatus = AutomationRunStatus.FAILED,
                    lastSummary = summary,
                    lastRunAssistantId = task.lastRunAssistantId ?: task.assistantId,
                    recentRuns = appendRunRecord(
                        task.recentRuns,
                        AutomationRunRecord(
                            startedAt = task.lastRunAt ?: finishedAt,
                            finishedAt = finishedAt,
                            status = AutomationRunStatus.FAILED,
                            summary = summary,
                            conversationId = task.lastConversationId,
                            ownerAssistantId = task.lastRunAssistantId ?: task.assistantId,
                        ),
                    ),
                )
            } else {
                task
            }
        }
    }

    internal suspend fun expireMissedTasks(now: Long, protectedTaskIds: Set<String> = emptySet()) = mutate { current ->
        current.map { previous ->
            val task = if (previous.skipNextTriggerAtMillis?.let { it < now - AutomationScheduleCalculator.GRACE_MS } == true) {
                previous.copy(skipNextTriggerAtMillis = null)
            } else {
                previous
            }
            if (task.id !in protectedTaskIds && AutomationScheduleCalculator.isExpiredOnce(task, now) &&
                !hasFollowUp(task.id)
            ) {
                task.copy(enabled = false, lastStatus = AutomationRunStatus.SKIPPED, lastSummary = "已错过计划时间")
            } else {
                task
            }
        }
    }

    suspend fun updateTask(taskId: String, transform: (AutomationTask) -> AutomationTask) =
        updateTaskWithSkip(taskId, null, transform)

    private suspend fun updateTaskWithSkip(
        taskId: String,
        skipNext: Boolean?,
        transform: (AutomationTask) -> AutomationTask,
    ) = mutate { current ->
        val now = nowMillis()
        current.map {
            if (it.id == taskId) transform(it).withActivationFrom(it, now).withSkipNext(skipNext, now) else it
        }
    }

    private fun AutomationTask.withActivationFrom(previous: AutomationTask, now: Long): AutomationTask {
        val activated = (enabled && !previous.enabled) || scheduleType != previous.scheduleType ||
            daysOfWeek != previous.daysOfWeek || times != previous.times ||
            oneShotEpochMillis != previous.oneShotEpochMillis || cnHolidayMode != previous.cnHolidayMode ||
            randomOffsetMinutes != previous.randomOffsetMinutes
        val assistantChanged = assistantId != previous.assistantId
        val configChanged = activated || assistantChanged || name != previous.name || prompt != previous.prompt ||
            conversationMode != previous.conversationMode || approvalMode != previous.approvalMode ||
            modelIdOverride != previous.modelIdOverride || reasoningLevelOverride != previous.reasoningLevelOverride ||
            unlockBeforeRun != previous.unlockBeforeRun || relockAfterRun != previous.relockAfterRun ||
            timeoutSeconds != previous.timeoutSeconds || retryOnFailure != previous.retryOnFailure ||
            guardWhenScreenActive != previous.guardWhenScreenActive
        return copy(
            configRevision = if (configChanged) previous.configRevision + 1 else previous.configRevision,
            scheduleActivatedAtMillis = if (activated) now else previous.scheduleActivatedAtMillis,
            skipNextTriggerAtMillis = if (activated) null else skipNextTriggerAtMillis,
            recentRuns = if (assistantChanged) recentRuns.map { record ->
                if (record.ownerAssistantId == null) record.copy(ownerAssistantId = previous.assistantId) else record
            } else {
                recentRuns
            },
            lastRunAssistantId = if (assistantChanged && (lastRunAt != null || lastSummary != null || lastConversationId != null)) {
                lastRunAssistantId ?: previous.assistantId
            } else {
                lastRunAssistantId
            },
        )
    }

    private fun loadLocked(): List<AutomationTask> {
        if (!loaded) {
            tasks.value = try {
                if (storageFile.exists()) json.decodeFromString(storageFile.readText()) else emptyList()
            } catch (e: IOException) {
                logger.log(Level.WARNING, "Could not read automation tasks", e)
                emptyList()
            } catch (e: IllegalArgumentException) {
                logger.log(Level.WARNING, "Could not decode automation tasks", e)
                emptyList()
            }
            loaded = true
        }
        return tasks.value
    }

    private suspend fun mutate(transform: (List<AutomationTask>) -> List<AutomationTask>) {
        withContext(Dispatchers.IO) {
            mutex.withLock {
                val previous = loadLocked()
                val updated = transform(previous)
                if (updated != previous) {
                    persist(updated)
                    val updatedById = updated.associateBy { it.id }
                    previous.forEach { task ->
                        val latest = updatedById[task.id]
                        if (latest == null || (task.enabled && !latest.enabled) || latest.configRevision != task.configRevision) {
                            runCatching { cancelFollowUps(task.id) }.onFailure {
                                logger.log(Level.WARNING, "Could not cancel automation follow-up alarms", it)
                            }
                        }
                    }
                    tasks.value = updated
                }
            }
        }
    }

    private fun persist(updated: List<AutomationTask>) {
        val target = storageFile.absoluteFile
        target.parentFile?.mkdirs()
        val temporary = File(target.parentFile, "${target.name}.tmp")
        try {
            temporary.outputStream().use {
                it.write(json.encodeToString(updated).encodeToByteArray())
                it.fd.sync()
            }
            Files.move(
                temporary.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING
            )
        } finally {
            temporary.delete()
        }
    }

    companion object {
        private val logger: Logger = Logger.getLogger(AutomationStore::class.java.name)

        fun appendRunRecord(runs: List<AutomationRunRecord>, record: AutomationRunRecord): List<AutomationRunRecord> =
            listOf(record) + runs.take(14)

        // Restore runs before the store is initialized. A read/write failure must abort the restore.
        fun disableAllOnDisk(storageFile: File, json: Json): List<String> {
            if (!storageFile.exists()) return emptyList()
            val tasks = json.decodeFromString<List<AutomationTask>>(storageFile.readText())
            if (tasks.isNotEmpty()) {
                AutomationStore(storageFile, json).persist(
                    tasks.map { it.copy(enabled = false, configRevision = it.configRevision + 1) },
                )
            }
            return tasks.map { it.id }
        }
    }
}
