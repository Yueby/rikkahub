package me.rerere.rikkahub.enhancement.automation

import kotlinx.serialization.Serializable
import me.rerere.ai.core.ReasoningLevel
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import java.util.Locale
import kotlin.uuid.Uuid

@Serializable
enum class AutomationScheduleType { ONCE, DAILY, WEEKLY }

@Serializable
enum class AutomationHolidayMode { NONE, WORKDAYS_ONLY }

@Serializable
enum class AutomationConversationMode { REUSE_CONVERSATION, NEW_CONVERSATION }

@Serializable
enum class AutomationRunStatus { NEVER, RUNNING, SUCCESS, FAILED, TIMEOUT, SKIPPED }

@Serializable
data class AutomationRunRecord(
    val id: String = Uuid.random().toString(),
    val startedAt: Long,
    val finishedAt: Long,
    val status: AutomationRunStatus,
    val summary: String,
    val conversationId: String? = null,
    val isManual: Boolean = false,
    val isRetry: Boolean = false,
    internal val ownerAssistantId: String? = null,
)

@Serializable
data class AutomationTimeOfDay(val hour: Int, val minute: Int) {
    fun toDisplayString(): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)
}

@Serializable
data class AutomationTask(
    val id: String = Uuid.random().toString(),
    val name: String,
    val enabled: Boolean = true,
    val assistantId: String,
    val prompt: String,
    val scheduleType: AutomationScheduleType = AutomationScheduleType.WEEKLY,
    val daysOfWeek: Set<Int> = setOf(1, 2, 3, 4, 5),
    val times: List<AutomationTimeOfDay> = listOf(AutomationTimeOfDay(18, 5)),
    val oneShotEpochMillis: Long? = null,
    val scheduleActivatedAtMillis: Long = 0L,
    val conversationMode: AutomationConversationMode = AutomationConversationMode.REUSE_CONVERSATION,
    val fixedConversationId: String? = null,
    val approvalMode: ToolApprovalMode = ToolApprovalMode.FULL,
    val unlockBeforeRun: Boolean = true,
    val relockAfterRun: Boolean = true,
    val timeoutSeconds: Int = 180,
    val lastRunAt: Long? = null,
    val lastStatus: AutomationRunStatus = AutomationRunStatus.NEVER,
    val lastSummary: String? = null,
    val lastConversationId: String? = null,
    val modelIdOverride: String? = null,
    val reasoningLevelOverride: ReasoningLevel? = null,
    val cnHolidayMode: AutomationHolidayMode = AutomationHolidayMode.NONE,
    val randomOffsetMinutes: Int = 0,
    val retryOnFailure: Boolean = false,
    val guardWhenScreenActive: Boolean = false,
    val skipNextTriggerAtMillis: Long? = null,
    val recentRuns: List<AutomationRunRecord> = emptyList(),
    internal val lastRunAssistantId: String? = null,
    val configRevision: Long = 0L,
    val lastConsumedTriggerAtMillis: Long? = null,
)
