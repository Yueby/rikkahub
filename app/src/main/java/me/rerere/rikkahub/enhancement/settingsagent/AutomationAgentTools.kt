package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.ai.core.ReasoningLevel
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.ModelType
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.enhancement.automation.AutomationConversationMode
import me.rerere.rikkahub.enhancement.automation.AutomationHolidayMode
import me.rerere.rikkahub.enhancement.automation.AutomationScheduleCalculator
import me.rerere.rikkahub.enhancement.automation.AutomationScheduleType
import me.rerere.rikkahub.enhancement.automation.AutomationStore
import me.rerere.rikkahub.enhancement.automation.AutomationTask
import me.rerere.rikkahub.enhancement.automation.AutomationTimeOfDay
import kotlin.uuid.Uuid

data class AutomationEnvironmentSnapshot(
    val phoneUseSupported: Boolean,
    val shizukuStatus: String,
    val phoneUseBackend: String,
    val hasDevicePin: Boolean,
    val canScheduleExactAlarms: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val floatingWindowReady: Boolean,
)

interface AutomationAgentAdapter {
    suspend fun listTasks(): List<AutomationTask>
    suspend fun getTask(taskId: String): AutomationTask?
    suspend fun upsertTask(task: AutomationTask, isUpdate: Boolean, skipNext: Boolean? = null): AutomationTask
    suspend fun editTask(task: AutomationTask, enabled: Boolean?, skipNext: Boolean? = null): AutomationTask =
        upsertTask(task, isUpdate = true, skipNext = skipNext)
    suspend fun setEnabled(taskId: String, enabled: Boolean): AutomationTask?
    suspend fun deleteTask(taskId: String): Boolean
    fun environmentSnapshot(): AutomationEnvironmentSnapshot
}

internal class StoreAutomationAgentAdapter(
    private val store: AutomationStore,
    private val rescheduleAll: suspend () -> Unit,
    private val environment: () -> AutomationEnvironmentSnapshot,
) : AutomationAgentAdapter {
    override suspend fun listTasks() = store.load()
    override suspend fun getTask(taskId: String) = store.getById(taskId)
    override fun environmentSnapshot() = environment()

    // Once persisted, finish updating alarms even if the chat turn is cancelled.
    private suspend fun mutate(change: suspend () -> Unit) = withContext(NonCancellable) {
        change()
        rescheduleAll()
    }

    override suspend fun upsertTask(task: AutomationTask, isUpdate: Boolean, skipNext: Boolean?): AutomationTask {
        if (isUpdate) return editTask(task, task.enabled, skipNext)
        mutate { store.upsert(task, skipNext) }
        return requireTask(task.id)
    }

    override suspend fun editTask(task: AutomationTask, enabled: Boolean?, skipNext: Boolean?): AutomationTask {
        // A one-shot run may have disabled itself while the agent was preparing a partial edit.
        mutate { store.saveEdits(task, enabled, skipNext) }
        return requireTask(task.id)
    }

    override suspend fun setEnabled(taskId: String, enabled: Boolean): AutomationTask? {
        mutate { store.setEnabled(taskId, enabled) }
        return getTask(taskId)
    }

    override suspend fun deleteTask(taskId: String): Boolean {
        if (getTask(taskId) == null) return false
        mutate { store.delete(taskId) }
        return true
    }
}

private suspend fun AutomationAgentAdapter.requireTask(id: String) =
    requireNotNull(getTask(id)) { "Scheduled task does not exist" }

private inline fun <reified T : Enum<T>> enumSchema() = buildJsonObject {
    put("type", "string")
    put("enum", JsonArray(enumValues<T>().map { JsonPrimitive(it.name) }))
}

private val taskIdSchema = type("string", "Existing task id from automation_list. Omit on creation.")
private val taskProperties = mapOf(
    "id" to taskIdSchema,
    "name" to type("string"),
    "prompt" to type("string"),
    "assistantId" to type("string", "Assistant UUID. Defaults to the current assistant."),
    "enabled" to type("boolean", "Defaults to true."),
    "scheduleType" to enumSchema<AutomationScheduleType>(),
    "daysOfWeek" to buildJsonObject {
        put("type", "array")
        put("description", "Monday=1 through Sunday=7. Defaults to weekdays.")
        putJsonObject("items") {
            put("type", "integer")
            put("minimum", 1)
            put("maximum", 7)
        }
    },
    "times" to buildJsonObject {
        put("type", "array")
        put("items", type("string", "Local HH:mm, e.g. 18:05"))
    },
    "oneShotEpochMillis" to type("integer", "Required for ONCE. Future Unix time in milliseconds when enabled."),
    "conversationMode" to enumSchema<AutomationConversationMode>(),
    "approvalMode" to enumSchema<ToolApprovalMode>(),
    "modelIdOverride" to type("string", "Enabled chat model UUID. Empty string or null follows the assistant."),
    "reasoningLevelOverride" to type("string", "OFF, AUTO, LOW, MEDIUM, HIGH, XHIGH, MAX. Empty string or null follows the assistant."),
    "unlockBeforeRun" to type("boolean", "Defaults to false. Never request or supply a device PIN."),
    "relockAfterRun" to type("boolean", "Defaults to true when unlocking."),
    "timeoutSeconds" to type("integer", "30..600, default 180."),
    "cnHolidayMode" to enumSchema<AutomationHolidayMode>(),
    "randomOffsetMinutes" to type("integer", "0..30 forward-only random delay minutes for recurring schedules."),
    "retryOnFailure" to type("boolean", "Auto-retry once after 2 minutes on failure or timeout."),
    "guardWhenScreenActive" to type("boolean", "When screen is unlocked and active, show a 5s skip/snooze prompt before taking over."),
    "skipNext" to type("boolean", "Set true to skip the next recurring occurrence, false to cancel skip."),
)

internal const val AUTOMATION_MUTATION_BLOCKED = "定时自动化运行期间禁止自动创建、修改、启停或删除定时任务，请在手动聊天或定时自动化设置页操作。"

internal fun createAutomationAgentTools(
    automation: AutomationAgentAdapter,
    loadSettings: suspend () -> Settings,
    currentAssistantId: Uuid? = null,
    mutationLock: Mutex = Mutex(),
    isAutomationRun: suspend () -> Boolean = { false },
): List<Tool> = listOf(
    tool(
        SettingsAgentToolNames.AUTOMATION_LIST,
        "List scheduled tasks and device readiness, or inspect one by id. The device PIN is user-managed only.",
        properties = mapOf("id" to taskIdSchema, "offset" to type("integer", "Use nextOffset to continue a large list.")),
    ) { input ->
        val settings = loadSettings()
        val tasks = input.text("id")?.let { listOf(automation.requireTask(it)) } ?: automation.listTasks()
        val offset = input.number("offset", 0)
        require(offset >= 0 && (offset == 0 || "id" !in input)) { "Invalid task list offset" }
        val environment = automation.environmentSnapshot().toJson()
        // Leave space for the envelope so the common result limit never discards the task IDs.
        var remaining = SETTINGS_RESULT_MAX_BYTES - environment.toString().encodeToByteArray().size - 256
        val page = buildJsonArray {
            for (index in offset until tasks.size) {
                val task = tasks[index].details(settings, currentAssistantId)
                remaining -= task.toString().encodeToByteArray().size + 1
                if (remaining < 0) break
                add(task)
            }
        }
        buildJsonObject {
            put("tasks", page)
            put("environment", environment)
            put("total", tasks.size)
            if (offset + page.size < tasks.size) put("nextOffset", offset + page.size)
        }
    },
    tool(
        SettingsAgentToolNames.AUTOMATION_UPSERT,
        "Create a scheduled task with name and prompt, or supply id to update only specified fields. " +
            "Defaults to WEEKLY at 18:05, REUSE_CONVERSATION and FULL tool access (no approval during runs).",
        mutationLock, taskProperties,
    ) { input ->
        check(!isAutomationRun()) { AUTOMATION_MUTATION_BLOCKED }
        require(input.keys.all { it in taskProperties }) { "Unknown scheduled task field" }
        val existing = input.text("id")?.let { automation.requireTask(it) }
        val settings = loadSettings()
        val task = input.parseTask(existing, settings, currentAssistantId, automation.environmentSnapshot().phoneUseSupported)
        val skipNext = input.flag("skipNext")
        val saved = if (existing == null) automation.upsertTask(task, isUpdate = false, skipNext = skipNext)
        else automation.editTask(task, input.flag("enabled"), skipNext = skipNext)
        saved.details(settings, currentAssistantId)
    },
    tool(
        SettingsAgentToolNames.AUTOMATION_TOGGLE, "Enable or disable a scheduled task by id.",
        mutationLock, mapOf("id" to taskIdSchema, "enabled" to type("boolean")), listOf("id", "enabled"),
    ) { input ->
        check(!isAutomationRun()) { AUTOMATION_MUTATION_BLOCKED }
        val id = input.requireText("id")
        val enabled = requireNotNull(input.flag("enabled")) { "Missing enabled" }
        if (enabled) automation.requireTask(id).copy(enabled = true).validateSchedule()
        val saved = requireNotNull(automation.setEnabled(id, enabled)) { "Scheduled task does not exist" }
        buildJsonObject { putTaskSummary(saved) }
    },
    tool(
        SettingsAgentToolNames.AUTOMATION_DELETE, "Delete a scheduled task by id.",
        mutationLock, mapOf("id" to taskIdSchema), listOf("id"),
    ) { input ->
        check(!isAutomationRun()) { AUTOMATION_MUTATION_BLOCKED }
        val task = automation.requireTask(input.requireText("id"))
        require(automation.deleteTask(task.id)) { "Scheduled task does not exist" }
        deletionResult(task.name)
    },
)

private fun JsonObject.parseTask(
    existing: AutomationTask?,
    settings: Settings,
    currentAssistantId: Uuid?,
    phoneUseSupported: Boolean,
): AutomationTask {
    val base = existing ?: AutomationTask(
        name = requireText("name"),
        prompt = requireText("prompt"),
        assistantId = (currentAssistantId ?: settings.assistantId).toString(),
        unlockBeforeRun = false,
    )
    val assistantId = Uuid.parseOrNull(text("assistantId") ?: base.assistantId)
    require(settings.assistants.any { it.id == assistantId }) { "Unknown assistantId" }
    val modelId = overrideText("modelIdOverride", base.modelIdOverride)?.let { raw ->
        val id = Uuid.parseOrNull(raw)
        require(settings.providers.any { provider ->
            provider.enabled && provider.models.any { it.id == id && it.type == ModelType.CHAT }
        }) { "modelIdOverride must identify a chat model in an enabled provider" }
        id.toString()
    }
    val schedule = text("scheduleType")?.let { enumValueFor<AutomationScheduleType>(it, "scheduleType") } ?: base.scheduleType
    val requestedHolidayMode = text("cnHolidayMode")?.let { enumValueFor<AutomationHolidayMode>(it, "cnHolidayMode") }
    require(requestedHolidayMode != AutomationHolidayMode.WORKDAYS_ONLY || schedule == AutomationScheduleType.WEEKLY) {
        "WORKDAYS_ONLY requires a WEEKLY schedule"
    }
    val oneShot = get("oneShotEpochMillis")?.let {
        requireNotNull((it as? JsonPrimitive)?.takeUnless { value -> value.isString }?.longOrNull) {
            "Expected an integer for oneShotEpochMillis"
        }
    } ?: base.oneShotEpochMillis
    val unlock = (flag("unlockBeforeRun") ?: base.unlockBeforeRun) && phoneUseSupported
    val randomOffset = number("randomOffsetMinutes", base.randomOffsetMinutes).coerceIn(0, 30)
    return base.copy(
        name = text("name")?.trim() ?: base.name,
        prompt = text("prompt")?.trim() ?: base.prompt,
        assistantId = assistantId.toString(),
        enabled = flag("enabled") ?: base.enabled,
        scheduleType = schedule,
        daysOfWeek = get("daysOfWeek")?.let { days ->
            require(days is JsonArray) { "Expected an integer array for daysOfWeek" }
            days.map { day ->
                val number = (day as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                require(number != null && number in 1..7) { "daysOfWeek must contain integers 1..7" }
                number
            }.toSet()
        } ?: base.daysOfWeek,
        times = stringList("times")?.distinct()?.sorted()?.map { time ->
            require(timeFormat.matches(time)) { "Expected HH:mm between 00:00 and 23:59" }
            AutomationTimeOfDay(time.take(2).toInt(), time.takeLast(2).toInt())
        } ?: base.times,
        oneShotEpochMillis = oneShot.takeIf { schedule == AutomationScheduleType.ONCE },
        conversationMode = text("conversationMode")?.let { enumValueFor<AutomationConversationMode>(it, "conversationMode") }
            ?: base.conversationMode,
        approvalMode = text("approvalMode")?.let { enumValueFor<ToolApprovalMode>(it, "approvalMode") } ?: base.approvalMode,
        modelIdOverride = modelId,
        reasoningLevelOverride = overrideText("reasoningLevelOverride", base.reasoningLevelOverride?.name)?.let {
            enumValueFor<ReasoningLevel>(it, "reasoningLevelOverride")
        },
        unlockBeforeRun = unlock,
        relockAfterRun = (flag("relockAfterRun") ?: (!base.unlockBeforeRun || base.relockAfterRun)) && unlock,
        timeoutSeconds = number("timeoutSeconds", base.timeoutSeconds).coerceIn(30, 600),
        cnHolidayMode = if (schedule == AutomationScheduleType.WEEKLY) requestedHolidayMode ?: base.cnHolidayMode
        else AutomationHolidayMode.NONE,
        randomOffsetMinutes = if (schedule == AutomationScheduleType.ONCE) 0 else randomOffset,
        retryOnFailure = flag("retryOnFailure") ?: base.retryOnFailure,
        guardWhenScreenActive = (flag("guardWhenScreenActive") ?: base.guardWhenScreenActive) && phoneUseSupported,
    ).also {
        require(it.name.isNotBlank() && it.prompt.isNotBlank()) { "name and prompt cannot be blank" }
        it.validateSchedule()
    }
}

private val timeFormat = Regex("([01][0-9]|2[0-3]):[0-5][0-9]")

private fun JsonObject.overrideText(key: String, previous: String?): String? = when (get(key)) {
    null -> previous
    JsonNull -> null
    else -> requireText(key).takeUnless { it.isBlank() }
}

private inline fun <reified T : Enum<T>> enumValueFor(value: String, key: String): T =
    requireNotNull(enumValues<T>().firstOrNull { it.name == value }) { "Invalid $key" }

private fun AutomationTask.validateSchedule() {
    if (scheduleType == AutomationScheduleType.ONCE) {
        requireNotNull(oneShotEpochMillis) { "ONCE requires oneShotEpochMillis" }
        require(!enabled || oneShotEpochMillis > System.currentTimeMillis()) { "Choose a future oneShotEpochMillis" }
    } else {
        require(times.isNotEmpty()) { "Recurring schedules require at least one time" }
        require(scheduleType != AutomationScheduleType.WEEKLY || daysOfWeek.isNotEmpty()) { "WEEKLY requires daysOfWeek" }
        require(cnHolidayMode != AutomationHolidayMode.WORKDAYS_ONLY || daysOfWeek.any { it in 1..5 }) {
            "WORKDAYS_ONLY requires at least one day from Monday through Friday"
        }
    }
}

private fun JsonObjectBuilder.putTaskSummary(task: AutomationTask) {
    put("id", task.id)
    put("name", redactFreeTextSecrets(task.name))
    put("enabled", task.enabled)
    put("nextTriggerAtMillis", AutomationScheduleCalculator.nextTriggerAtMillis(task, System.currentTimeMillis()))
}

private fun AutomationTask.details(settings: Settings, currentAssistantId: Uuid?): JsonObject {
    val details = fullDetails(settings, currentAssistantId != null && assistantId == currentAssistantId.toString())
    if (details.toString().encodeToByteArray().size < SETTINGS_RESULT_MAX_BYTES - 1024) return details
    return buildJsonObject {
        val safeName = redactFreeTextSecrets(name)
        putTaskSummary(this@details.copy(name = safeName.take(safeName.safeTextBoundary(120))))
        putAutomationOptions(this@details)
        put("truncated", true)
        put("note", "Task details exceed the result limit. Use partial updates to keep omitted fields unchanged.")
    }
}

private fun JsonObjectBuilder.putAutomationOptions(task: AutomationTask) {
    put("cnHolidayMode", task.cnHolidayMode.name)
    put("randomOffsetMinutes", task.randomOffsetMinutes)
    put("retryOnFailure", task.retryOnFailure)
    put("guardWhenScreenActive", task.guardWhenScreenActive)
    put("skipNext", AutomationScheduleCalculator.hasActiveSkip(task, System.currentTimeMillis()))
    put("skipNextTriggerAtMillis", task.skipNextTriggerAtMillis)
}

private fun AutomationTask.fullDetails(settings: Settings, includeHistory: Boolean) = buildJsonObject {
    putTaskSummary(this@fullDetails)
    put("assistantId", assistantId)
    put("assistantName", settings.assistants.firstOrNull { it.id.toString() == assistantId }?.name?.let(::redactFreeTextSecrets))
    put("prompt", redactFreeTextSecrets(prompt))
    put("scheduleType", scheduleType.name)
    put("daysOfWeek", JsonArray(daysOfWeek.sorted().map(::JsonPrimitive)))
    put("times", JsonArray(times.map { JsonPrimitive(it.toDisplayString()) }))
    put("oneShotEpochMillis", oneShotEpochMillis)
    put("conversationMode", conversationMode.name)
    put("approvalMode", approvalMode.name)
    put("modelIdOverride", modelIdOverride)
    put("reasoningLevelOverride", reasoningLevelOverride?.name)
    put("unlockBeforeRun", unlockBeforeRun)
    put("relockAfterRun", relockAfterRun)
    put("timeoutSeconds", timeoutSeconds)
    putAutomationOptions(this@fullDetails)
    put("lastRunAt", lastRunAt)
    put("lastStatus", lastStatus.name)
    if (includeHistory) {
        if (lastRunAssistantId == null || lastRunAssistantId == assistantId) {
            put("lastSummary", lastSummary?.let(::redactFreeTextSecrets))
            put("lastConversationId", lastConversationId)
        }
        putJsonArray("recentRuns") {
            recentRuns.asSequence().filter { it.ownerAssistantId == null || it.ownerAssistantId == assistantId }
                .take(5).forEach { record ->
                add(buildJsonObject {
                    put("id", record.id)
                    put("startedAt", record.startedAt)
                    put("finishedAt", record.finishedAt)
                    put("status", record.status.name)
                    put("summary", redactFreeTextSecrets(record.summary))
                    put("conversationId", record.conversationId)
                    put("isManual", record.isManual)
                    put("isRetry", record.isRetry)
                })
            }
        }
    }
}

private fun AutomationEnvironmentSnapshot.toJson() = buildJsonObject {
    put("phoneUseSupported", phoneUseSupported)
    put("canScheduleExactAlarms", canScheduleExactAlarms)
    put("ignoringBatteryOptimizations", ignoringBatteryOptimizations)
    if (phoneUseSupported) {
        put("shizukuStatus", shizukuStatus)
        put("phoneUseBackend", phoneUseBackend)
        put("hasDevicePin", hasDevicePin)
        put("floatingWindowReady", floatingWindowReady)
        if (!hasDevicePin) put("note", "Only the user can enter a device PIN manually in Automation & Device Settings.")
    }
}
