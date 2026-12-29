package me.rerere.rikkahub.ui.floating

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.rikkahub.data.ai.tools.BoundWorkspace
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.isSensitiveOrExternalWorkspacePath
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.workspaceAutoEditRelativePath
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.enhancement.settingsagent.PathSegment
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.enhancement.settingsagent.cardNetworkSettings
import me.rerere.rikkahub.enhancement.settingsagent.changesCredentialDestination
import me.rerere.rikkahub.enhancement.settingsagent.isSensitiveSettingsPath
import me.rerere.rikkahub.enhancement.settingsagent.parseAgentTextEdits
import me.rerere.rikkahub.enhancement.settingsagent.parseExtensionUpsert
import me.rerere.rikkahub.enhancement.settingsagent.parseSettingsPath
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextInJson
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.enhancement.settingsagent.redactToolArguments
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import kotlin.uuid.Uuid

internal const val FLOATING_MAX_PREVIEW_CHARS = 8_000

/**
 * 以消息 ID 与工具对象引用标识一次待批请求：
 * - 同一待批项在状态刷新时保持展开、二次确认和防连点状态不丢失；
 * - 不同调用（哪怕复用了 toolCallId 或入参相同）不会继承旧请求的展开或确认状态。
 */
internal class PendingRequestKey(
    val messageId: Uuid,
    val tool: UIMessagePart.Tool,
) {
    override fun equals(other: Any?): Boolean =
        other is PendingRequestKey && messageId == other.messageId && tool === other.tool

    override fun hashCode(): Int =
        31 * messageId.hashCode() + System.identityHashCode(tool)
}

internal fun PendingToolApproval.requestKey(): PendingRequestKey =
    PendingRequestKey(messageId = messageId, tool = tool)

internal sealed interface ParsedFloatingToolInput {
    data object Empty : ParsedFloatingToolInput
    data class ValidObject(val value: JsonObject) : ParsedFloatingToolInput
    data class ValidOther(val value: JsonElement) : ParsedFloatingToolInput
    data object Malformed : ParsedFloatingToolInput

    val asJsonElement: JsonElement
        get() = when (this) {
            Empty, Malformed -> JsonObject(emptyMap())
            is ValidObject -> value
            is ValidOther -> value
        }

    val asJsonObjectOrNull: JsonObject?
        get() = (this as? ValidObject)?.value
}

internal fun parseFloatingToolArguments(rawInput: String): ParsedFloatingToolInput {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return ParsedFloatingToolInput.Empty
    val parsed = runCatching { JsonInstant.parseToJsonElement(trimmed) }.getOrNull()
        ?: return ParsedFloatingToolInput.Malformed
    return when (parsed) {
        is JsonObject -> ParsedFloatingToolInput.ValidObject(parsed)
        else -> ParsedFloatingToolInput.ValidOther(parsed)
    }
}

internal data class BoundedRedactedText(
    val text: String,
    val truncated: Boolean,
    val totalChars: Int,
)

internal fun truncateFloatingPreviewText(
    text: String,
    maxChars: Int = FLOATING_MAX_PREVIEW_CHARS,
): BoundedRedactedText {
    if (text.length <= maxChars) {
        return BoundedRedactedText(text = text, truncated = false, totalChars = text.length)
    }
    var cut = maxChars.coerceAtLeast(1)
    if (cut < text.length && text[cut - 1].isHighSurrogate() && text[cut].isLowSurrogate()) {
        cut = (cut - 1).coerceAtLeast(1)
    }
    return BoundedRedactedText(
        text = text.substring(0, cut),
        truncated = true,
        totalChars = text.length,
    )
}

/** 悬浮窗统一使用“结构化脱敏 + 自由文本凭据脱敏”，避免任何敏感输入直接暴露在桌面浮层上。 */
internal fun redactFloatingToolArguments(
    toolName: String,
    arguments: JsonElement,
): JsonElement = redactFreeTextInJson(redactToolArguments(toolName, arguments))

internal fun formatFloatingRedactedJson(
    toolName: String,
    arguments: JsonElement,
    maxChars: Int = FLOATING_MAX_PREVIEW_CHARS,
): BoundedRedactedText {
    val safe = redactFloatingToolArguments(toolName, arguments)
    val pretty = JsonInstantPretty.encodeToString(safe)
    return truncateFloatingPreviewText(pretty, maxChars = maxChars)
}

internal enum class FloatingApprovalRiskLevel {
    NORMAL,
    ELEVATED,
    HIGH,
}

/** 悬浮窗异步读取本地仓库/快照后补充的运行时风险上下文，供评估函数纯函数化测试。 */
internal data class FloatingToolRuntimeContext(
    val verifiedWorkspaceInput: JsonObject? = null,
    val localExtensionIds: Set<String> = emptySet(),
    val extensionSimulationFailed: Boolean = false,
    val extensionHasNetworkPermission: Boolean = false,
    val extensionHasKvPermission: Boolean = false,
    val extensionHasElevatedGrants: Boolean = false,
    val extensionOverwritesExisting: Boolean = false,
    val extensionMultiFileBlocked: Boolean = false,
    val extensionMissingGrantDeclaration: Boolean = false,
    val extensionMissingOrStale: Boolean = false,
    val extensionHasDependencyMutation: Boolean = false,
    val extensionHasDestructiveOp: Boolean = false,
    val extensionDetailsTruncated: Boolean = false,
    val extensionBatchUnparsed: Boolean = false,
    val skillOverwritesExisting: Boolean = false,
    val skillOverridesBuiltin: Boolean = false,
    val snapshotMetaMissing: Boolean = false,
    val assistantTargetMissing: Boolean = false,
)

internal data class FloatingToolApprovalAssessment(
    val isAskUser: Boolean = false,
    val riskLevel: FloatingApprovalRiskLevel = FloatingApprovalRiskLevel.NORMAL,
    val requiresSecondConfirmation: Boolean = false,
    val confirmationTitle: String = "",
    val confirmationDetail: String = "",
    val riskReasons: List<String> = emptyList(),
    val previewIncompleteReason: String? = null,
    val hasRedactedInput: Boolean = false,
    val isMalformedInput: Boolean = false,
)

private val shellPrivilegeRegex = Regex(
    """\b(?:sudo|su|doas|chmod|chown|chgrp|setfacl|usermod|passwd|visudo)\b""",
    RegexOption.IGNORE_CASE,
)
private val shellDestructiveRegex = Regex(
    """\b(?:rm|rmdir|unlink|shred|mkfs(?:\.[a-z0-9]+)?|fdisk|parted|wipefs|dd|kill|killall|pkill|shutdown|reboot|poweroff)\b""",
    RegexOption.IGNORE_CASE,
)
private val shellDestructiveGitRegex = Regex(
    """\bgit\s+(?:reset\s+--hard|clean\b|push\s+(?:[^\n]*\s)?(?:-f\b|--force\b|--force-with-lease\b)|branch\s+-D\b|checkout\s+--\s)""",
    RegexOption.IGNORE_CASE,
)
private val shellPipeExecRegex = Regex(
    """(?:\bcurl\b|\bwget\b)[^|\n]*\|[^|\n]*\b(?:sh|bash|zsh|dash|ksh|python[23]?|perl|ruby|node)\b|\beval\b""",
    RegexOption.IGNORE_CASE,
)
private val shellSystemRedirectRegex = Regex(
    """>{1,2}\s*/(?:dev|etc|sys|proc|boot|usr|bin|sbin)/""",
    RegexOption.IGNORE_CASE,
)
private val shellSensitivePathRegex = Regex(
    """(?:/etc/shadow|/etc/passwd|~/\.ssh|\b\.ssh/|id_rsa|id_ed25519|(?:^|[\s/"'=])\.env(?:\.[a-z0-9_-]+)?(?=$|[\s/"']))""",
    RegexOption.IGNORE_CASE,
)

internal fun isDangerousShellCommand(command: String): String? {
    val trimmed = command.trim()
    if (trimmed.isEmpty()) return null
    return when {
        shellPrivilegeRegex.containsMatchIn(trimmed) -> "命令涉及权限变更或提权操作"
        shellPipeExecRegex.containsMatchIn(trimmed) -> "命令包含远程脚本执行或动态求值"
        shellSystemRedirectRegex.containsMatchIn(trimmed) -> "命令向系统路径或设备重定向写入"
        shellDestructiveRegex.containsMatchIn(trimmed) -> "命令包含删除、磁盘写入或终止进程操作"
        shellDestructiveGitRegex.containsMatchIn(trimmed) -> "命令包含不可逆的 Git 清理或强制推送操作"
        shellSensitivePathRegex.containsMatchIn(trimmed) -> "命令涉及系统敏感文件或凭据路径"
        else -> null
    }
}

internal fun verifiedFloatingWorkspaceInput(
    toolName: String,
    args: JsonObject,
    readyWorkspaces: List<BoundWorkspace>,
    isPrivateFile: (BoundWorkspace, JsonObject, Boolean) -> Boolean,
): JsonObject? {
    val workspace = readyWorkspaces.singleOrNull { it.label == args.str("workspace") } ?: return null
    workspaceAutoEditRelativePath(workspace, args) ?: return null
    val verified = isPrivateFile(workspace, args, false) ||
        (toolName == "workspace_write_file" && isPrivateFile(workspace, args, true))
    return args.takeIf { verified }
}

private val highRiskMcpKeywords = listOf(
    "delete", "remove", "drop", "destroy", "purge", "truncate", "wipe",
    "exec", "shell", "command", "run_script", "eval",
    "grant", "revoke", "perm", "auth", "role", "admin", "sudo", "policy",
    "transfer", "pay", "charge", "publish", "deploy", "reset", "kill",
)

internal fun isHighRiskMcpToolName(toolName: String): Boolean {
    val shortName = toolName.substringAfterLast("__").lowercase()
    return highRiskMcpKeywords.any { shortName.contains(it) }
}

private val settingsDestructiveCollections = setOf(
    "assistants",
    "lorebooks",
    "providers",
    "mcpServers",
    "webDavConfig",
    "s3Config",
    "uploadS3Config",
)
private val privilegedLocalToolTypes = setOf("app_settings", "phone_use")

internal fun assessFloatingToolApproval(
    tool: UIMessagePart.Tool,
    parsedInput: ParsedFloatingToolInput,
    settings: Settings = Settings(),
    runtimeContext: FloatingToolRuntimeContext = FloatingToolRuntimeContext(),
): FloatingToolApprovalAssessment {
    if (tool.toolName == ASK_USER_TOOL_NAME) {
        return FloatingToolApprovalAssessment(isAskUser = true)
    }

    if (parsedInput is ParsedFloatingToolInput.Malformed || parsedInput is ParsedFloatingToolInput.ValidOther) {
        return FloatingToolApprovalAssessment(
            riskLevel = FloatingApprovalRiskLevel.HIGH,
            requiresSecondConfirmation = true,
            confirmationTitle = "确认批准无法完整预览的操作？",
            confirmationDetail = "该工具请求参数格式异常，悬浮窗未展示原始文本，建议回应用核对后再决定。",
            riskReasons = listOf("参数格式异常，无法按结构化格式解析"),
            previewIncompleteReason = "参数无法安全解析，悬浮窗不展示原始文本，请回应用查看",
            isMalformedInput = true,
        )
    }

    val args = parsedInput.asJsonObjectOrNull ?: JsonObject(emptyMap())
    fun riskyWorkspacePath(): Boolean {
        val path = args.str("path") ?: return true
        return path.isBlank() ||
            (args != runtimeContext.verifiedWorkspaceInput && isSensitiveOrExternalWorkspacePath(path))
    }
    val redactedArgs = redactFloatingToolArguments(tool.toolName, args)
    val hasRedactedInput = redactedArgs != args

    val riskReasons = linkedSetOf<String>()
    var riskLevel = FloatingApprovalRiskLevel.NORMAL
    var requiresSecondConfirmation = false
    var isPermissionChange = false
    var isDangerousOp = false
    var previewIncompleteReason: String? = null

    fun escalate(level: FloatingApprovalRiskLevel) {
        if (level.ordinal > riskLevel.ordinal) riskLevel = level
    }

    fun markPermission(reason: String) {
        riskReasons += reason
        isPermissionChange = true
        requiresSecondConfirmation = true
        escalate(FloatingApprovalRiskLevel.HIGH)
    }

    fun noteLocalAccess(reason: String) {
        riskReasons += reason
        escalate(FloatingApprovalRiskLevel.ELEVATED)
    }

    fun markDangerous(reason: String) {
        riskReasons += reason
        isDangerousOp = true
        requiresSecondConfirmation = true
        escalate(FloatingApprovalRiskLevel.HIGH)
    }

    fun markIncomplete(reason: String, requireConfirm: Boolean = true) {
        if (previewIncompleteReason == null) previewIncompleteReason = reason
        if (requireConfirm) {
            requiresSecondConfirmation = true
            escalate(FloatingApprovalRiskLevel.ELEVATED)
        }
    }

    when (tool.toolName) {
        SettingsAgentToolNames.SETTINGS_PATCH -> {
            val ops = args["operations"] as? JsonArray
            if (ops == null || ops.isEmpty()) {
                markIncomplete("未解析到具体设置变更项，建议回应用核对")
            } else {
                var hasSensitivePath = false
                for (item in ops) {
                    val opObj = item.jsonObjectOrNull
                    val op = opObj?.str("op")?.lowercase()
                    val path = opObj?.str("path")
                    if (op == null || path == null) {
                        markIncomplete("包含格式不完整的设置操作，建议回应用核对")
                        continue
                    }
                    val value = opObj["value"]?.takeUnless { op == "remove" }
                    val trimmedPath = path.trim()
                    val segments = runCatching { parseSettingsPath(trimmedPath) }.getOrNull()
                    val rootKey = (segments?.firstOrNull() as? PathSegment.Key)?.name

                    if (trimmedPath.isEmpty() || trimmedPath == "/") {
                        markDangerous("将修改全局根设置，影响范围较广")
                    }
                    if (isSensitiveSettingsPath(trimmedPath) ||
                        modifiesNestedSensitiveGrant(segments, value)
                    ) {
                        hasSensitivePath = true
                        markPermission("将变更敏感配置、网络或权限边界设置")
                    }
                    if (changesCredentialDestination(trimmedPath, value)) {
                        markPermission("将修改含凭据服务的目标地址")
                    }
                    if (modifiesAssistantField(segments, value, "localTools")) {
                        if (containsPrivilegedLocalTool(value)) {
                            markPermission("将变更助手高权限工具（设置助手 / 手机操控）")
                        } else {
                            noteLocalAccess("将变更助手本地工具权限")
                        }
                    }
                    if (modifiesAssistantField(segments, value, "enabledExtensionIds")) {
                        val binding = (value as? JsonObject)?.get("enabledExtensionIds") ?: value
                        val ids = (binding as? JsonArray) ?: listOf(binding)
                        if (op == "remove" ||
                            ids.all { (it as? JsonPrimitive)?.content in runtimeContext.localExtensionIds }) {
                            noteLocalAccess("将变更助手启用的脚本扩展")
                        } else {
                            markPermission("将绑定联网或尚未核实权限的脚本扩展")
                        }
                    }
                    if (op == "remove" && rootKey in settingsDestructiveCollections && (segments?.size ?: 0) <= 2) {
                        markDangerous("将删除已有配置项")
                    }
                    if (op == "merge" && value !is JsonObject) {
                        markIncomplete("未解析到合并内容，建议回应用核对")
                    }
                }
                if (hasSensitivePath) {
                    markIncomplete("涉及敏感配置或凭据路径，悬浮窗已脱敏隐藏，建议回应用核对完整变更")
                } else if (JsonInstantPretty.encodeToString(redactedArgs).length > FLOATING_MAX_PREVIEW_CHARS) {
                    markIncomplete("变更内容较长，悬浮窗仅展示节选预览，建议回应用核对完整参数", requireConfirm = false)
                }
            }
        }

        SettingsAgentToolNames.SETTINGS_EDIT -> {
            val rawPath = args.str("path")
            if (rawPath != null && isSensitiveSettingsPath(rawPath)) {
                markPermission("目标属于敏感设置路径")
                markIncomplete("目标属于敏感设置路径，悬浮窗不展示具体内容，请回应用核对")
            } else {
                val parsedEdits = parseAgentTextEdits(
                    ToolUIContext(tool = tool, arguments = args, content = null, loading = false),
                )
                if (parsedEdits == null) {
                    markIncomplete("无法解析局部文本差异，请回应用核对")
                }
            }
        }

        SettingsAgentToolNames.SETTINGS_ROLLBACK -> {
            markDangerous("将使用历史快照覆盖当前全部设置（执行前会自动备份）")
            if (runtimeContext.snapshotMetaMissing) {
                markIncomplete("未在本地找到该快照摘要，无法核对还原目标，请回应用查看")
            } else {
                markIncomplete("快照还原会影响全局配置，悬浮窗无法逐项对比差异，建议回应用核对快照详情")
            }
        }

        SettingsAgentToolNames.ASSISTANT_DELETE -> {
            markDangerous("将永久删除该助手及其聊天记录与记忆文件（快照无法恢复）")
            if (runtimeContext.assistantTargetMissing) {
                markIncomplete("未能匹配到本地助手信息，请回应用核对后再决定")
            }
        }

        SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY -> {
            val contentLen = args.str("content")?.length ?: 0
            if (contentLen > FLOATING_MAX_PREVIEW_CHARS) {
                markIncomplete("条目正文较长，悬浮窗仅展示前段预览，建议回应用审阅全文", requireConfirm = false)
            }
        }

        SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> {
            val entryIds = args["entry_ids"] as? JsonArray
            if (entryIds.isNullOrEmpty()) {
                markIncomplete("未解析到目标世界书条目，请回应用核对")
            }
        }

        SettingsAgentToolNames.EXTENSION_BIND -> {
            if ((args["permissions"]?.jsonObjectOrNull?.get("allowedDomains") as? JsonArray).orEmpty().isNotEmpty()) {
                markPermission("该扩展拥有外部网络访问权限")
            }
        }

        SettingsAgentToolNames.EXTENSION_UPSERT -> {
            val parsed = runCatching { parseExtensionUpsert(args) }.getOrNull()
            if (parsed == null) {
                markDangerous("扩展写入参数无效或与 manifest 冲突")
                markIncomplete("扩展参数无效，请回应用查看详情")
            } else {
                val manifest = parsed.manifest
                val perms = manifest["permissions"]?.jsonObjectOrNull
                val domains = (perms?.get("allowedDomains") as? JsonArray).orEmpty()
                val kv = perms?.get("kv")?.jsonPrimitiveOrNull?.booleanOrNull == true
                val caps = (manifest["capabilities"] as? JsonArray).orEmpty()

                if (domains.isNotEmpty() || runtimeContext.extensionHasNetworkPermission) {
                    markPermission("扩展申请访问外部网络域名")
                }
                if (kv || runtimeContext.extensionHasKvPermission) {
                    noteLocalAccess("扩展可使用本地 KV 持久化存储")
                }
                if (caps.isNotEmpty() || runtimeContext.extensionHasElevatedGrants) {
                    noteLocalAccess("扩展具有脚本运行能力")
                }
                if (runtimeContext.extensionOverwritesExisting) {
                    markDangerous("将覆写已有扩展脚本代码")
                }
                if (runtimeContext.extensionMultiFileBlocked ||
                    runtimeContext.extensionMissingGrantDeclaration ||
                    runtimeContext.extensionMissingOrStale
                ) {
                    markDangerous(
                        if (runtimeContext.extensionMultiFileBlocked) {
                            "不能更改已安装扩展的类型。依赖或多文件项目结构请用 extension_files 修改。"
                        } else {
                            "扩展状态或权限声明预检异常，批准后可能失败"
                        }
                    )
                    markIncomplete("扩展预检未通过或存在冲突，建议回应用核对")
                }
                if ((parsed.source?.length ?: 0) > FLOATING_MAX_PREVIEW_CHARS) {
                    markIncomplete("脚本源码较长，悬浮窗仅展示前段脱敏预览，建议回应用审阅完整代码", requireConfirm = false)
                }
            }
        }

        SettingsAgentToolNames.EXTENSION_EDIT -> {
            val perms = args["permissions"]?.jsonObjectOrNull
            val domains = (perms?.get("allowedDomains") as? JsonArray).orEmpty()
            val kv = perms?.get("kv")?.jsonPrimitiveOrNull?.booleanOrNull == true
            val caps = (args["capabilities"] as? JsonArray).orEmpty()

            if (domains.isNotEmpty() || runtimeContext.extensionHasNetworkPermission) {
                markPermission("目标扩展拥有外部网络访问权限")
            }
            if (kv || runtimeContext.extensionHasKvPermission) {
                noteLocalAccess("目标扩展拥有本地 KV 存储权限")
            }
            if (caps.isNotEmpty() || runtimeContext.extensionHasElevatedGrants) {
                noteLocalAccess("将修改具有运行能力的扩展脚本")
            }
            if (runtimeContext.extensionSimulationFailed) {
                markDangerous("只读预检未通过，批准后可能执行失败")
                markIncomplete("扩展编辑预检未通过或版本已过期，建议回应用核对")
            }
            val parsedEdits = parseAgentTextEdits(
                ToolUIContext(tool = tool, arguments = args, content = null, loading = false),
            )
            if (parsedEdits == null) {
                markIncomplete("无法解析脚本编辑差异，请回应用查看")
            }
        }

        SettingsAgentToolNames.EXTENSION_FILES -> {
            val manifest = args["manifest"]?.jsonObjectOrNull
            val grantSource = manifest ?: args
            val perms = grantSource["permissions"]?.jsonObjectOrNull
            val domains = (perms?.get("allowedDomains") as? JsonArray).orEmpty()
            val kv = perms?.get("kv")?.jsonPrimitiveOrNull?.booleanOrNull == true
            val caps = (grantSource["capabilities"] as? JsonArray).orEmpty()
            val ops = (args["operations"] as? JsonArray).orEmpty().mapNotNull { it.jsonObjectOrNull }
            val hasDepOp = runtimeContext.extensionHasDependencyMutation || ops.any { op ->
                val kind = op.str("op")
                kind == "add_dependency" || kind == "update_dependency"
            }
            val hasDestructive = runtimeContext.extensionHasDestructiveOp || ops.any { op ->
                val kind = op.str("op")
                kind == "delete" || kind == "convert_to_esm" || kind == "set_entry"
            }

            if (domains.isNotEmpty() || runtimeContext.extensionHasNetworkPermission) {
                markPermission("扩展项目拥有或申请外部网络权限")
            }
            if (kv || runtimeContext.extensionHasKvPermission) {
                noteLocalAccess("扩展项目拥有或申请本地 KV 存储权限")
            }
            if (caps.isNotEmpty() || runtimeContext.extensionHasElevatedGrants) {
                noteLocalAccess("扩展项目拥有或申请脚本运行能力")
            }
            if (hasDepOp) {
                markPermission("公共库依赖将共享宿主权限与执行上下文")
                markIncomplete("涉及公共库依赖锁定，建议回应用逐文件审阅已校验的源码快照")
            }
            if (hasDestructive) {
                markDangerous("包含删除文件/目录、切换入口或转为 ESM 操作")
            }
            if (runtimeContext.extensionSimulationFailed) {
                markDangerous("项目只读预检未通过，批准后可能执行失败")
                markIncomplete("扩展项目只读预检未通过，建议回应用核对")
            }
            if (runtimeContext.extensionDetailsTruncated || runtimeContext.extensionBatchUnparsed) {
                markIncomplete("部分项目文件变更已截断或无法完整解析，建议回应用审阅完整差异")
            }
        }

        SettingsAgentToolNames.EXTENSION_DELETE -> {
            markDangerous("将永久删除扩展项目全部文件与本地 KV 数据")
            if (runtimeContext.extensionMissingOrStale) {
                markIncomplete("扩展状态已变更或不存在，建议回应用确认")
            }
        }

        SettingsAgentToolNames.SKILL_DELETE -> {
            markDangerous("将永久删除用户技能或支持文件")
        }

        SettingsAgentToolNames.SKILL_WRITE, "save_skill" -> {
            if (runtimeContext.skillOverridesBuiltin) {
                markDangerous("将覆盖同名内置技能")
            }
            if (runtimeContext.skillOverwritesExisting) {
                markDangerous("将覆写已有用户技能文件")
            }
            val contentLen = args.str("content")?.length ?: 0
            if (contentLen > FLOATING_MAX_PREVIEW_CHARS) {
                markIncomplete("技能内容较长，悬浮窗仅展示前段预览，建议回应用审阅完整内容", requireConfirm = false)
            }
        }

        SettingsAgentToolNames.SKILL_EDIT -> {
            val parsedEdits = parseAgentTextEdits(
                ToolUIContext(tool = tool, arguments = args, content = null, loading = false),
            )
            if (parsedEdits == null) {
                markIncomplete("无法解析技能编辑差异，请回应用查看")
            }
        }

        "workspace_shell" -> {
            val command = args.str("command").orEmpty()
            if (command.isBlank()) {
                markIncomplete("未解析到待执行命令，请回应用核对")
            } else {
                isDangerousShellCommand(command)?.let(::markDangerous)
                if (command.length > FLOATING_MAX_PREVIEW_CHARS) {
                    markIncomplete("命令内容较长，悬浮窗仅展示前段，建议回应用审阅完整命令")
                }
            }
        }

        "workspace_write_file" -> {
            if (riskyWorkspacePath()) {
                markDangerous("写入路径位于工作区外或涉及敏感文件")
            }
            val textLen = args.str("text")?.length ?: 0
            if (textLen > FLOATING_MAX_PREVIEW_CHARS) {
                markIncomplete("写入文件较长，悬浮窗仅展示前段脱敏预览，建议回应用审阅完整内容", requireConfirm = false)
            }
        }

        "workspace_edit_file" -> {
            if (riskyWorkspacePath()) {
                markDangerous("编辑路径位于工作区外或涉及敏感文件")
            }
            if (args.str("old_text") == null || args.str("new_text") == null) {
                markIncomplete("缺少完整替换文本，无法生成差异预览，请回应用核对")
            }
        }

        "workspace_read_file", WORKSPACE_PRESENT_FILE_TOOL_NAME -> {
            if (riskyWorkspacePath()) {
                markPermission("目标路径位于工作区外或涉及敏感文件")
            }
        }

        "eval_javascript" -> {
            escalate(FloatingApprovalRiskLevel.ELEVATED)
            val code = args.str("code").orEmpty()
            if (code.length > FLOATING_MAX_PREVIEW_CHARS) {
                markIncomplete("待执行脚本较长，悬浮窗仅展示前段，建议回应用查看完整代码")
            }
        }

        "clipboard_tool" -> {
            if (args.str("action") == "read") {
                escalate(FloatingApprovalRiskLevel.ELEVATED)
                riskReasons += "将读取系统剪贴板内容"
            }
        }

        else -> {
            when {
                tool.toolName.startsWith("ext__") -> {
                    if (runtimeContext.extensionHasNetworkPermission) {
                        markPermission("该扩展工具拥有外部网络访问权限")
                    }
                    if (runtimeContext.extensionHasKvPermission) {
                        noteLocalAccess("该扩展工具拥有本地 KV 存储权限")
                    }
                    if (runtimeContext.extensionMissingOrStale) {
                        markDangerous("扩展已变更、被停用或版本不匹配")
                        markIncomplete("扩展状态与审批版本不一致，请回应用核对")
                    }
                }

                tool.toolName.startsWith("mcp__") -> {
                    if (isHighRiskMcpToolName(tool.toolName)) {
                        markDangerous("外部 MCP 工具涉及删除、执行或权限变更操作")
                    }
                }
            }
            val pretty = JsonInstantPretty.encodeToString(redactedArgs)
            if (pretty.length > FLOATING_MAX_PREVIEW_CHARS) {
                markIncomplete("参数内容较长，悬浮窗仅展示前段脱敏预览，建议回应用查看完整参数", requireConfirm = false)
            }
        }
    }

    if (hasRedactedInput) {
        riskReasons += "请求中包含敏感凭据，已在悬浮窗自动脱敏隐藏"
        requiresSecondConfirmation = true
        escalate(FloatingApprovalRiskLevel.ELEVATED)
        if (previewIncompleteReason == null) {
            previewIncompleteReason = "部分敏感字段已在悬浮窗脱敏隐藏；如需核对完整上下文请回应用查看"
        }
    }

    val (confirmTitle, confirmDetail) = if (requiresSecondConfirmation) {
        val title = when {
            tool.toolName == SettingsAgentToolNames.EXTENSION_EDIT -> "确认修改扩展脚本？"
            isPermissionChange && isDangerousOp -> "确认批准权限变更与高风险操作？"
            isPermissionChange -> "确认批准权限变更？"
            isDangerousOp -> "确认批准危险操作？"
            else -> "确认批准当前工具请求？"
        }
        val detail = riskReasons.firstOrNull()
            ?: previewIncompleteReason
            ?: "此操作可能影响应用安全或数据，请核对目标与详情后再确认。"
        title to detail
    } else {
        "" to ""
    }

    return FloatingToolApprovalAssessment(
        isAskUser = false,
        riskLevel = riskLevel,
        requiresSecondConfirmation = requiresSecondConfirmation,
        confirmationTitle = confirmTitle,
        confirmationDetail = confirmDetail,
        riskReasons = riskReasons.toList(),
        previewIncompleteReason = previewIncompleteReason,
        hasRedactedInput = hasRedactedInput,
        isMalformedInput = false,
    )
}

private val nestedAssistantPermissionFields = setOf("mcpServers", "workspaceId", "extraWorkspaceIds")

private fun modifiesNestedSensitiveGrant(
    segments: List<PathSegment>?,
    value: JsonElement?,
): Boolean {
    val obj = value as? JsonObject ?: return false
    val root = (segments?.firstOrNull() as? PathSegment.Key)?.name
    if (root == "displaySetting" && cardNetworkSettings.any { it in obj }) return true
    if (root == "assistants" && nestedAssistantPermissionFields.any { it in obj }) return true
    if (root == null && ("displaySetting" in obj || "assistants" in obj)) return true
    return false
}

private fun modifiesAssistantField(
    segments: List<PathSegment>?,
    value: JsonElement?,
    fieldName: String,
): Boolean {
    if (segments != null && segments.firstOrNull() == PathSegment.Key("assistants")) {
        if ((segments.getOrNull(2) as? PathSegment.Key)?.name == fieldName) return true
    }
    val obj = value as? JsonObject ?: return false
    return fieldName in obj
}

private fun containsPrivilegedLocalTool(value: JsonElement?): Boolean = when (value) {
    is JsonObject -> value.str("type") in privilegedLocalToolTypes ||
        value.values.any(::containsPrivilegedLocalTool)
    is JsonArray -> value.any(::containsPrivilegedLocalTool)
    is JsonPrimitive -> value.contentOrNull in privilegedLocalToolTypes
    null -> false
}

private fun JsonObject.str(key: String): String? =
    get(key)?.jsonPrimitiveOrNull?.contentOrNull
