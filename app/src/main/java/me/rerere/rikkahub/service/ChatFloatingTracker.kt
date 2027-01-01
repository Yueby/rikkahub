package me.rerere.rikkahub.service

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_TOOL_NAME
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.isAwaitingToolApproval
import me.rerere.rikkahub.enhancement.automation.ActiveAutomationRun
import me.rerere.rikkahub.enhancement.automation.AutomationForegroundService
import kotlin.uuid.Uuid

/** 悬浮窗要显示的会话，[expanded] 为 true 时展开成面板 */
data class FloatingChatWindow(val conversationId: Uuid, val expanded: Boolean)

/**
 * 决定后台悬浮窗显示哪个会话、是否展开，不涉及窗口本身。
 *
 * 只在开关打开、应用在后台时工作：切到后台时正在生成的会话、当前可见且等审批的聊天，以及之后开始生成的会话成为目标；
 * 生成结束后继续显示，方便直接回复推进，用户关掉后等下一个开始生成的会话。
 * 用了 Phone Use 的一轮结束时自动展开成面板。
 * 回到前台时全部重置，切到后台时重新判断当前可见会话的审批状态。
 */
class ChatFloatingTracker(
    appScope: AppScope,
    lazyChatService: Lazy<ChatService>,
    settingsStore: SettingsStore,
    private val activeAutomationRun: StateFlow<ActiveAutomationRun?> = AutomationForegroundService.activeRun,
) {
    // 只在后台用到，进程启动时不急着创建 ChatService
    private val chatService by lazyChatService

    // 在 AppScope 主线程上订阅当前状态。闹钟冷启动时没有 Activity，也就不会收到 ON_STOP。
    private val isForeground = flow {
        ProcessLifecycleOwner.get().lifecycle.currentStateFlow.collect { emit(it.isAtLeast(Lifecycle.State.STARTED)) }
    }
    private val actions = MutableSharedFlow<Action>(extraBufferCapacity = 8)
    private var visibleConversation: (() -> Conversation?)? = null
    private var dismissedAutomation: ActiveAutomationRun? = null

    val window: StateFlow<FloatingChatWindow?> = combine(
        settingsStore.settingsFlow.map { it.displaySetting.enableFloatingChatWindow },
        isForeground,
    ) { enabled, foreground -> enabled && !foreground }
        .distinctUntilChanged()
        .flatMapLatest { active -> if (active) trackInBackground() else flowOf(null) }
        .stateIn(appScope, SharingStarted.Eagerly, null)

    init {
        // 持有目标会话的引用，悬浮窗显示期间会话不会因为没有页面打开而被回收；换会话或不再显示时释放
        appScope.launch {
            window.map { it?.conversationId }.distinctUntilChanged().collectLatest { id ->
                if (id == null) return@collectLatest
                chatService.addConversationReference(id)
                try {
                    awaitCancellation()
                } finally {
                    chatService.removeConversationReference(id)
                }
            }
        }
    }

    fun expand() {
        actions.tryEmit(Action.Expand)
    }

    fun collapse() {
        actions.tryEmit(Action.Collapse)
    }

    /** 由当前聊天页注册，用页面持有的会话状态判断切到后台时是否在等审批。 */
    internal fun registerVisibleConversation(readConversation: () -> Conversation?): () -> Unit {
        visibleConversation = readConversation
        return {
            if (visibleConversation === readConversation) visibleConversation = null
        }
    }

    /** 关掉悬浮窗，等下一个开始生成的会话 */
    fun dismiss() {
        // 切回前台再退到后台也不重开。下一次执行会创建新的实例，即使任务和固定会话相同。
        activeAutomationRun.value?.let { run ->
            if (run.showFloatingBubble && run.conversationId == window.value?.conversationId) {
                dismissedAutomation = run
            }
        }
        actions.tryEmit(Action.Dismiss)
    }

    // 每次切到后台从头开始，这时已经在生成的会话也算刚开始
    private fun trackInBackground(): Flow<FloatingChatWindow?> {
        val jobs = flow {
            var awaitingApproval = visibleConversation?.invoke()?.takeIf { it.isAwaitingToolApproval }?.id
            combine(chatService.getConversationJobs(), activeAutomationRun) { jobs, run ->
                val automationRuns = run?.let {
                    mapOf(it.conversationId to (it.showFloatingBubble && it !== dismissedAutomation))
                }.orEmpty()
                Action.JobsChanged(jobs.keys, awaitingApproval, automationRuns)
            }.collect {
                emit(it)
                awaitingApproval = null
            }
        }
        return merge(jobs, actions)
            .scan(TrackingState()) { state, action -> state.reduce(action, ::usedPhoneUse) }
            .map { it.window }
    }

    // 生成结束时本轮的回复还留着，下一轮开始才清掉
    private fun usedPhoneUse(conversationId: Uuid): Boolean {
        val replyId = chatService.getReplyMessageIdFlow(conversationId).value ?: return false
        return chatService.getConversationFlow(conversationId).value.messageNodes.any { node ->
            node.messages.any { message ->
                message.id == replyId && message.getTools().any { it.toolName == PHONE_USE_TOOL_NAME }
            }
        }
    }

    internal sealed interface Action {
        data class JobsChanged(
            val running: Set<Uuid>,
            val awaitingApprovalOnEntry: Uuid? = null,
            val automationRuns: Map<Uuid, Boolean> = emptyMap(),
        ) : Action
        data object Expand : Action
        data object Collapse : Action
        data object Dismiss : Action
    }

    // 状态转移是纯函数，单测直接覆盖
    internal data class TrackingState(
        val running: Set<Uuid> = emptySet(),
        val target: Uuid? = null,
        val expanded: Boolean = false,
        val automationRuns: Map<Uuid, Boolean> = emptyMap(),
    ) {
        val window: FloatingChatWindow? get() = target?.let { FloatingChatWindow(it, expanded) }

        /**
         * [expandWhenFinished] 决定目标会话这一轮结束时要不要自动展开面板。
         * Phone Use 的轮次停下来（做完、出错、等审批或等回答）时用户正看着别的应用，结果或要处理的事直接展开给他看；
         * 普通聊天不展开，切出去做别的事时不被打断。
         */
        fun reduce(action: Action, expandWhenFinished: (Uuid) -> Boolean = { false }): TrackingState = when (action) {
            is Action.JobsChanged -> {
                // 只响应开始生成或首次转为交互的瞬间，手动关闭后同一轮不会重新弹出。
                val interactive = action.running.lastOrNull {
                    action.automationRuns[it] == true && (it !in running || automationRuns[it] != true)
                }
                val started = action.running.lastOrNull { it !in running && it !in action.automationRuns }
                val approval = action.awaitingApprovalOnEntry?.takeUnless { it in action.automationRuns }
                val nextTarget = interactive ?: approval ?: started ?: target
                val finished = target?.takeIf {
                    interactive == null && started == null && it in running && it !in action.running
                }
                copy(
                    running = action.running,
                    automationRuns = action.automationRuns,
                    target = nextTarget,
                    expanded = interactive == null && (expanded || (finished != null && expandWhenFinished(finished))),
                )
            }

            Action.Expand -> copy(expanded = target != null)
            Action.Collapse -> copy(expanded = false)
            Action.Dismiss -> copy(target = null, expanded = false)
        }
    }
}
