package me.rerere.rikkahub.data.ai.tools

import android.content.Context
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.Log
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.mcp.mcpToolName
import me.rerere.rikkahub.data.ai.tools.local.LocalTools
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.files.DocumentReader
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.enhancement.context.READ_HISTORY_MESSAGE_TOOL_NAME
import me.rerere.rikkahub.enhancement.context.createReadHistoryMessageTool
import me.rerere.rikkahub.enhancement.context.mapExecutionOutput
import me.rerere.rikkahub.enhancement.context.wrapToolWithInlineTruncation
import me.rerere.rikkahub.enhancement.extensions.ExtensionToolProvider
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceType
import org.koin.java.KoinJavaComponent.getKoin
import java.io.File
import kotlin.uuid.Uuid

private const val TAG = "ChatToolFactory"
internal const val MAX_TOOL_OUTPUT_CHARS = 32 * 1024
private const val TOOL_OUTPUT_PREVIEW_CHARS = 4 * 1024

// 搜索结果的体积由用户设置的结果数决定，且结果列表 UI 与引用跳转都依赖完整的 JSON 结构，不参与截断
private val TOOLS_WITHOUT_OUTPUT_TRUNCATION = SettingsAgentToolNames.ALL + MemoryToolNames.WRITES + setOf(
    "search_web",
    MemoryToolNames.READ,
    MemoryToolNames.LIST,
    READ_HISTORY_MESSAGE_TOOL_NAME,
    READ_DOCUMENT_TOOL,
    CONVERSATION_READ_TOOL_NAME,
    WORKSPACE_PRESENT_FILE_TOOL_NAME,
)

internal fun shouldUseExternalWebSearch(assistant: Assistant, model: Model): Boolean {
    return assistant.enableWebSearch && BuiltInTools.Search !in model.tools
}

class InvalidMcpServerNamesException(val names: List<String>) :
    IllegalStateException("Invalid MCP server names: ${names.joinToString(", ")}")

internal fun validateMcpToolNames(names: List<String>) {
    val seen = mutableSetOf<String>()
    for (name in names) {
        check(seen.add(name)) {
            "Duplicate MCP tool '${name.take(160)}'. Rename one MCP server or disable the duplicate tool, then retry."
        }
    }
}

/** Creates the complete tool set for one generation run, including approval resumption. */
class ChatToolFactory(
    private val context: Context,
    private val memoryRepository: MemoryRepository,
    private val conversationRepository: ConversationRepository,
    private val localTools: LocalTools,
    private val mcpManager: McpManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
    private val backgroundShellManager: BackgroundShellManager,
    private val documentReader: DocumentReader,
) {
    private val workspaceManager: WorkspaceManager by lazy { getKoin().get() }

    suspend fun createTools(
        settings: Settings,
        assistant: Assistant,
        model: Model,
        conversationId: Uuid,
        workspaces: List<BoundWorkspace>,
        eligibleMessageIds: () -> Set<Uuid>,
        documents: List<UIMessagePart.Document> = emptyList(),
        approvalModeOverride: ToolApprovalMode? = null,
    ): List<Tool> {
        val local = workspaces.find { it.entity.capabilities().rootfs }
        val tools = buildList {
            if (assistant.enableMemory) {
                addAll(buildMemoryTools(memoryRepository, assistant.memoryId))
            }
            if (shouldUseExternalWebSearch(assistant, model)) {
                addAll(createSearchTools(settings))
            }
            addAll(
                localTools.getTools(
                    assistant.localTools,
                    currentAssistantId = assistant.id,
                    conversationId = conversationId,
                    approvalModeOverride = approvalModeOverride,
                )
            )
            if (assistant.enableRecentChatsReference) {
                addAll(createConversationTools(conversationRepository, assistant.id))
            }
            // 不支持工具时由输入转换器生成有长度上限的附件正文
            if (ModelAbility.TOOL in model.abilities) {
                addAll(createDocumentTools(documents) { documentReader.read(it) })
            }
            addAll(createWorkspaceTools(workspaces, workspaceRepository, conversationId, backgroundShellManager))
            addAll(
                createSkillTools(
                    enabledSkills = assistant.enabledSkills,
                    allSkills = if (assistant.enabledSkills.isEmpty()) emptyList() else skillManager.listSkills(),
                    hasLocalRootfs = local != null,
                    mcpSkills = mcpManager.getAvailableSkills(assistant),
                    readMcpSkill = mcpManager::readSkill,
                )
            )
            if (assistant.enabledSkills.isNotEmpty() && (local == null || "skill-creator" in assistant.enabledSkills)) {
                add(createSaveSkillTool(skillManager))
            }

            val mcpTools = mcpManager.getAllAvailableTools(assistant)
            val invalidNames = mcpTools
                .map { it.second }
                .distinct()
                .filter { name -> name.isEmpty() || !name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' } }
            if (invalidNames.isNotEmpty()) {
                throw InvalidMcpServerNamesException(invalidNames)
            }
            val mcpNames = mcpTools.map { (_, serverName, tool) -> mcpToolName(serverName, tool.name) }
            validateMcpToolNames(mcpNames)
            mcpTools.forEachIndexed { index, (serverId, _, tool) ->
                add(
                    Tool(
                        name = mcpNames[index],
                        description = tool.description ?: "",
                        parameters = { tool.inputSchema },
                        needsApproval = { tool.needsApproval },
                        execute = { mcpManager.callTool(serverId, tool.name, it.jsonObject) },
                    )
                )
            }
            addAll(ExtensionToolProvider.createTools(context, assistant, conversationId.toString()))
        }
        // 本地 shell 可以按需读取完整输出；其他情况可以在消息中截断过长输出。
        // 文件放在本机, 只有本地 Rootfs 挂载了 /tool_outputs, 远程工作区同样读不到
        val boundedTools = when {
            local != null -> {
                val location = if (workspaces.size > 1) " in workspace \"${local.label}\"" else ""
                tools.map { withOutputTruncation(it, location) }
            }

            settings.enhancementSetting.enableToolResultTruncation ->
                tools.map { wrapToolWithInlineTruncation(it, TOOLS_WITHOUT_OUTPUT_TRUNCATION) }
            else -> tools
        }
        val chatTools = if (settings.enhancementSetting.enableTransientContextPruning &&
            ModelAbility.TOOL in model.abilities) {
            boundedTools + createReadHistoryMessageTool(
                conversationRepository,
                conversationId,
                Modality.IMAGE in model.inputModalities,
                context.filesDir,
                eligibleMessageIds,
                documentReader,
            )
        } else {
            boundedTools
        }
        val approvalMode by lazy { ToolApprovalModeStore.forContext(context).modeFlow(assistant.id) }
        val canEditLocalFile: (JsonObject, Boolean) -> Boolean = { input, creating ->
            local != null && canAutoEditWorkspace(local, input, creating) { root -> workspaceManager.filesDir(root) }
        }
        return chatTools.map { tool ->
            tool.withApprovalMode(
                mode = { approvalModeOverride ?: approvalMode.value },
                canAutoEditWorkspace = canEditLocalFile
            )
        }
    }

    private fun withOutputTruncation(tool: Tool, location: String): Tool {
        if (tool.name in TOOLS_WITHOUT_OUTPUT_TRUNCATION) return tool
        return tool.mapExecutionOutput { truncateOutput(it, location) }
    }

    private fun truncateOutput(output: List<UIMessagePart>, location: String): List<UIMessagePart> {
        val textParts = output.filterIsInstance<UIMessagePart.Text>()
        val totalChars = textParts.sumOf { it.text.length }
        if (totalChars <= MAX_TOOL_OUTPUT_CHARS) return output

        val fileName = "${Uuid.random()}.txt"
        Log.i(TAG, "truncateOutput: saving $totalChars chars to $fileName")
        val fullText = textParts.joinToString("\n") { it.text }
        val outputDir = File(context.filesDir, FileFolders.TOOL_OUTPUTS).apply { mkdirs() }
        File(outputDir, fileName).writeText(fullText)

        return listOf(
            UIMessagePart.Text(
                buildString {
                    appendLine("[Tool output truncated: $totalChars characters total]")
                    appendLine("Full output saved to: /tool_outputs/$fileName$location")
                    appendLine("Use shell to read: `cat /tool_outputs/$fileName`")
                    appendLine("Use shell to search: `grep \"pattern\" /tool_outputs/$fileName`")
                    appendLine()
                    append(fullText.take(TOOL_OUTPUT_PREVIEW_CHARS))
                }
            )
        ) + output.filter { it !is UIMessagePart.Text }
    }
}

private val autoEditableWorkspaceExtensions = setOf("md", "txt", "csv", "tsv", "rst", "adoc")

private val sensitiveWorkspacePathTokens = listOf(
    "/.ssh/",
    "/.env",
    ".git/config",
    "id_rsa",
    "id_ed25519",
    "/etc/",
    ".bashrc",
    ".zshrc",
    ".profile",
    "credentials",
    "secrets",
)

internal fun isSensitiveOrExternalWorkspacePath(path: String): Boolean {
    val normalized = path.trim().replace('\\', '/')
    if (normalized.isEmpty()) return false
    if (normalized.startsWith("/") || normalized.startsWith("~")) return true
    val segments = normalized.split('/')
    if (segments.any { it == ".." }) return true
    val lower = "/$normalized".lowercase()
    return sensitiveWorkspacePathTokens.any { token ->
        token in lower
    } || segments.lastOrNull()?.lowercase()?.let { file ->
        file == ".env" || file.startsWith(".env.")
    } == true
}

internal fun workspaceAutoEditRelativePath(workspace: BoundWorkspace, input: JsonObject): String? {
    if (workspace.entity.type != WorkspaceType.LOCAL.name) return null
    fun string(key: String) = (input[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    if (string("workspace") != workspace.label) return null
    val path = string("path") ?: return null
    val layout = workspace.layout
    val prefix = "${layout.workspaceDir}/"
    if (!path.startsWith(prefix) || !layout.isWritable(path)) return null
    val relative = path.removePrefix(prefix)
    if (isSensitiveOrExternalWorkspacePath(relative)) return null
    if (relative.split('/').any { part ->
            part.isBlank() || part != part.trim() || part.startsWith('.') ||
                part.any { it == '\\' || it.isISOControl() }
        }
    ) {
        return null
    }
    if (relative.substringAfterLast('/').substringAfterLast('.', "").lowercase() !in autoEditableWorkspaceExtensions) {
        return null
    }
    // A writable bind mount still points outside the app-private workspace files area.
    val roots = layout.writableRoots + layout.approvalRoots
    if (roots.count { it == layout.workspaceDir } != 1 ||
        roots.any { it.startsWith(prefix) && (path == it || path.startsWith("$it/")) }
    ) {
        return null
    }
    return relative
}

internal fun canAutoEditWorkspace(
    workspace: BoundWorkspace,
    input: JsonObject,
    creating: Boolean,
    filesDir: (String) -> File,
): Boolean {
    val relative = workspaceAutoEditRelativePath(workspace, input) ?: return false
    return runCatching {
        val root = filesDir(workspace.entity.root)
        val parent = root.parentFile ?: return false
        if (!OsConstants.S_ISDIR(Os.lstat(parent.path).st_mode) ||
            !OsConstants.S_ISDIR(Os.lstat(root.path).st_mode)
        ) {
            return false
        }
        // The rootfs writer follows links, so the lexical workspace path alone is insufficient.
        val parts = relative.split('/')
        var file = root
        parts.forEachIndexed { index, part ->
            file = file.resolve(part)
            val stat = try {
                Os.lstat(file.path)
            } catch (e: ErrnoException) {
                return creating && e.errno == OsConstants.ENOENT
            }
            if (index == parts.lastIndex) {
                return !creating && OsConstants.S_ISREG(stat.st_mode) && stat.st_nlink == 1L
            }
            if (!OsConstants.S_ISDIR(stat.st_mode)) return false
        }
        false
    }.getOrDefault(false)
}
