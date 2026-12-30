package me.rerere.rikkahub.data.ai

import android.content.Context
import android.util.Log
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import me.rerere.ai.agent.ApprovalReview
import me.rerere.ai.agent.withRetry
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationResult
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.prompts.TOOL_APPROVAL_REVIEW_PROMPT
import me.rerere.rikkahub.data.ai.tools.findForbiddenMemoryContent
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.enhancement.settingsagent.isEditableText
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.utils.applyPlaceholders
import java.util.Locale
import kotlin.time.Duration.Companion.seconds

private const val TAG = "ToolApprovalReviewer"

// 参数必须完整交给模型看，截断会漏掉后面的内容；太长的直接让用户审批
private const val MAX_ARGUMENTS_LENGTH = 24_000
private const val MAX_USER_TEXT_LENGTH = 2_000
private const val MAX_REASON_LENGTH = 300

// 有的模型把思考过程写在正文里
private val ThinkBlock = Regex("^\\s*<think>.*?</think>", RegexOption.DOT_MATCHES_ALL)

// 用户在等着执行，审核太久不如直接让用户点
private val ReviewTimeout = 60.seconds

/** 自动审批：用快速模型判断需要审批的工具调用能不能直接执行，拿不准的留给用户 */
class ToolApprovalReviewer(
    private val context: Context,
    private val providerManager: ProviderManager,
    private val usageRecorder: UsageRecorder,
) {
    /**
     * 返回每个调用 id 的审核结果。没有可用的快速模型或安全的用户指令时直接交给用户。
     * 请求失败或超时时抛出异常，调用方应当退回手动审批。
     */
    suspend fun review(
        turn: ChatTurnContext,
        messages: List<UIMessage>,
        calls: List<UIMessagePart.Tool>,
        currentSettings: () -> Settings,
    ): Map<String, ApprovalReview> {
        val userRequest = approvalUserRequest(messages) ?: return emptyMap()
        val settings = currentSettings()
        val target = settings.resolveToolApprovalModel() ?: return emptyMap()
        val (model, providerSetting) = target
        val provider = usageRecorder.wrap(
            providerManager.getProviderByType(providerSetting),
            UsageTag(UsageSource.TOOL_APPROVAL, turn.assistant.id, turn.conversationId),
        )
        val params = backgroundTextGenerationParams(model, turn.conversationId, settings.fastModelReasoningLevel)

        val systemPrompt = TOOL_APPROVAL_REVIEW_PROMPT.applyPlaceholders(
            "locale" to Locale.getDefault().displayName,
        )

        return withTimeoutOrNull(ReviewTimeout) {
            coroutineScope {
                calls.map { call ->
                    async {
                        if (call.input.length > MAX_ARGUMENTS_LENGTH) {
                            val reason = context.getString(R.string.auto_approval_arguments_too_long)
                            return@async call.toolCallId to ApprovalReview(approved = false, reason = reason)
                        }
                        val tool = turn.tools.singleOrNull { it.name == call.toolName }
                            ?: return@async null
                        val localWorkspace = turn.workspaces.singleOrNull()?.takeUnless { it.entity.isRemote() }
                        val input = buildApprovalInput(userRequest, call, localWorkspace?.label) ?: return@async null
                        val reply = withRetry(settings.retryPolicy()) {
                            // 重试前也要读实时档位和工具自身的审批条件。
                            if (!tool.canReview(call.inputAsJson())) return@withRetry null
                            // 不把已准备的审核内容转发给中途切换的模型或已禁用的提供商。
                            if (currentSettings().resolveToolApprovalModel() != target) return@withRetry null
                            provider.generateText(
                                providerSetting = providerSetting,
                                messages = listOf(UIMessage.system(systemPrompt), UIMessage.user(input)),
                                params = params,
                            )
                        } ?: return@async null
                        val review = reply.approvalReviewOrNull() ?: return@async null
                        Log.i(TAG, "review ${call.toolName}: approved=${review.approved}")
                        call.toolCallId to review
                    }
                }.awaitAll().filterNotNull().toMap()
            }
        } ?: throw IllegalStateException(context.getString(R.string.error_auto_approval_timeout))
    }
}

internal fun Settings.resolveToolApprovalModel(): Pair<Model, ProviderSetting>? {
    val enabledProviders = providers.filter { it.enabled }
    val model = enabledProviders.findModelById(fastModelId)?.takeIf { it.type == ModelType.CHAT } ?: return null
    val provider = model.findProvider(enabledProviders)?.takeIf { it.enabled } ?: return null
    // 审核只看给它的内容，不需要联网搜索等内置工具
    return model.copy(tools = emptySet()) to provider
}

internal fun TextGenerationResult.approvalReviewOrNull(): ApprovalReview? {
    if (finishReason?.isSuccessfulTextFinish() != true) return null
    return parseApprovalReview(message.toText())
}

/**
 * 解析审核模型的回复：最后一行是结论，前面是理由。
 * 只认单独一行的 ALLOW，格式不对、没说完或有任何含糊都当作需要用户审批，这时整段回复都作为理由。
 */
internal fun parseApprovalReview(reply: String): ApprovalReview {
    val lines = reply.replace(ThinkBlock, "").lines().map { it.trim() }.filter { it.isNotEmpty() }
    val verdict = lines.lastOrNull()?.uppercase(Locale.ROOT)
    val reasonLines = if (verdict == "ALLOW" || verdict == "ASK") lines.dropLast(1) else lines
    return ApprovalReview(
        approved = verdict == "ALLOW" && reasonLines.size <= 1 &&
            reasonLines.none { Regex("""\b(?:ASK|ALLOW)\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) },
        reason = redactFreeTextSecrets(reasonLines.joinToString(" ")).take(MAX_REASON_LENGTH),
    )
}

/** 只取最新的完整用户文本。遇到拒绝、问答、内部消息或压缩边界时不能借用更早的授权。 */
internal fun approvalUserRequest(messages: List<UIMessage>): String? {
    for (message in messages.asReversed()) {
        if (message.isContextCheckpoint || message.isSynthetic) return null
        if (message.getTools().any {
                it.approvalState is ToolApprovalState.Denied || it.approvalState is ToolApprovalState.Answered
            }
        ) {
            return null
        }
        if (message.role != MessageRole.USER) continue
        if (message.parts.any { it !is UIMessagePart.Text }) return null
        return message.toText().takeIf { it.isNotBlank() && it.length <= MAX_USER_TEXT_LENGTH && it.safeForReview() }
    }
    return null
}

private val sensitiveText = Regex(
    """(?i)-----BEGIN .*PRIVATE KEY-----|(?:content|file|data):|(?:密码|口令|密钥|验证码|令牌)|""" +
        """\b(?:password|passcode|secret|token|api[_ -]?key|authorization|cookie)\b"""
)

private fun String.safeForReview() =
    isEditableText() && findForbiddenMemoryContent(this) == null && !sensitiveText.containsMatchIn(this)

/** 仅传本次调用，不附带工具描述、工作目录、其他工具的参数或输出。 */
internal fun buildApprovalInput(
    userRequest: String,
    call: UIMessagePart.Tool,
    localWorkspaceLabel: String? = null,
): String? {
    if (call.input.length > MAX_ARGUMENTS_LENGTH || !call.input.safeForReview()) return null
    val args = try {
        Json.parseToJsonElement(call.input) as? JsonObject ?: return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    if (args.values.any { it !is JsonPrimitive || !it.content.safeForReview() }) return null
    // 不把助手从私有文件、记忆或其他工具中提取的文本转交给快速模型。
    val text = (args["text"] as? JsonPrimitive)?.content
    if (text != null && text !in userRequest) return null
    // 标签包含用户设置的名称和本地 ID。只审核唯一且已绑定的本地工作区，不上传标签和描述。
    val arguments = if (call.toolName == "workspace_shell") {
        if (localWorkspaceLabel == null || args["workspace"] != JsonPrimitive(localWorkspaceLabel)) return null
        val command = args["command"] ?: return null
        buildJsonObject { put("command", command) }
    } else {
        args
    }
    return buildJsonObject {
        put("user_message", userRequest)
        putJsonObject("call_under_review") {
            put("tool", call.toolName)
            put("arguments", arguments)
        }
    }.toString()
}
