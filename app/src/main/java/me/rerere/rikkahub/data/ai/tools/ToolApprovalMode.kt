package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.local.PHONE_USE_TOOL_NAME
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.enhancement.context.READ_HISTORY_MESSAGE_TOOL_NAME
import me.rerere.rikkahub.enhancement.settingsagent.MAX_EXTENSION_EDITS
import me.rerere.rikkahub.enhancement.settingsagent.PathSegment
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.enhancement.settingsagent.agentMatchOffset
import me.rerere.rikkahub.enhancement.settingsagent.isEditableText
import me.rerere.rikkahub.enhancement.settingsagent.isSettingsPatchTextPath
import me.rerere.rikkahub.enhancement.settingsagent.parseSettingsPath
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

@Serializable
enum class ToolApprovalMode {
    ASK,
    ACCEPT_EDITS,
    AUTO,
    FULL,
}

class ToolApprovalModeStore internal constructor(
    private val readMode: (String) -> String?,
    private val clearModes: () -> Unit,
    private val writeMode: (String, String) -> Unit,
) {
    private val states = mutableMapOf<Uuid, MutableStateFlow<ToolApprovalMode>>()

    fun modeFlow(assistantId: Uuid): StateFlow<ToolApprovalMode> = synchronized(states) {
        stateFor(assistantId).asStateFlow()
    }

    fun setMode(assistantId: Uuid, mode: ToolApprovalMode) {
        synchronized(states) {
            val state = stateFor(assistantId)
            writeMode(assistantId.toString(), mode.name)
            state.value = mode
        }
    }

    internal fun resetForSettingsRestore() = synchronized(states) {
        clearModes()
        states.values.forEach { it.value = ToolApprovalMode.ASK }
    }

    private fun stateFor(assistantId: Uuid): MutableStateFlow<ToolApprovalMode> = states.getOrPut(assistantId) {
        val stored = readMode(assistantId.toString())
        MutableStateFlow(ToolApprovalMode.entries.firstOrNull { it.name == stored } ?: ToolApprovalMode.ASK)
    }

    companion object {
        private val stores = ConcurrentHashMap<Context, ToolApprovalModeStore>()

        fun forContext(context: Context): ToolApprovalModeStore = stores.computeIfAbsent(context.applicationContext) {
            val preferences = it.getSharedPreferences("tool_approval_modes", Context.MODE_PRIVATE)
            ToolApprovalModeStore(
                readMode = { key -> preferences.getString(key, null) },
                clearModes = { check(preferences.edit().clear().commit()) { "Failed to reset tool approvals" } },
                writeMode = { key, value -> preferences.edit().putString(key, value).apply() },
            )
        }
    }
}

private val readTools = setOf(
    MemoryToolNames.READ, MemoryToolNames.LIST, READ_HISTORY_MESSAGE_TOOL_NAME, CONVERSATION_READ_TOOL_NAME,
    "recent_chats", "conversation_search", "search_web", "scrape_web",
    READ_DOCUMENT_TOOL, "workspace_read_file", WORKSPACE_PRESENT_FILE_TOOL_NAME, "workspace_shell_output",
    "get_time_info", "get_screen_time", "calendar_query", "chart_display",
    SettingsAgentToolNames.SETTINGS_OVERVIEW, SettingsAgentToolNames.SETTINGS_SCHEMA, SettingsAgentToolNames.SETTINGS_GET,
    SettingsAgentToolNames.LOREBOOK_SEARCH, SettingsAgentToolNames.EXTENSION_GET, SettingsAgentToolNames.SKILL_GET,
    SettingsAgentToolNames.AUTOMATION_LIST,
)

private fun Tool.automaticExecutor(mode: () -> ToolApprovalMode): (suspend (JsonElement) -> List<UIMessagePart>)? {
    val strict = executeAuto ?: return null
    return { input -> if (mode() == ToolApprovalMode.FULL) execute(input) else strict(input) }
}

internal fun Tool.withApprovalMode(
    mode: () -> ToolApprovalMode,
    canAutoEditWorkspace: (input: JsonObject, creating: Boolean) -> Boolean = { _, _ -> false },
): Tool = copy(executeAuto = automaticExecutor(mode), canReview = { input ->
    // 只审核由档位额外拦下的已知操作。工具自身的审批、扩展授权和未知工具不能由模型代签。
    mode() == ToolApprovalMode.AUTO && !requiresUserInput && approvalRevision == null &&
        input is JsonObject && isReviewableAction(name, input) && !needsApproval(input)
}, needsApproval = { input ->
    val currentMode = mode()
    val args = input as? JsonObject
    when {
        name == ASK_USER_TOOL_NAME -> true
        currentMode == ToolApprovalMode.FULL -> false
        args == null -> true
        name in readTools || isReadAction(name, args) -> needsApproval(input)
        currentMode == ToolApprovalMode.ASK -> true
        else -> when (name) {
            SettingsAgentToolNames.SETTINGS_EDIT -> !args.isOrdinarySettingsTextEdit()
            "workspace_write_file", "workspace_edit_file" -> {
                val creating = name == "workspace_write_file"
                needsApproval(input) || !args.isOrdinaryWorkspaceEdit(creating) || !canAutoEditWorkspace(args, creating)
            }
            MemoryToolNames.WRITE, MemoryToolNames.STR_REPLACE, MemoryToolNames.APPEND ->
                needsApproval(input) || !args.isOrdinaryMemoryEdit(name)
            SettingsAgentToolNames.SETTINGS_PATCH ->
                currentMode != ToolApprovalMode.AUTO || !args.isDisplaySettingsPatch()
            SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY ->
                currentMode != ToolApprovalMode.AUTO || !args.isLorebookEnabledToggle()
            else -> true
        }
    }
})

private fun isReviewableAction(name: String, args: JsonObject): Boolean = when (name) {
    "text_to_speech" -> args.keys == setOf("text") && args.hasOrdinaryText("text")
    "clipboard_tool" -> args.keys == setOf("action", "text") && args.stringArg("action") == "write" &&
        args.hasOrdinaryText("text")
    // 不接受拼接、重定向、脚本、后台执行或自定义目录。仍须通过工作区自己的审批策略。
    WORKSPACE_SHELL_TOOL_NAME -> args.keys.all { it in setOf("workspace", "command", "description") } &&
        args.stringArg("command") in setOf("pwd", "ls", "ls -l", "ls -a", "ls -la", "whoami", "uname", "uname -a") &&
        ("workspace" !in args || args.hasOrdinaryText("workspace")) &&
        ("description" !in args || args.hasOrdinaryText("description"))
    else -> false
}

private fun isReadAction(name: String, args: JsonObject): Boolean = when (name) {
    "use_skill" -> args.keys.all { it == "name" || it == "path" } && args.stringArg("name") != null
    "clipboard_tool" -> args.keys == setOf("action") && args.stringArg("action") == "read"
    PHONE_USE_TOOL_NAME -> when (args.stringArg("action")) {
        "observe", "list_apps" -> args.keys == setOf("action")
        "wait" -> args.keys.all { it == "action" || it == "seconds" } &&
            ("seconds" !in args || (args["seconds"] as? JsonPrimitive)?.doubleOrNull?.isFinite() == true)
        else -> false
    }
    else -> false
}

private fun JsonObject.isOrdinarySettingsTextEdit(): Boolean {
    if (!keys.all { it in setOf("path", "revision", "edits", "reason") }) return false
    val path = stringArg("path") ?: return false
    if (!isSettingsPatchTextPath(path)) return false
    if (parseSettingsPath(path).filterIsInstance<PathSegment.Key>().any {
            it.name.toIntOrNull() != null || it.name in setOf("regexes", "messageTemplate")
        }
    ) return false
    if (stringArg("revision").isNullOrBlank() || !hasOrdinaryReason()) return false
    val edits = this["edits"] as? JsonArray ?: return false
    return edits.size in 1..MAX_EXTENSION_EDITS && edits.all { edit ->
        edit is JsonObject && edit.keys.all { it == "oldText" || it == "newText" || it == "matchOffset" } &&
            edit.hasOrdinaryText("oldText") && edit.hasOrdinaryText("newText") &&
            ("matchOffset" !in edit || edit["matchOffset"].agentMatchOffset() != null)
    }
}

private fun JsonObject.isOrdinaryWorkspaceEdit(creating: Boolean): Boolean =
    if (creating) {
        keys.all { it in setOf("workspace", "path", "text", "overwrite") } &&
            hasOrdinaryText("text") && booleanArg("overwrite") == false
    } else {
        keys.all { it in setOf("workspace", "path", "old_text", "new_text", "replace_all") } &&
            hasOrdinaryText("old_text") && hasOrdinaryText("new_text") &&
            ("replace_all" !in this || booleanArg("replace_all") == false)
    }

private fun JsonObject.isOrdinaryMemoryEdit(name: String): Boolean {
    if (stringArg("path")?.let(MemoryFile::normalizePath) == null) return false
    val version = stringArg("if_version")?.takeIf(String::isNotBlank) ?: return false
    return when (name) {
        MemoryToolNames.STR_REPLACE ->
            keys == setOf("path", "if_version", "old_str", "new_str") &&
                version != MemoryRepository.NEW_FILE_VERSION && hasOrdinaryText("old_str") && hasOrdinaryText("new_str")
        MemoryToolNames.APPEND ->
            keys == setOf("path", "if_version", "content") &&
                version != MemoryRepository.NEW_FILE_VERSION && hasOrdinaryText("content")
        MemoryToolNames.WRITE ->
            keys == setOf("path", "if_version", "content") &&
                version == MemoryRepository.NEW_FILE_VERSION && hasOrdinaryText("content")
        else -> false
    }
}

// Only presentation preferences, with no tool grants, external resources or executable content.
private val displayToggles = setOf(
    "showUserAvatar", "showAssistantBubble", "splitAssistantBubbleByParagraph", "showModelIcon", "showModelName",
    "showDateTimeInMessage", "showTokenUsage", "showThinkingContent", "autoCloseThinking", "showMessageJumper",
    "messageJumperOnLeft", "codeBlockAutoWrap", "codeBlockAutoCollapse", "showLineNumbers",
    "enableLatexRendering", "enableQuoteHighlight",
).mapTo(mutableSetOf()) { "/displaySetting/$it" }

private fun JsonObject.isDisplaySettingsPatch(): Boolean {
    if (!keys.all { it == "operations" || it == "reason" } || !hasOrdinaryReason()) return false
    val operations = this["operations"] as? JsonArray ?: return false
    return operations.size in 1..100 && operations.all { op ->
        op is JsonObject && op.keys == setOf("op", "path", "value") && op.stringArg("op") == "replace" &&
            op.stringArg("path") in displayToggles && op.booleanArg("value") != null
    }
}

private fun JsonObject.isLorebookEnabledToggle(): Boolean {
    if (!keys.all { it in setOf("lorebook_id", "entry_ids", "enabled", "reason") } || !hasOrdinaryReason()) return false
    val lorebook = stringArg("lorebook_id") ?: return false
    if (Uuid.parseOrNull(lorebook) == null || booleanArg("enabled") == null) return false
    val ids = this["entry_ids"] as? JsonArray ?: return false
    return ids.isNotEmpty() && ids.all { it is JsonPrimitive && it.isString && Uuid.parseOrNull(it.content) != null }
}

private fun JsonObject.stringArg(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.booleanArg(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

private fun JsonObject.hasOrdinaryReason(): Boolean = "reason" !in this || hasOrdinaryText("reason")

private fun JsonObject.hasOrdinaryText(key: String): Boolean =
    stringArg(key)?.let { it.isNotBlank() && it.isEditableText() && findForbiddenMemoryContent(it) == null } == true
