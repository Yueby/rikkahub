package me.rerere.rikkahub.data.ai.tools.local

import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.ai.tools.ToolApprovalModeStore
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.enhancement.automation.AutomationScheduler
import me.rerere.rikkahub.enhancement.automation.AutomationStore
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.settingsagent.AssistantCleanupResult
import me.rerere.rikkahub.enhancement.settingsagent.AssistantDeletionCleaner
import me.rerere.rikkahub.enhancement.settingsagent.AutomationEnvironmentSnapshot
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentPolicyStore
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentTools
import me.rerere.rikkahub.enhancement.settingsagent.SettingsSnapshotStore
import me.rerere.rikkahub.enhancement.settingsagent.StoreAutomationAgentAdapter
import me.rerere.rikkahub.enhancement.settingsagent.createAssistantDeleteTool
import me.rerere.rikkahub.enhancement.settingsagent.createExtensionBindTool
import me.rerere.rikkahub.phoneuse.DevicePinStore
import me.rerere.rikkahub.phoneuse.PhoneUseManager
import me.rerere.rikkahub.phoneuse.isFloatingChatWindowOn
import me.rerere.rikkahub.phoneuse.isPhoneUseCheckedInSystem
import me.rerere.rikkahub.service.ChatService
import me.rerere.tts.provider.TTSManager
import kotlin.uuid.Uuid

private const val TAG = "LocalTools"

internal fun SettingsAgentPolicyStore.forTurn(
    mode: StateFlow<ToolApprovalMode>?,
    approvalModeOverride: ToolApprovalMode?,
) = forAssistant { (approvalModeOverride ?: mode?.value) == ToolApprovalMode.FULL }

class LocalTools(
    private val context: Context,
    private val eventBus: AppEventBus,
    private val ttsManager: TTSManager,
    private val settingsStore: SettingsStore,
    private val phoneUseManager: PhoneUseManager,
    private val filesManager: FilesManager,
    private val skillManager: SkillManager,
    private val memoryRepository: MemoryRepository,
    private val lazyChatService: Lazy<ChatService>,
    private val appScope: AppScope,
    automationStore: AutomationStore,
    automationScheduler: AutomationScheduler,
    devicePinStore: DevicePinStore,
) {
    val javascriptTool by lazy { buildJavascriptTool() }

    val timeTool by lazy { buildTimeInfoTool() }

    val clipboardTool by lazy { buildClipboardTool(context) }

    val ttsTool by lazy { buildTextToSpeechTool(eventBus, ttsManager, settingsStore) }

    val askUserTool by lazy { buildAskUserTool() }

    val screenTimeTool by lazy { buildScreenTimeTool(context, eventBus) }

    val calendarQueryTool by lazy { buildCalendarQueryTool(context) }

    val calendarCreateTool by lazy { buildCalendarCreateTool(context) }

    val chartDisplayTool by lazy { buildChartDisplayTool() }

    private val settingsAgentMutationLock = Mutex()

    private val automation = StoreAutomationAgentAdapter(automationStore, automationScheduler::rescheduleAll) {
        AutomationEnvironmentSnapshot(
            phoneUseSupported = PhoneUseManager.isSupported,
            shizukuStatus = phoneUseManager.shizukuStatus.value.name,
            phoneUseBackend = phoneUseManager.backend.value.name,
            hasDevicePin = devicePinStore.hasPin(),
            canScheduleExactAlarms = automationScheduler.canScheduleExactAlarms(),
            ignoringBatteryOptimizations = automationScheduler.isIgnoringBatteryOptimizations(),
            floatingWindowReady = isFloatingChatWindowOn(context, settingsStore.settingsFlow.value),
        )
    }

    private val settingsSnapshotStore by lazy { SettingsSnapshotStore.forContext(context) }

    private val assistantDeletionCleaner = AssistantDeletionCleaner { deleted, remaining ->
        // Run cleanup in appScope so a cancelled generation still finishes removing orphan files/memories/chats.
        appScope.async(Dispatchers.IO) {
            automationStore.disableTasksOfAssistant(deleted.id.toString())
            automationScheduler.rescheduleAll()
            cleanupAssistantFiles(deleted, remaining)
            val deletedMemories = runCatching {
                val count = memoryRepository.getFiles(deleted.id.toString()).size
                memoryRepository.deleteFilesOfAssistant(deleted.id.toString())
                count
            }.onFailure {
                Log.w(TAG, "Failed to delete memories for assistant ${deleted.id}", it)
            }.getOrDefault(0)
            val deletedConversations = runCatching {
                lazyChatService.value.deleteConversationsOfAssistant(deleted.id)
            }.onFailure {
                Log.w(TAG, "Failed to delete conversations for assistant ${deleted.id}", it)
            }.getOrDefault(0)
            AssistantCleanupResult(
                deletedConversations = deletedConversations,
                deletedMemories = deletedMemories,
            )
        }.await()
    }

    private suspend fun cleanupAssistantFiles(deleted: Assistant, remaining: List<Assistant>) {
        val retainedUrls = buildSet {
            remaining.forEach { other ->
                (other.avatar as? Avatar.Image)?.let { add(it.url) }
                other.background?.let { add(it) }
            }
        }
        val uris = buildList {
            (deleted.avatar as? Avatar.Image)?.url?.takeIf { it !in retainedUrls }?.let { add(it.toUri()) }
            deleted.background?.takeIf { it !in retainedUrls }?.let { add(it.toUri()) }
        }
        if (uris.isNotEmpty()) {
            runCatching { filesManager.deleteChatFiles(uris) }
                .onFailure {
                    if (it is CancellationException) throw it
                    Log.w(TAG, "Failed to delete files for assistant ${deleted.id}", it)
                }
        }
    }

    private fun appSettingsBaseTools(policy: SettingsAgentPolicyStore, currentAssistantId: Uuid?, automationTurn: Boolean) =
        SettingsAgentTools.createTools(
            settingsStore = settingsStore,
            extensions = ExtensionRepository.forContext(context),
            skills = skillManager,
            policy = policy,
            snapshots = settingsSnapshotStore,
            mutationLock = settingsAgentMutationLock,
            includeAssistantDelete = false,
            currentAssistantId = currentAssistantId,
            automation = automation,
            // An approval continuation retains the task mode but is outside the original phone-use scope.
            isAutomationRun = { automationTurn || phoneUseManager.isCurrentAutomationRun() },
        )

    private fun createPhoneUseTool() =
        buildPhoneUseTool(
            ownPackageName = context.packageName,
            manager = phoneUseManager,
            isFloatingWindowOn = { isFloatingChatWindowOn(context, settingsStore.settingsFlow.value) },
            isCheckedInSystem = { isPhoneUseCheckedInSystem(context) },
            saveScreenshot = { bytes ->
                filesManager.createChatFilesByByteArrays(
                    byteArrays = listOf(bytes),
                    displayName = "screenshot.jpg",
                    mimeType = "image/jpeg",
                ).first().toString()
            },
        )

    fun getTools(
        options: List<LocalToolOption>,
        currentAssistantId: Uuid? = null,
        conversationId: Uuid? = null,
        approvalModeOverride: ToolApprovalMode? = null,
    ): List<Tool> {
        val tools = mutableListOf<Tool>()
        if (options.contains(LocalToolOption.JavascriptEngine)) {
            tools.add(javascriptTool)
        }
        if (options.contains(LocalToolOption.TimeInfo)) {
            tools.add(timeTool)
        }
        if (options.contains(LocalToolOption.Clipboard)) {
            tools.add(clipboardTool)
        }
        if (options.contains(LocalToolOption.Tts)) {
            tools.add(ttsTool)
        }
        if (options.contains(LocalToolOption.AskUser)) {
            tools.add(askUserTool)
        }
        if (options.contains(LocalToolOption.ScreenTime)) {
            tools.add(screenTimeTool)
        }
        if (options.contains(LocalToolOption.Calendar)) {
            tools.add(calendarQueryTool)
            tools.add(calendarCreateTool)
        }
        if (options.contains(LocalToolOption.ChartDisplay)) {
            tools.add(chartDisplayTool)
        }
        if (options.contains(LocalToolOption.AppSettings)) {
            val mode = currentAssistantId?.let { ToolApprovalModeStore.forContext(context).modeFlow(it) }
            val policy = SettingsAgentPolicyStore.forContext(context).forTurn(mode, approvalModeOverride)
            tools.addAll(appSettingsBaseTools(policy, currentAssistantId, automationTurn = approvalModeOverride != null))
            if (conversationId != null && currentAssistantId != null) {
                addConversationExtensionTool(tools, conversationId, currentAssistantId, policy)
            }
            tools.add(
                createAssistantDeleteTool(
                    settingsStore = settingsStore,
                    snapshots = settingsSnapshotStore,
                    currentAssistantId = currentAssistantId,
                    assistantCleaner = assistantDeletionCleaner,
                    mutationLock = settingsAgentMutationLock,
                ),
            )
        }
        // 不支持的渠道和系统版本上，之前在别处开过（比如导入的备份）也不提供
        if (options.contains(LocalToolOption.PhoneUse) && PhoneUseManager.isSupported) {
            tools.add(createPhoneUseTool())
        }
        return tools
    }

    private fun addConversationExtensionTool(
        tools: MutableList<Tool>,
        conversationId: Uuid,
        assistantId: Uuid,
        policy: SettingsAgentPolicyStore,
    ) {
        tools.add(
            createExtensionBindTool(
                ExtensionRepository.forContext(context),
                policy,
                settingsAgentMutationLock,
            ) { id, bound ->
                lazyChatService.value.setConversationExtension(conversationId, assistantId, id, bound)
            }
        )
    }
}
