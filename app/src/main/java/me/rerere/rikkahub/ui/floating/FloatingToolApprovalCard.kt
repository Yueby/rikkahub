package me.rerere.rikkahub.ui.floating

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.bettertext.highlight.HighlightTextColorPalette
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.BubbleChatQuestion
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Code
import me.rerere.hugeicons.stroke.Fullscreen
import me.rerere.hugeicons.stroke.Shield01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.WorkspaceFileWriteToolNames
import me.rerere.rikkahub.data.ai.tools.canAutoEditWorkspace
import me.rerere.rikkahub.data.ai.tools.local.ASK_USER_TOOL_NAME
import me.rerere.rikkahub.data.ai.tools.readyWorkspacesOf
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillValidator
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.enhancement.extensions.addsGrantsComparedTo
import me.rerere.rikkahub.enhancement.settingsagent.AgentEditHunk
import me.rerere.rikkahub.enhancement.settingsagent.DiffStatsRow
import me.rerere.rikkahub.enhancement.settingsagent.EditHunkKind
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionApprovalSimulation
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionFileOpDetailCard
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionFileOpType
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionFilesSummary
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionGrantsSection
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionProjectDetailCard
import me.rerere.rikkahub.enhancement.settingsagent.ExtensionSimulationBanner
import me.rerere.rikkahub.enhancement.settingsagent.HostPermissionRiskBanner
import me.rerere.rikkahub.enhancement.settingsagent.MonospaceChip
import me.rerere.rikkahub.enhancement.settingsagent.ParsedAgentTextEdits
import me.rerere.rikkahub.enhancement.settingsagent.ParsedExtensionFilesBatch
import me.rerere.rikkahub.enhancement.settingsagent.PreviewEditHunkCard
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import me.rerere.rikkahub.enhancement.settingsagent.SettingsPatchRequest
import me.rerere.rikkahub.enhancement.settingsagent.SettingsSnapshotMeta
import me.rerere.rikkahub.enhancement.settingsagent.SettingsSnapshotStore
import me.rerere.rikkahub.enhancement.settingsagent.StatusPill
import me.rerere.rikkahub.enhancement.settingsagent.TextDiffDocument
import me.rerere.rikkahub.enhancement.settingsagent.ToolErrorBanner
import me.rerere.rikkahub.enhancement.settingsagent.applySimulatedEditMatchOffsets
import me.rerere.rikkahub.enhancement.settingsagent.buildExpandableTextDiff
import me.rerere.rikkahub.enhancement.settingsagent.checkAgentMutationRevision
import me.rerere.rikkahub.enhancement.settingsagent.effectiveExtensionManifest
import me.rerere.rikkahub.enhancement.settingsagent.extensionStructureError
import me.rerere.rikkahub.enhancement.settingsagent.formatSnapshotSummary
import me.rerere.rikkahub.enhancement.settingsagent.isFastSyncDiff
import me.rerere.rikkahub.enhancement.settingsagent.isSensitiveSettingsPath
import me.rerere.rikkahub.enhancement.settingsagent.missingExtensionPermissionDeclaration
import me.rerere.rikkahub.enhancement.settingsagent.parseAgentTextEdits
import me.rerere.rikkahub.enhancement.settingsagent.parseExtensionFilesPlan
import me.rerere.rikkahub.enhancement.settingsagent.parseExtensionUpsert
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.enhancement.settingsagent.redactedLorebookText
import me.rerere.rikkahub.enhancement.settingsagent.rememberDependencySourceInspections
import me.rerere.rikkahub.enhancement.settingsagent.rememberDiffCalculation
import me.rerere.rikkahub.enhancement.settingsagent.rememberExtensionEditSimulation
import me.rerere.rikkahub.enhancement.settingsagent.rememberExtensionFilesSimulation
import me.rerere.rikkahub.enhancement.settingsagent.resolveAgentAssistant
import me.rerere.rikkahub.enhancement.settingsagent.resolveAgentEntry
import me.rerere.rikkahub.enhancement.settingsagent.resolveAgentLorebook
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRegistry
import me.rerere.rikkahub.ui.components.message.tools.ToolWorkspaceTargetLine
import me.rerere.rikkahub.ui.components.message.tools.getStringContent
import me.rerere.rikkahub.ui.components.message.tools.languageOf
import me.rerere.rikkahub.ui.components.message.tools.workspaceDisplayName
import me.rerere.rikkahub.ui.components.richtext.CodeHighlightText
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.DotLoading
import me.rerere.ui.richtext.ExpandableDiffView
import me.rerere.ui.theme.semanticColors
import me.rerere.workspace.WorkspaceManager
import org.koin.core.context.GlobalContext
import java.io.IOException

private const val MAX_INLINE_PREVIEW_DIFF_HUNKS = 3
private const val MAX_FLOATING_CODE_BLOCK_HEIGHT_DP = 220

@Composable
internal fun FloatingPendingApprovalsSection(
    pendingTools: List<PendingToolApproval>,
    settings: Settings,
    assistant: Assistant?,
    onToolApproval: (request: PendingToolApproval, approved: Boolean) -> Unit,
    onOpenConversation: () -> Unit,
) {
    if (pendingTools.isEmpty()) return

    // 浮层（或脱离主界面渲染的测试环境）可能没有外层 LocalSettings，这里保证子树稳定可读且不依赖 Activity/NavController。
    CompositionLocalProvider(LocalSettings provides settings) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (pendingTools.size > 1) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Shield01,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "待处理审批（${pendingTools.size} 项）",
                        style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "请逐项核对",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(if (pendingTools.size > 1) 4.dp else 8.dp),
            ) {
                pendingTools.forEachIndexed { index, request ->
                    val requestKey = remember(request.messageId, request.tool) { request.requestKey() }
                    val shape = if (pendingTools.size > 1) {
                        cardGroupItemShape(index = index, count = pendingTools.size)
                    } else {
                        RoundedCornerShape(20.dp)
                    }
                    key(requestKey) {
                        FloatingPendingToolCard(
                            requestKey = requestKey,
                            tool = request.tool,
                            index = index,
                            totalCount = pendingTools.size,
                            shape = shape,
                            settings = settings,
                            assistant = assistant,
                            onApproval = { approved -> onToolApproval(request, approved) },
                            onOpenConversation = onOpenConversation,
                        )
                    }
                }
            }
        }
    }
}

private data class FloatingApprovalLoadedExtras(
    val runtimeContext: FloatingToolRuntimeContext = FloatingToolRuntimeContext(),
    val extensionFilesSimulation: ExtensionApprovalSimulation = ExtensionApprovalSimulation.Idle,
    val extensionFilesBatch: ParsedExtensionFilesBatch? = null,
    val extensionEditSimulation: ExtensionApprovalSimulation = ExtensionApprovalSimulation.Idle,
    val installedExtension: InstalledExtension? = null,
    val snapshotMeta: SettingsSnapshotMeta? = null,
    val snapshotLoaded: Boolean = false,
    val skillOverridesBuiltin: Boolean = false,
    val skillOverwritesUser: Boolean = false,
    val assistantImpact: Pair<Int, Int>? = null,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingPendingToolCard(
    requestKey: PendingRequestKey,
    tool: UIMessagePart.Tool,
    index: Int,
    totalCount: Int,
    shape: Shape,
    settings: Settings,
    assistant: Assistant?,
    onApproval: (approved: Boolean) -> Unit,
    onOpenConversation: () -> Unit,
) {
    val parsedInput = remember(tool.input) { parseFloatingToolArguments(tool.input) }
    val toolContext = remember(tool, parsedInput, assistant) {
        ToolUIContext(
            tool = tool,
            arguments = parsedInput.asJsonElement,
            content = null,
            loading = false,
            assistant = assistant,
        )
    }
    val renderer = remember(tool.toolName) { ToolUIRegistry.resolve(tool.toolName) }
    val isAskUser = tool.toolName == ASK_USER_TOOL_NAME

    val extras = rememberFloatingApprovalExtras(
        tool = tool,
        toolContext = toolContext,
        parsedInput = parsedInput,
        settings = settings,
    )
    val assessment = remember(tool, parsedInput, settings, extras.runtimeContext) {
        assessFloatingToolApproval(
            tool = tool,
            parsedInput = parsedInput,
            settings = settings,
            runtimeContext = extras.runtimeContext,
        )
    }

    var detailsExpanded by remember(requestKey) { mutableStateOf(false) }
    var awaitingSecondConfirm by remember(requestKey) { mutableStateOf(false) }
    var submittedDecision by remember(requestKey) { mutableStateOf<Boolean?>(null) }

    fun submit(approved: Boolean) {
        if (submittedDecision != null) return
        submittedDecision = approved
        awaitingSecondConfirm = false
        onApproval(approved)
    }

    val colors = MaterialTheme.colorScheme
    val semantic = MaterialTheme.semanticColors
    val (iconBg, iconTint) = when {
        isAskUser -> colors.primaryContainer to colors.onPrimaryContainer
        assessment.riskLevel == FloatingApprovalRiskLevel.HIGH -> colors.errorContainer to colors.onErrorContainer
        assessment.riskLevel == FloatingApprovalRiskLevel.ELEVATED -> semantic.warning.container to semantic.warning.foreground
        else -> colors.secondaryContainer to colors.onSecondaryContainer
    }
    val actionTitle = if (isAskUser) {
        val qCount = remember(parsedInput) { parseAskUserQuestions(parsedInput.asJsonObjectOrNull).size }
        if (qCount > 1) {
            stringResource(R.string.chat_message_tool_ask_questions, qCount)
        } else {
            stringResource(R.string.assistant_page_local_tools_ask_user_title)
        }
    } else {
        renderer.title(toolContext)
    }
    val hasDiffView = remember(tool.toolName) {
        tool.toolName in setOf(
            SettingsAgentToolNames.SETTINGS_EDIT,
            SettingsAgentToolNames.EXTENSION_EDIT,
            SettingsAgentToolNames.EXTENSION_FILES,
            SettingsAgentToolNames.SKILL_EDIT,
            "workspace_edit_file",
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())
            .testTag("floating_pending_tool_card_${tool.toolCallId}"),
        shape = shape,
        color = colors.surfaceContainerLowest,
        contentColor = colors.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 1. 仅展示动作的标题栏 + 风险/序号标签（目标与详情放在内容区）
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .background(iconBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isAskUser) HugeIcons.BubbleChatQuestion else renderer.icon(toolContext),
                        contentDescription = null,
                        tint = iconTint,
                        modifier = Modifier.size(18.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = actionTitle,
                        style = MaterialTheme.typography.titleSmallEmphasized.copy(lineBreak = LineBreak.Heading),
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val showRiskPill = !isAskUser && assessment.riskLevel != FloatingApprovalRiskLevel.NORMAL
                    if (totalCount > 1 || showRiskPill) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (totalCount > 1) {
                                Text(
                                    text = "第 ${index + 1}/$totalCount 项",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = colors.onSurfaceVariant,
                                )
                            }
                            if (showRiskPill) {
                                val (pillText, pillBg, pillFg, pillIcon) = when {
                                    assessment.riskLevel == FloatingApprovalRiskLevel.HIGH -> Quad(
                                        "高风险 · 需二次确认",
                                        colors.errorContainer,
                                        colors.onErrorContainer,
                                        HugeIcons.Shield01,
                                    )

                                    assessment.requiresSecondConfirmation -> Quad(
                                        "需二次确认",
                                        semantic.warning.container,
                                        semantic.warning.foreground,
                                        HugeIcons.Alert02,
                                    )

                                    else -> Quad(
                                        "请留意",
                                        semantic.warning.container,
                                        semantic.warning.foreground,
                                        null,
                                    )
                                }
                                StatusPill(
                                    text = pillText,
                                    containerColor = pillBg,
                                    contentColor = pillFg,
                                    icon = pillIcon,
                                )
                            }
                        }
                    }
                }
            }

            // 2. 内容区：目标与脱敏摘要
            FloatingToolSummaryContent(
                tool = tool,
                toolContext = toolContext,
                parsedInput = parsedInput,
                assessment = assessment,
                settings = settings,
                assistant = assistant,
                extras = extras,
            )

            val reviewReason = (tool.approvalState as? ToolApprovalState.Pending)?.reason.orEmpty()
            if (!isAskUser && reviewReason.isNotBlank()) {
                Text(
                    text = stringResource(R.string.chat_message_tool_review_reason, redactFreeTextSecrets(reviewReason)),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 3. 风险提示条
            if (!isAskUser && assessment.riskReasons.isNotEmpty()) {
                FloatingRiskReasonsBanner(
                    riskLevel = assessment.riskLevel,
                    reasons = assessment.riskReasons,
                )
            }

            // 4. 无法完整安全预览时，明确引导回应用查看
            if (!isAskUser && assessment.previewIncompleteReason != null) {
                FloatingIncompletePreviewBanner(
                    reason = assessment.previewIncompleteReason,
                    isError = assessment.isMalformedInput,
                    onOpenConversation = onOpenConversation,
                )
            }

            // 5. 原地展开完整脱敏详情 / 差异（无 Dialog/BottomSheet，长内容内部可滚）
            AnimatedVisibility(
                visible = !isAskUser && !assessment.isMalformedInput && detailsExpanded,
                enter = expandVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    expandFrom = Alignment.Top,
                ) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerLow,
                    contentColor = colors.onSurface,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FloatingToolExpandedDetails(
                            requestKey = requestKey,
                            tool = tool,
                            toolContext = toolContext,
                            parsedInput = parsedInput,
                            settings = settings,
                            extras = extras,
                        )
                    }
                }
            }

            // 6. 权限变更与危险操作的原地二次确认区
            AnimatedVisibility(
                visible = !isAskUser && awaitingSecondConfirm && submittedDecision == null,
                enter = expandVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    expandFrom = Alignment.Top,
                ) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                exit = shrinkVertically(
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    shrinkTowards = Alignment.Top,
                ) + fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
            ) {
                FloatingInlineSecondConfirmPanel(
                    assessment = assessment,
                    onCancel = { awaitingSecondConfirm = false },
                    onConfirm = { submit(true) },
                )
            }

            // 7. 底部操作栏（M3E 圆形按钮 + 展开切换 + 回应用入口）
            FloatingApprovalActionBar(
                isAskUser = isAskUser,
                canExpandDetails = !isAskUser && !assessment.isMalformedInput,
                hasDiffView = hasDiffView,
                detailsExpanded = detailsExpanded,
                assessment = assessment,
                awaitingSecondConfirm = awaitingSecondConfirm,
                submittedDecision = submittedDecision,
                onToggleDetails = { detailsExpanded = !detailsExpanded },
                onOpenConversation = onOpenConversation,
                onReject = { submit(false) },
                onApproveClick = {
                    if (assessment.requiresSecondConfirmation) {
                        awaitingSecondConfirm = true
                    } else {
                        submit(true)
                    }
                },
            )
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun FloatingRiskReasonsBanner(
    riskLevel: FloatingApprovalRiskLevel,
    reasons: List<String>,
) {
    val useError = riskLevel == FloatingApprovalRiskLevel.HIGH
    val container = if (useError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.semanticColors.warning.container
    }
    val content = if (useError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.semanticColors.warning.foreground
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (useError) HugeIcons.Shield01 else HugeIcons.Alert02,
                contentDescription = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(15.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                reasons.take(4).forEach { reason ->
                    Text(
                        text = reason,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingIncompletePreviewBanner(
    reason: String,
    isError: Boolean,
    onOpenConversation: () -> Unit,
) {
    val container = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val content = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val accentTint = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.semanticColors.warning.foreground
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Alert02,
                    contentDescription = null,
                    tint = accentTint,
                    modifier = Modifier
                        .padding(top = 1.dp)
                        .size(14.dp),
                )
                Text(
                    text = reason,
                    style = MaterialTheme.typography.labelSmall,
                    color = content,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                FilledTonalButton(
                    onClick = onOpenConversation,
                    shapes = ButtonDefaults.shapes(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Fullscreen,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.size(6.dp))
                    Text(
                        text = "回应用查看",
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingInlineSecondConfirmPanel(
    assessment: FloatingToolApprovalAssessment,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val isHigh = assessment.riskLevel == FloatingApprovalRiskLevel.HIGH
    val container = if (isHigh) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.semanticColors.warning.container
    }
    val content = if (isHigh) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.semanticColors.warning.foreground
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("floating_second_confirm_panel"),
        shape = RoundedCornerShape(16.dp),
        color = container,
        contentColor = content,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Shield01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = assessment.confirmationTitle.ifBlank { "确认批准当前操作？" },
                    style = MaterialTheme.typography.titleSmallEmphasized,
                )
            }
            if (assessment.confirmationDetail.isNotBlank()) {
                Text(
                    text = assessment.confirmationDetail,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilledTonalButton(
                    onClick = onCancel,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                ) {
                    Text(text = stringResource(android.R.string.cancel))
                }
                Button(
                    onClick = onConfirm,
                    shapes = ButtonDefaults.shapes(),
                    colors = if (isHigh) {
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        ButtonDefaults.buttonColors()
                    },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                ) {
                    Text(text = "确认批准")
                }
            }
        }
    }
}

@Composable
private fun FloatingApprovalActionBar(
    isAskUser: Boolean,
    canExpandDetails: Boolean,
    hasDiffView: Boolean,
    detailsExpanded: Boolean,
    assessment: FloatingToolApprovalAssessment,
    awaitingSecondConfirm: Boolean,
    submittedDecision: Boolean?,
    onToggleDetails: () -> Unit,
    onOpenConversation: () -> Unit,
    onReject: () -> Unit,
    onApproveClick: () -> Unit,
) {
    if (isAskUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(
                onClick = onOpenConversation,
                shapes = ButtonDefaults.shapes(),
            ) {
                Icon(
                    imageVector = HugeIcons.Fullscreen,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                Text(text = stringResource(R.string.floating_chat_answer))
            }
        }
        return
    }

    val buttonShapes = IconButtonDefaults.shapes()
    val colors = MaterialTheme.colorScheme

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (canExpandDetails) {
            val toggleText = when {
                detailsExpanded -> if (hasDiffView) "收起差异" else "收起详情"
                hasDiffView -> "展开差异"
                else -> "展开详情"
            }
            FilledTonalButton(
                onClick = onToggleDetails,
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.primary,
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = toggleText,
                    style = MaterialTheme.typography.labelMedium,
                )
                Spacer(modifier = Modifier.size(4.dp))
                Icon(
                    imageVector = if (detailsExpanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                )
            }
        } else {
            Spacer(modifier = Modifier.size(1.dp))
        }

        Spacer(modifier = Modifier.weight(1f))

        if (submittedDecision != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
            ) {
                DotLoading(size = 8.dp)
                Text(
                    text = if (submittedDecision) "正在批准…" else "正在拒绝…",
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            FilledTonalIconButton(
                onClick = onOpenConversation,
                shapes = buttonShapes,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = colors.surfaceContainerHigh,
                    contentColor = colors.onSurfaceVariant,
                ),
            ) {
                Icon(
                    imageVector = HugeIcons.Fullscreen,
                    contentDescription = "在应用中查看",
                    modifier = Modifier.size(18.dp),
                )
            }
            FilledTonalIconButton(
                onClick = onReject,
                shapes = buttonShapes,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = colors.surfaceContainerHighest,
                    contentColor = colors.onSurfaceVariant,
                ),
            ) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = stringResource(R.string.chat_message_tool_deny),
                    modifier = Modifier.size(18.dp),
                )
            }
            val highRiskApprove = assessment.requiresSecondConfirmation &&
                assessment.riskLevel == FloatingApprovalRiskLevel.HIGH
            FilledIconButton(
                onClick = onApproveClick,
                enabled = !awaitingSecondConfirm,
                shapes = buttonShapes,
                colors = if (highRiskApprove) {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.errorContainer,
                        contentColor = colors.onErrorContainer,
                    )
                } else {
                    IconButtonDefaults.filledIconButtonColors(
                        containerColor = colors.primary,
                        contentColor = colors.onPrimary,
                    )
                },
            ) {
                Icon(
                    imageVector = HugeIcons.Tick02,
                    contentDescription = stringResource(R.string.chat_message_tool_approve),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// ---------- Runtime Extra Lookups (Overlay-Safe, No Activity/NavController) ----------

@Composable
private fun rememberFloatingApprovalExtras(
    tool: UIMessagePart.Tool,
    toolContext: ToolUIContext,
    parsedInput: ParsedFloatingToolInput,
    settings: Settings,
): FloatingApprovalLoadedExtras {
    val appContext = LocalContext.current.applicationContext
    val args = parsedInput.asJsonObjectOrNull

    if (parsedInput is ParsedFloatingToolInput.Malformed || parsedInput is ParsedFloatingToolInput.ValidOther) {
        return FloatingApprovalLoadedExtras()
    }

    return when {
        tool.toolName in WorkspaceFileWriteToolNames || tool.toolName == "workspace_read_file" ||
            tool.toolName == WORKSPACE_PRESENT_FILE_TOOL_NAME -> {
            val assistant = toolContext.assistant ?: return FloatingApprovalLoadedExtras()
            if (args == null || assistant.workspaceId == null) return FloatingApprovalLoadedExtras()
            key(tool, assistant) {
                val verified by produceState<JsonObject?>(null) {
                    val koin = GlobalContext.getOrNull() ?: return@produceState
                    val repo = koin.getOrNull<WorkspaceRepository>() ?: return@produceState
                    val manager = koin.getOrNull<WorkspaceManager>() ?: return@produceState
                    repo.listFlow().catch { value = null }.collectLatest {
                        value = null
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                val ready = repo.readyWorkspacesOf(assistant, workspaceCwd = null)
                                verifiedFloatingWorkspaceInput(tool.toolName, args, ready) { workspace, input, creating ->
                                    canAutoEditWorkspace(workspace, input, creating, manager::filesDir)
                                }
                            }.getOrNull()
                        }
                    }
                }
                FloatingApprovalLoadedExtras(runtimeContext = FloatingToolRuntimeContext(verifiedWorkspaceInput = verified))
            }
        }

        tool.toolName == SettingsAgentToolNames.SETTINGS_PATCH -> {
            val repo = remember(appContext) { ExtensionRepository.forContext(appContext) }
            val installed by repo.extensionsFlow.collectAsStateWithLifecycle()
            val localIds = remember(installed) {
                installed.filter { it.manifest.permissions.allowedDomains.isEmpty() }
                    .mapTo(mutableSetOf()) { it.manifest.id }
            }
            FloatingApprovalLoadedExtras(runtimeContext = FloatingToolRuntimeContext(localExtensionIds = localIds))
        }

        tool.toolName == SettingsAgentToolNames.EXTENSION_FILES -> {
            val simulation = rememberExtensionFilesSimulation(toolContext)
            val existing = when (simulation) {
                is ExtensionApprovalSimulation.Ready -> simulation.existing
                is ExtensionApprovalSimulation.Failed -> simulation.existing
                else -> null
            }
            val libraryNames = when (simulation) {
                is ExtensionApprovalSimulation.Ready -> simulation.libraryNames
                is ExtensionApprovalSimulation.Failed -> simulation.libraryNames
                else -> emptyMap()
            }
            val batch = remember(toolContext, simulation) {
                parseExtensionFilesPlan(
                    context = toolContext,
                    simulation = (simulation as? ExtensionApprovalSimulation.Ready)?.report,
                    existing = existing,
                    libraryNames = libraryNames,
                )
            }
            val runtime = remember(simulation, batch) {
                FloatingToolRuntimeContext(
                    extensionSimulationFailed = simulation is ExtensionApprovalSimulation.Failed,
                    extensionHasNetworkPermission = batch?.grants?.allowedDomains?.isNotEmpty() == true,
                    extensionHasKvPermission = batch?.grants?.kv == true,
                    extensionHasElevatedGrants = batch?.grants?.capabilities?.isNotEmpty() == true,
                    extensionHasDependencyMutation = batch?.operations?.any { it.isDependencyMutation } == true,
                    extensionHasDestructiveOp = batch?.operations?.any {
                        it.opType == ExtensionFileOpType.DELETE ||
                            it.opType == ExtensionFileOpType.CONVERT_TO_ESM ||
                            it.opType == ExtensionFileOpType.SET_ENTRY
                    } == true,
                    extensionDetailsTruncated = batch?.detailsTruncated == true ||
                        batch?.operations?.any { it.contentTruncated || it.changesTruncated || it.affectedPathsTruncated } == true,
                    extensionBatchUnparsed = batch == null,
                )
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = runtime,
                extensionFilesSimulation = simulation,
                extensionFilesBatch = batch,
                installedExtension = existing,
            )
        }

        tool.toolName == SettingsAgentToolNames.EXTENSION_EDIT -> {
            val simulation = rememberExtensionEditSimulation(toolContext)
            val existing = when (simulation) {
                is ExtensionApprovalSimulation.Ready -> simulation.existing
                is ExtensionApprovalSimulation.Failed -> simulation.existing
                else -> null
            }
            val runtime = remember(simulation, existing) {
                val manifest = existing?.manifest
                FloatingToolRuntimeContext(
                    extensionSimulationFailed = simulation is ExtensionApprovalSimulation.Failed,
                    extensionHasNetworkPermission = manifest?.permissions?.allowedDomains?.isNotEmpty() == true,
                    extensionHasKvPermission = manifest?.permissions?.kv == true,
                    extensionHasElevatedGrants = manifest?.capabilities?.isNotEmpty() == true,
                )
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = runtime,
                extensionEditSimulation = simulation,
                installedExtension = existing,
            )
        }

        tool.toolName == SettingsAgentToolNames.EXTENSION_UPSERT -> {
            val parsed = remember(args) { args?.let { runCatching { parseExtensionUpsert(it) }.getOrNull() } }
            val repo = remember(appContext) { ExtensionRepository.forContext(appContext) }
            val installed by repo.extensionsFlow.collectAsStateWithLifecycle()
            val loaded by produceState(false, repo) {
                value = try {
                    withContext(Dispatchers.IO) { repo.listInstalled() }
                    true
                } catch (_: IOException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
            val existing = remember(installed, parsed?.id) {
                parsed?.id?.let { id -> installed.firstOrNull { it.manifest.id == id } }
            }
            val runtime = remember(parsed, existing, loaded) {
                if (parsed == null) {
                    FloatingToolRuntimeContext()
                } else {
                    val replacingSource = existing != null && parsed.source != null && parsed.source != existing.scriptSource
                    val effective = runCatching {
                        effectiveExtensionManifest(parsed.id, parsed.manifest, existing, replacingSource)
                    }.getOrNull()
                    val multiFileBlocked = loaded && effective != null &&
                        extensionStructureError(existing, effective, replacingSource) != null
                    val revisionInvalid = loaded && runCatching {
                        if (existing != null) existing.checkAgentMutationRevision(
                            parsed.revision,
                            required = parsed.source == null || effective?.addsGrantsComparedTo(existing.manifest) == true,
                        ) else require(parsed.revision == null && parsed.source != null)
                    }.isFailure
                    val missingDecl = missingExtensionPermissionDeclaration(existing, parsed.manifest, parsed.source, parsed.enabled)
                    FloatingToolRuntimeContext(
                        extensionHasNetworkPermission = effective?.permissions?.allowedDomains?.isNotEmpty() == true,
                        extensionHasKvPermission = effective?.permissions?.kv == true,
                        extensionHasElevatedGrants = effective?.capabilities?.isNotEmpty() == true,
                        extensionOverwritesExisting = existing != null && replacingSource,
                        extensionMultiFileBlocked = multiFileBlocked,
                        extensionMissingGrantDeclaration = missingDecl,
                        extensionMissingOrStale = revisionInvalid || (loaded && effective == null),
                    )
                }
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = runtime,
                installedExtension = existing,
            )
        }

        tool.toolName == SettingsAgentToolNames.EXTENSION_DELETE || tool.toolName.startsWith("ext__") -> {
            val targetId = remember(tool.toolName, args) {
                if (tool.toolName == SettingsAgentToolNames.EXTENSION_DELETE) {
                    args?.getStringContent("id")?.trim()?.takeIf { it.isNotEmpty() }
                } else {
                    tool.toolName.removePrefix("ext__").substringBefore("__", "").takeIf { it.isNotEmpty() }
                }
            }
            val repo = remember(appContext) { ExtensionRepository.forContext(appContext) }
            val installed by repo.extensionsFlow.collectAsStateWithLifecycle()
            val loaded by produceState(false, repo) {
                value = try {
                    withContext(Dispatchers.IO) { repo.listInstalled() }
                    true
                } catch (_: IOException) {
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
            val existing = remember(installed, targetId) {
                targetId?.let { id -> installed.firstOrNull { it.manifest.id == id } }
            }
            val runtime = remember(tool.toolName, tool.approvalRevision, args, existing, loaded) {
                val missingOrStale = if (!loaded) {
                    false
                } else if (tool.toolName == SettingsAgentToolNames.EXTENSION_DELETE) {
                    existing == null || runCatching {
                        existing.checkAgentMutationRevision(args?.getStringContent("revision"))
                    }.isFailure
                } else {
                    existing == null || !existing.enabled ||
                        (tool.approvalRevision != null && existing.revision != tool.approvalRevision)
                }
                FloatingToolRuntimeContext(
                    extensionHasNetworkPermission = existing?.manifest?.permissions?.allowedDomains?.isNotEmpty() == true,
                    extensionHasKvPermission = existing?.manifest?.permissions?.kv == true,
                    extensionHasElevatedGrants = existing?.manifest?.capabilities?.isNotEmpty() == true,
                    extensionMissingOrStale = missingOrStale,
                )
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = runtime,
                installedExtension = existing,
            )
        }

        tool.toolName == SettingsAgentToolNames.SETTINGS_ROLLBACK -> {
            val targetId = args?.getStringContent("snapshotId")?.trim()?.takeIf { it.isNotEmpty() }
            val store = remember(appContext) { SettingsSnapshotStore.forContext(appContext) }
            val snapshots by store.snapshotsFlow.collectAsState()
            var loaded by remember(store) { mutableStateOf(false) }
            LaunchedEffect(store) {
                try {
                    store.ensureLoaded()
                } catch (_: Exception) {
                }
                loaded = true
            }
            val meta = remember(snapshots, targetId) { targetId?.let { id -> snapshots.find { it.id == id } } }
            FloatingApprovalLoadedExtras(
                runtimeContext = FloatingToolRuntimeContext(snapshotMetaMissing = loaded && meta == null),
                snapshotMeta = meta,
                snapshotLoaded = loaded,
            )
        }

        tool.toolName == SettingsAgentToolNames.ASSISTANT_DELETE -> {
            val selector = args?.getStringContent("assistant_id")?.trim()?.takeIf { it.isNotEmpty() }
            val target = remember(settings.assistants, selector) {
                selector?.let { runCatching { settings.assistants.resolveAgentAssistant(it) }.getOrNull() }
            }
            val impact by produceState<Pair<Int, Int>?>(null, target?.id) {
                value = if (target == null) null else withContext(Dispatchers.IO) {
                    val koin = GlobalContext.getOrNull() ?: return@withContext null
                    val convRepo = runCatching { koin.get<ConversationRepository>() }.getOrNull()
                    val memRepo = runCatching { koin.get<MemoryRepository>() }.getOrNull()
                    if (convRepo == null && memRepo == null) return@withContext null
                    val conversations = convRepo?.let {
                        runCatching { it.countConversationsOfAssistant(target.id) }.getOrDefault(0)
                    } ?: 0
                    val memories = memRepo?.let {
                        runCatching { it.getFiles(target.id.toString()).size }.getOrDefault(0)
                    } ?: 0
                    conversations to memories
                }
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = FloatingToolRuntimeContext(
                    assistantTargetMissing = selector != null && settings.assistants.isNotEmpty() && target == null,
                ),
                assistantImpact = impact,
            )
        }

        tool.toolName == SettingsAgentToolNames.SKILL_WRITE || tool.toolName == "save_skill" -> {
            val name = args?.getStringContent("name")?.trim()?.takeIf { it.isNotEmpty() }
            val overwriteState by produceState(false to false, name) {
                value = if (name == null) false to false else withContext(Dispatchers.IO) {
                    val skills = runCatching { GlobalContext.getOrNull()?.get<SkillManager>() }.getOrNull()
                        ?: return@withContext false to false
                    val skill = runCatching { skills.findSkill(name) }.getOrNull()
                    val builtin = skill?.builtin == true || runCatching {
                        skills.getBuiltinSkillsDir().listFiles().orEmpty().any { dir ->
                            runCatching {
                                SkillValidator.validate(dir.resolve("SKILL.md").readText()).getOrNull() == name
                            }.getOrDefault(false)
                        }
                    }.getOrDefault(false)
                    builtin to (skill?.builtin == false)
                }
            }
            FloatingApprovalLoadedExtras(
                runtimeContext = FloatingToolRuntimeContext(
                    skillOverridesBuiltin = overwriteState.first,
                    skillOverwritesExisting = overwriteState.second,
                ),
                skillOverridesBuiltin = overwriteState.first,
                skillOverwritesUser = overwriteState.second,
            )
        }

        else -> FloatingApprovalLoadedExtras()
    }
}

// ---------- Overlay-Safe Tool Summaries (Target + Key Preview) ----------

@Composable
private fun FloatingToolSummaryContent(
    tool: UIMessagePart.Tool,
    toolContext: ToolUIContext,
    parsedInput: ParsedFloatingToolInput,
    assessment: FloatingToolApprovalAssessment,
    settings: Settings,
    assistant: Assistant?,
    extras: FloatingApprovalLoadedExtras,
) {
    if (assessment.isAskUser) {
        FloatingAskUserSummary(parsedInput.asJsonObjectOrNull)
        return
    }
    if (assessment.isMalformedInput) {
        val renderer = remember(tool.toolName) { ToolUIRegistry.resolve(tool.toolName) }
        if (renderer.toolName.isEmpty() && renderer.hasSummary(toolContext)) {
            renderer.Summary(toolContext)
        }
        return
    }

    when (tool.toolName) {
        SettingsAgentToolNames.EXTENSION_FILES -> {
            ExtensionFilesSummary(
                context = toolContext,
                batch = extras.extensionFilesBatch,
                simulation = extras.extensionFilesSimulation,
            )
        }

        SettingsAgentToolNames.SETTINGS_ROLLBACK -> {
            FloatingSettingsRollbackSummary(
                args = parsedInput.asJsonObjectOrNull,
                meta = extras.snapshotMeta,
                loaded = extras.snapshotLoaded,
            )
        }

        SettingsAgentToolNames.ASSISTANT_DELETE -> {
            FloatingAssistantDeleteSummary(
                args = parsedInput.asJsonObjectOrNull,
                settings = settings,
                currentAssistant = assistant,
                impact = extras.assistantImpact,
            )
        }

        SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY,
        SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY,
        -> {
            FloatingLorebookSummary(
                toolName = tool.toolName,
                args = parsedInput.asJsonObjectOrNull,
                settings = settings,
                maxItems = 4,
            )
        }

        SettingsAgentToolNames.SKILL_WRITE, "save_skill" -> {
            FloatingSkillWriteSummary(
                args = parsedInput.asJsonObjectOrNull,
                overridesBuiltin = extras.skillOverridesBuiltin,
                overwritesUser = extras.skillOverwritesUser,
            )
        }

        MemoryToolNames.READ,
        MemoryToolNames.LIST,
        MemoryToolNames.WRITE,
        MemoryToolNames.STR_REPLACE,
        MemoryToolNames.APPEND,
        MemoryToolNames.DELETE,
        -> {
            FloatingMemorySummary(parsedInput.asJsonObjectOrNull)
        }

        "text_to_speech" -> {
            val text = parsedInput.asJsonObjectOrNull?.getStringContent("text")
                ?.let(::redactFreeTextSecrets)?.trim().orEmpty()
            if (text.isNotEmpty()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        "clipboard_tool" -> {
            val action = parsedInput.asJsonObjectOrNull?.getStringContent("action")
            val text = parsedInput.asJsonObjectOrNull?.getStringContent("text")
                ?.let(::redactFreeTextSecrets)?.trim().orEmpty()
            if (action == "write" && text.isNotEmpty()) {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (action == "read") {
                Text(
                    text = "请求读取当前系统剪贴板内容",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        "workspace_write_file" -> {
            val args = parsedInput.asJsonObjectOrNull
            val rawPath = args?.getStringContent("path")
            val safePath = rawPath?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
            val text = args?.getStringContent("text")?.let(::redactFreeTextSecrets)?.trim().orEmpty()
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ToolWorkspaceTargetLine(
                    workspaceName = args?.workspaceDisplayName(),
                    path = safePath,
                    isPending = true,
                )
                if (text.isNotEmpty()) {
                    val preview = remember(text) { text.lineSequence().take(4).joinToString("\n") }
                    FloatingRedactedCodeBlock(
                        code = preview,
                        language = languageOf(rawPath),
                        maxHeightDp = 96,
                    )
                }
            }
        }

        "eval_javascript" -> {
            val code = parsedInput.asJsonObjectOrNull?.getStringContent("code")
                ?.let(::redactFreeTextSecrets)?.trim().orEmpty()
            if (code.isNotEmpty()) {
                val preview = remember(code) { code.lineSequence().take(3).joinToString("\n") }
                FloatingRedactedCodeBlock(
                    code = preview,
                    language = "javascript",
                    maxHeightDp = 92,
                )
            }
        }

        else -> {
            val renderer = remember(tool.toolName) { ToolUIRegistry.resolve(tool.toolName) }
            if (renderer.hasSummary(toolContext)) {
                renderer.Summary(toolContext)
            } else {
                val redactedSummary = remember(tool.toolName, parsedInput) {
                    val safe = redactFloatingToolArguments(tool.toolName, parsedInput.asJsonElement)
                    (safe as? JsonObject)?.entries?.take(2)?.joinToString(" · ") { (k, v) ->
                        val vStr = v.jsonPrimitiveOrNull?.contentOrNull ?: v.toString()
                        "$k: ${vStr.replace('\n', ' ').take(48)}"
                    }.orEmpty()
                }
                if (redactedSummary.isNotEmpty()) {
                    Text(
                        text = redactedSummary,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private data class FloatingAskQuestion(val question: String, val optionCount: Int)

private fun parseAskUserQuestions(args: JsonObject?): List<FloatingAskQuestion> {
    val array = args?.get("questions") as? JsonArray ?: return emptyList()
    return array.mapNotNull { item ->
        val obj = item.jsonObjectOrNull ?: return@mapNotNull null
        val q = obj["question"]?.jsonPrimitiveOrNull?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(::redactFreeTextSecrets) ?: return@mapNotNull null
        val options = (obj["options"] as? JsonArray)?.size ?: 0
        FloatingAskQuestion(question = q, optionCount = options)
    }
}

@Composable
private fun FloatingAskUserSummary(args: JsonObject?) {
    val questions = remember(args) { parseAskUserQuestions(args) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (questions.isNotEmpty()) {
            questions.take(2).forEach { q ->
                Text(
                    text = q.question,
                    style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (questions.size > 2) {
                Text(
                    text = "另有 ${questions.size - 2} 个问题",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Text(
            text = "包含选项或文本输入，请回到应用主界面作答",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingSettingsRollbackSummary(
    args: JsonObject?,
    meta: SettingsSnapshotMeta?,
    loaded: Boolean,
) {
    val appContext = LocalContext.current.applicationContext
    val targetId = args?.getStringContent("snapshotId")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let(::redactFreeTextSecrets)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (targetId != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.ex_agent_target_snapshot),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                MonospaceChip(text = "#${targetId.take(8)}")
                if (meta != null && meta.changedPaths.isNotEmpty()) {
                    Text(
                        text = "含 ${meta.changedPaths.size} 处变更记录",
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        when {
            meta != null && meta.summary.isNotBlank() -> {
                Text(
                    text = formatSnapshotSummary(appContext, meta.summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            loaded && targetId != null -> {
                ToolErrorBanner("未在本地快照列表中找到 #$targetId，请核对后再确认。")
            }

            else -> {
                Text(
                    text = stringResource(R.string.ex_agent_backup_before_restore),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingAssistantDeleteSummary(
    args: JsonObject?,
    settings: Settings,
    currentAssistant: Assistant?,
    impact: Pair<Int, Int>?,
) {
    val selector = args?.getStringContent("assistant_id")?.trim()?.takeIf { it.isNotEmpty() }
    val reason = args?.getStringContent("reason")?.redactedLorebookText()?.takeIf { it.isNotBlank() }
    val target = remember(settings.assistants, selector) {
        selector?.let { runCatching { settings.assistants.resolveAgentAssistant(it) }.getOrNull() }
    }
    val targetName = target?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() }
        ?: selector?.redactedLorebookText()
    val isCurrentAssistant = target != null && currentAssistant?.id == target.id
    val isLastAssistant = target != null && settings.assistants.size <= 1

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        targetName?.let {
            ToolTargetLine(target = ToolTargetLabel(primary = it), maxLines = Int.MAX_VALUE)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val chipLabel = target?.id?.toString()?.take(8)
                ?: selector?.redactedLorebookText()?.takeUnless { it == targetName }
            chipLabel?.let { MonospaceChip(text = it) }
            impact?.let { (conversations, memories) ->
                val hasData = conversations > 0 || memories > 0
                StatusPill(
                    text = if (hasData) {
                        stringResource(R.string.ex_agent_assistant_delete_impact, conversations, memories)
                    } else {
                        stringResource(R.string.ex_agent_assistant_delete_no_data)
                    },
                    containerColor = if (hasData) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    contentColor = if (hasData) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    },
                )
            }
        }
        when {
            isCurrentAssistant -> ToolErrorBanner(stringResource(R.string.ex_agent_assistant_delete_current_blocked))
            isLastAssistant -> ToolErrorBanner(stringResource(R.string.ex_agent_assistant_delete_last_blocked))
            else -> Text(
                text = stringResource(R.string.ex_agent_assistant_delete_warning),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (reason != null) {
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FloatingLorebookSummary(
    toolName: String,
    args: JsonObject?,
    settings: Settings,
    maxItems: Int,
) {
    val safeArgs = remember(toolName, args) {
        args?.let { redactFloatingToolArguments(toolName, it).jsonObjectOrNull }
    } ?: return
    val bookSelector = safeArgs.getStringContent("lorebook_id")
    val book = remember(settings.lorebooks, bookSelector) {
        bookSelector?.let { runCatching { settings.lorebooks.resolveAgentLorebook(it) }.getOrNull() }
    }
    val bookLabel = book?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() } ?: bookSelector
    val entrySelector = safeArgs.getStringContent("entry_id")
    val targets = remember(entrySelector, safeArgs) {
        if (entrySelector != null) listOf(entrySelector)
        else (safeArgs["entry_ids"] as? JsonArray).orEmpty().mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        bookLabel?.let {
            ToolTargetLine(target = ToolTargetLabel(primary = it), maxLines = 2)
        }
        targets.take(maxItems).forEach { selector ->
            val entry = remember(book, selector) {
                runCatching { book?.entries?.resolveAgentEntry(selector) }.getOrNull()
            }
            Text(
                text = entry?.name?.redactedLorebookText()?.takeIf { it.isNotBlank() } ?: selector,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (targets.size > maxItems) {
            Text(
                text = stringResource(R.string.ex_agent_lorebook_more_entries, targets.size - maxItems),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (toolName == SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY) {
            val unnamed = stringResource(R.string.prompt_page_unnamed_entry)
            val newName = safeArgs.getStringContent("name")?.ifBlank { unnamed }
            if (entrySelector == null) {
                Text(
                    text = stringResource(R.string.ex_agent_lorebook_add_entry, newName ?: unnamed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            } else if (newName != null) {
                Text(
                    text = stringResource(R.string.ex_agent_lorebook_rename_entry, newName),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        val fieldLabels = mapOf(
            "name" to stringResource(R.string.prompt_page_name),
            "content" to stringResource(R.string.prompt_page_injection_content),
            "keywords" to stringResource(R.string.prompt_page_keywords_label),
            "enabled" to stringResource(R.string.prompt_page_enabled),
            "constant_active" to stringResource(R.string.prompt_page_constant_active),
            "position" to stringResource(R.string.prompt_page_injection_position),
            "depth" to stringResource(R.string.prompt_page_inject_depth),
            "priority" to stringResource(R.string.prompt_page_priority_label),
            "scan_depth" to stringResource(R.string.prompt_page_scan_depth),
            "use_regex" to stringResource(R.string.prompt_page_use_regex),
            "case_sensitive" to stringResource(R.string.prompt_page_case_sensitive),
        )
        val fields = fieldLabels.filterKeys { it in safeArgs }
        if (fields.isNotEmpty()) {
            val sep = stringResource(R.string.ex_agent_lorebook_field_separator)
            val descriptions = fields.map { (key, label) ->
                when (safeArgs[key]?.jsonPrimitiveOrNull?.booleanOrNull) {
                    true -> stringResource(R.string.ex_agent_lorebook_field_on, label)
                    false -> stringResource(R.string.ex_agent_lorebook_field_off, label)
                    null -> label
                }
            }
            Text(
                text = descriptions.joinToString(sep),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        safeArgs.getStringContent("reason")?.takeIf { it.isNotBlank() }?.let { reason ->
            Text(
                text = reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FloatingSkillWriteSummary(
    args: JsonObject?,
    overridesBuiltin: Boolean,
    overwritesUser: Boolean,
) {
    val name = args?.getStringContent("name")?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val relativePath = args?.getStringContent("relativePath")?.trim()?.takeIf { it.isNotEmpty() }
        ?.let(::redactFreeTextSecrets) ?: "SKILL.md"
    val contentLen = args?.getStringContent("content")?.length
    val pathChip = name?.let { "$it / $relativePath" }

    if (pathChip == null && contentLen == null && !overridesBuiltin && !overwritesUser) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        pathChip?.let { MonospaceChip(text = it) }
        contentLen?.let { len ->
            Text(
                text = stringResource(R.string.ex_agent_character_count, len),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (overridesBuiltin) {
            StatusPill(
                text = stringResource(R.string.ex_agent_override_builtin_skill),
                containerColor = MaterialTheme.semanticColors.warning.container,
                contentColor = MaterialTheme.semanticColors.warning.foreground,
            )
        }
        if (overwritesUser) {
            StatusPill(
                text = stringResource(R.string.ex_agent_overwrite_user_skill),
                containerColor = MaterialTheme.semanticColors.warning.container,
                contentColor = MaterialTheme.semanticColors.warning.foreground,
            )
        }
    }
}

@Composable
private fun FloatingMemorySummary(args: JsonObject?) {
    val paths = remember(args) {
        when (val p = args?.get("path")) {
            is JsonArray -> p.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.let(::redactFreeTextSecrets) }
            else -> listOfNotNull(p?.jsonPrimitiveOrNull?.contentOrNull?.let(::redactFreeTextSecrets))
        }
    }
    if (paths.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        paths.take(4).forEach { path ->
            ToolTargetLine(target = ToolTargetLabel(primary = path, monospacePrimary = true), maxLines = 2)
        }
        if (paths.size > 4) {
            Text(
                text = "+${paths.size - 4}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------- Overlay-Safe Expanded Full Details & Diffs ----------

@Composable
private fun FloatingToolExpandedDetails(
    requestKey: PendingRequestKey,
    tool: UIMessagePart.Tool,
    toolContext: ToolUIContext,
    parsedInput: ParsedFloatingToolInput,
    settings: Settings,
    extras: FloatingApprovalLoadedExtras,
) {
    val args = parsedInput.asJsonObjectOrNull

    when (tool.toolName) {
        SettingsAgentToolNames.SETTINGS_PATCH -> {
            SettingsPatchRequest(context = toolContext, maxItems = Int.MAX_VALUE, inline = false)
            args?.getStringContent("reason")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }?.let { reason ->
                Text(
                    text = "变更说明：$reason",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val hasExtendedPatchValues = remember(args) {
                val ops = args?.get("operations") as? JsonArray ?: return@remember false
                ops.any { item ->
                    val v = item.jsonObjectOrNull?.get("value") ?: return@any false
                    v is JsonObject || v is JsonArray || v.toString().length > 120
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = hasExtendedPatchValues,
            )
        }

        SettingsAgentToolNames.SETTINGS_EDIT -> {
            val rawPath = args?.getStringContent("path")
            if (rawPath != null && isSensitiveSettingsPath(rawPath)) {
                Text(
                    text = "该路径属于敏感设置，悬浮窗不展示具体编辑文本，请回应用查看。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val parsedEdits = remember(toolContext) { parseAgentTextEdits(toolContext) }
                FloatingAgentTextEditDiffList(
                    requestKey = requestKey,
                    toolCallId = tool.toolCallId,
                    parsed = parsedEdits,
                )
                args?.getStringContent("reason")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }?.let { reason ->
                    Text(
                        text = "变更说明：$reason",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = false,
            )
        }

        SettingsAgentToolNames.EXTENSION_EDIT -> {
            val simReport = (extras.extensionEditSimulation as? ExtensionApprovalSimulation.Ready)?.report
            val parsedEdits = remember(toolContext, simReport) {
                applySimulatedEditMatchOffsets(parseAgentTextEdits(toolContext), simReport)
            }
            if (extras.extensionEditSimulation is ExtensionApprovalSimulation.Loading ||
                extras.extensionEditSimulation is ExtensionApprovalSimulation.Failed
            ) {
                ExtensionSimulationBanner(simulation = extras.extensionEditSimulation, compact = false)
            }
            FloatingAgentTextEditDiffList(
                requestKey = requestKey,
                toolCallId = tool.toolCallId,
                parsed = parsedEdits,
            )
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = false,
            )
        }

        SettingsAgentToolNames.EXTENSION_FILES -> {
            val batch = extras.extensionFilesBatch
            val simulation = extras.extensionFilesSimulation
            if (simulation is ExtensionApprovalSimulation.Loading || simulation is ExtensionApprovalSimulation.Failed) {
                ExtensionSimulationBanner(simulation = simulation, compact = false)
            }
            if (batch != null) {
                ExtensionProjectDetailCard(batch = batch)
                batch.grants?.let { grants ->
                    ExtensionGrantsSection(grants = grants, showEmptyDeclaration = true, compact = false)
                }
                batch.hostPermissionRisk?.let { risk ->
                    HostPermissionRiskBanner(risk = risk, compact = false)
                }
                if (batch.operations.isNotEmpty()) {
                    val expandableIndices = remember(batch.operations) {
                        batch.operations.filter { it.hasExpandableDiff }.map { it.index }
                    }
                    var expandedOps by remember(requestKey, expandableIndices) {
                        mutableStateOf(expandableIndices.take(2).toSet())
                    }
                    val dependencyInspections = rememberDependencySourceInspections(
                        toolCallId = tool.toolCallId,
                        batch = batch,
                    )
                    if (expandableIndices.size > 1) {
                        val allExpanded = expandableIndices.all { it in expandedOps }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "项目变更（共 ${batch.operations.size} 项）",
                                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            TextButton(
                                onClick = {
                                    expandedOps = if (allExpanded) emptySet() else expandableIndices.toSet()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = stringResource(
                                        if (allExpanded) R.string.ex_agent_edit_collapse_all else R.string.ex_agent_edit_expand_all,
                                    ),
                                )
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        batch.operations.fastForEachIndexed { pos, op ->
                            val isExpanded = op.index in expandedOps
                            // 浮层内不传 onOpenDependencyFile，避免依赖 Activity BackHandler 或打开次级 Sheet。
                            ExtensionFileOpDetailCard(
                                toolCallId = tool.toolCallId,
                                op = op,
                                showIndex = batch.operations.size > 1,
                                shape = cardGroupItemShape(index = pos, count = batch.operations.size),
                                expanded = isExpanded,
                                onToggle = {
                                    expandedOps = if (isExpanded) expandedOps - op.index else expandedOps + op.index
                                },
                                dependencyInspection = dependencyInspections[op.index],
                                onOpenDependencyFile = null,
                            )
                        }
                    }
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = batch == null,
            )
        }

        SettingsAgentToolNames.EXTENSION_UPSERT -> {
            val parsed = remember(args) { args?.let { runCatching { parseExtensionUpsert(it) }.getOrNull() } }
            val existing = extras.installedExtension
            if (parsed?.source != null) {
                val safeNewSource = remember(parsed.source) { redactFreeTextSecrets(parsed.source) }
                val safeOldSource = remember(existing?.scriptSource) {
                    existing?.scriptSource?.let(::redactFreeTextSecrets)
                }
                if (safeOldSource != null && safeOldSource != safeNewSource) {
                    Text(
                        text = "脚本源码变更对比（已脱敏）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FloatingAsyncTextDiff(
                        cacheKey = "${tool.toolCallId}:ext_upsert",
                        before = safeOldSource,
                        after = safeNewSource,
                    )
                } else {
                    val bounded = remember(safeNewSource) { truncateFloatingPreviewText(safeNewSource) }
                    Text(
                        text = "脚本源码（已脱敏，共 ${bounded.totalChars} 字符）",
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FloatingRedactedCodeBlock(
                        code = bounded.text,
                        language = "javascript",
                        truncatedNote = if (bounded.truncated) {
                            "源码较长已节选前 ${bounded.text.length} 字符，完整代码请回应用查看。"
                        } else null,
                    )
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = parsed?.source == null,
            )
        }

        SettingsAgentToolNames.SKILL_EDIT -> {
            val parsedEdits = remember(toolContext) { parseAgentTextEdits(toolContext) }
            FloatingAgentTextEditDiffList(
                requestKey = requestKey,
                toolCallId = tool.toolCallId,
                parsed = parsedEdits,
            )
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = false,
            )
        }

        SettingsAgentToolNames.SKILL_WRITE, "save_skill" -> {
            val content = args?.getStringContent("content")?.let(::redactFreeTextSecrets).orEmpty()
            val bounded = remember(content) { truncateFloatingPreviewText(content) }
            if (bounded.text.isNotEmpty()) {
                FloatingRedactedCodeBlock(
                    code = bounded.text,
                    language = "markdown",
                    truncatedNote = if (bounded.truncated) {
                        "内容较长已节选前 ${bounded.text.length} 字符，完整内容请回应用查看。"
                    } else null,
                )
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = bounded.text.isEmpty(),
            )
        }

        SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY -> {
            val safeArgs = remember(tool.toolName, args) {
                args?.let { redactFloatingToolArguments(tool.toolName, it).jsonObjectOrNull }
            }
            val bookSelector = safeArgs?.getStringContent("lorebook_id")
            val entrySelector = safeArgs?.getStringContent("entry_id")
            val existingEntry = remember(settings.lorebooks, bookSelector, entrySelector) {
                if (bookSelector == null || entrySelector == null) return@remember null
                val book = runCatching { settings.lorebooks.resolveAgentLorebook(bookSelector) }.getOrNull()
                runCatching { book?.entries?.resolveAgentEntry(entrySelector) }.getOrNull()
            }
            val newContent = safeArgs?.getStringContent("content")
            val oldContent = remember(existingEntry?.content) {
                existingEntry?.content?.let(::redactFreeTextSecrets)
            }
            if (newContent != null) {
                if (oldContent != null && oldContent != newContent) {
                    Text(
                        text = "条目正文对比（已脱敏）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FloatingAsyncTextDiff(
                        cacheKey = "${tool.toolCallId}:lorebook",
                        before = oldContent,
                        after = newContent,
                    )
                } else {
                    val bounded = remember(newContent) { truncateFloatingPreviewText(newContent) }
                    FloatingRedactedCodeBlock(
                        code = bounded.text,
                        language = "markdown",
                        truncatedNote = if (bounded.truncated) {
                            "条目正文较长已节选前 ${bounded.text.length} 字符，完整内容请回应用查看。"
                        } else null,
                    )
                }
            }
            val keywords = (safeArgs?.get("keywords") as? JsonArray).orEmpty()
                .mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
            if (keywords.isNotEmpty()) {
                Text(
                    text = "关键词：${keywords.joinToString("、")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = newContent == null,
            )
        }

        SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY -> {
            FloatingLorebookSummary(
                toolName = tool.toolName,
                args = args,
                settings = settings,
                maxItems = Int.MAX_VALUE,
            )
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = false,
            )
        }

        "workspace_shell" -> {
            val workspaceName = args?.workspaceDisplayName()
            val cwd = args?.getStringContent("cwd")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
            val description = args?.getStringContent("description")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
            val command = args?.getStringContent("command")?.let(::redactFreeTextSecrets).orEmpty()
            val background = args?.get("background")?.jsonPrimitiveOrNull?.booleanOrNull == true
            val timeoutSec = args?.get("timeout")?.jsonPrimitiveOrNull?.intOrNull
            val meta = buildList {
                workspaceName?.let { add("工作区：$it") }
                cwd?.let { add("目录：$it") }
                if (background) add("后台运行")
                timeoutSec?.let { add("超时 ${it}s") }
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            val bounded = remember(command) { truncateFloatingPreviewText(command) }
            if (bounded.text.isNotEmpty()) {
                FloatingRedactedCodeBlock(
                    code = bounded.text,
                    language = "bash",
                    truncatedNote = if (bounded.truncated) {
                        "命令较长已节选前 ${bounded.text.length} 字符，完整命令请回应用查看。"
                    } else null,
                )
            }
        }

        "workspace_edit_file" -> {
            val workspaceName = args?.workspaceDisplayName()
            val path = args?.getStringContent("path")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
            val oldText = args?.getStringContent("old_text")?.let(::redactFreeTextSecrets)
            val newText = args?.getStringContent("new_text")?.let(::redactFreeTextSecrets)
            ToolWorkspaceTargetLine(workspaceName = workspaceName, path = path, isPending = true)
            if (oldText != null && newText != null) {
                FloatingAsyncTextDiff(
                    cacheKey = "${tool.toolCallId}:ws_edit",
                    before = oldText.ifEmpty { null },
                    after = newText.ifEmpty { null },
                )
            } else {
                FloatingCollapsibleRedactedArgs(
                    requestKey = requestKey,
                    toolName = tool.toolName,
                    arguments = parsedInput.asJsonElement,
                    defaultExpanded = true,
                )
            }
        }

        "workspace_write_file" -> {
            val workspaceName = args?.workspaceDisplayName()
            val rawPath = args?.getStringContent("path")
            val safePath = rawPath?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
            val content = args?.getStringContent("text")?.let(::redactFreeTextSecrets).orEmpty()
            ToolWorkspaceTargetLine(workspaceName = workspaceName, path = safePath, isPending = true)
            val bounded = remember(content) { truncateFloatingPreviewText(content) }
            FloatingRedactedCodeBlock(
                code = bounded.text.ifEmpty { "(空文件)" },
                language = languageOf(rawPath),
                truncatedNote = if (bounded.truncated) {
                    "文件内容较长已节选前 ${bounded.text.length} 字符，完整内容请回应用查看。"
                } else null,
            )
        }

        "calendar_create" -> {
            val safeArgs = remember(tool.toolName, args) {
                args?.let { redactFloatingToolArguments(tool.toolName, it).jsonObjectOrNull }
            }
            val rows = remember(safeArgs) {
                listOfNotNull(
                    safeArgs?.getStringContent("title")?.let { "标题" to it },
                    safeArgs?.getStringContent("start_time")?.let { "开始" to it },
                    safeArgs?.getStringContent("end_time")?.let { "结束" to it },
                    safeArgs?.getStringContent("location")?.takeIf { it.isNotBlank() }?.let { "地点" to it },
                    safeArgs?.getStringContent("description")?.takeIf { it.isNotBlank() }?.let { "备注" to it },
                )
            }
            if (rows.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    rows.forEach { (label, value) ->
                        Text(
                            text = "$label：$value",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            } else {
                FloatingCollapsibleRedactedArgs(
                    requestKey = requestKey,
                    toolName = tool.toolName,
                    arguments = parsedInput.asJsonElement,
                    defaultExpanded = true,
                )
            }
        }

        "eval_javascript" -> {
            val code = args?.getStringContent("code")?.let(::redactFreeTextSecrets).orEmpty()
            val bounded = remember(code) { truncateFloatingPreviewText(code) }
            FloatingRedactedCodeBlock(
                code = bounded.text,
                language = "javascript",
                truncatedNote = if (bounded.truncated) {
                    "代码较长已节选前 ${bounded.text.length} 字符，完整代码请回应用查看。"
                } else null,
            )
        }

        SettingsAgentToolNames.SETTINGS_ROLLBACK -> {
            val meta = extras.snapshotMeta
            if (meta != null && meta.changedPaths.isNotEmpty()) {
                val safePaths = remember(meta.changedPaths) {
                    meta.changedPaths.take(12).map { path ->
                        if (isSensitiveSettingsPath(path)) "[敏感路径已隐藏]" else redactFreeTextSecrets(path)
                    }
                }
                Text(
                    text = "快照记录路径（共 ${meta.changedPaths.size} 项）：",
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    safePaths.forEach { p ->
                        Text(
                            text = p,
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (meta.changedPaths.size > safePaths.size) {
                        Text(
                            text = "… 另有 ${meta.changedPaths.size - safePaths.size} 项",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = true,
            )
        }

        else -> {
            if (tool.toolName.startsWith("ext__")) {
                extras.installedExtension?.let { ext ->
                    val domains = ext.manifest.permissions.allowedDomains
                    val meta = buildList {
                        add(if (ext.manifest.moduleMode == ExtensionModuleMode.ESM) "ESM" else "Classic")
                        if (ext.manifest.permissions.kv) add("KV 存储")
                        if (domains.isNotEmpty()) add("网络：${domains.joinToString(", ")}")
                    }.joinToString(" · ")
                    if (meta.isNotEmpty()) {
                        Text(
                            text = "扩展权限：$meta",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            FloatingCollapsibleRedactedArgs(
                requestKey = requestKey,
                toolName = tool.toolName,
                arguments = parsedInput.asJsonElement,
                defaultExpanded = true,
            )
        }
    }
}

@Composable
private fun FloatingAgentTextEditDiffList(
    requestKey: PendingRequestKey,
    toolCallId: String,
    parsed: ParsedAgentTextEdits?,
) {
    if (parsed == null || parsed.edits.isEmpty()) {
        Text(
            text = stringResource(R.string.ex_agent_edit_preview_unavailable),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val expandableIndices = remember(parsed.edits) {
        parsed.edits.filter { it.kind != EditHunkKind.NO_OP }.map { it.index }
    }
    var expandedIndices by remember(requestKey, expandableIndices) {
        mutableStateOf(expandableIndices.take(MAX_INLINE_PREVIEW_DIFF_HUNKS).toSet())
    }

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (parsed.edits.size > MAX_INLINE_PREVIEW_DIFF_HUNKS && expandableIndices.isNotEmpty()) {
            val allExpanded = expandableIndices.all { it in expandedIndices }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.ex_agent_edit_hunk_count, parsed.edits.size),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.primary,
                )
                TextButton(
                    onClick = {
                        expandedIndices = if (allExpanded) emptySet() else expandableIndices.toSet()
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (allExpanded) R.string.ex_agent_edit_collapse_all else R.string.ex_agent_edit_expand_all,
                        ),
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            parsed.edits.fastForEachIndexed { pos, hunk: AgentEditHunk ->
                val isExpanded = hunk.index in expandedIndices
                PreviewEditHunkCard(
                    toolCallId = toolCallId,
                    hunk = hunk,
                    showIndex = parsed.edits.size > 1,
                    shape = cardGroupItemShape(index = pos, count = parsed.edits.size),
                    expanded = isExpanded,
                    onToggle = {
                        expandedIndices = if (isExpanded) expandedIndices - hunk.index else expandedIndices + hunk.index
                    },
                )
            }
        }
    }
}

private sealed interface FloatingDiffState {
    data object Loading : FloatingDiffState
    data class Ready(val document: TextDiffDocument?) : FloatingDiffState
}

@Composable
private fun FloatingAsyncTextDiff(
    cacheKey: String,
    before: String?,
    after: String?,
) {
    val diffState = rememberDiffCalculation(
        input = before to after,
        fastSync = isFastSyncDiff(before, after),
    ) { (oldText, newText) ->
        FloatingDiffState.Ready(buildExpandableTextDiff(oldText, newText))
    } ?: FloatingDiffState.Loading

    var expandedContextIds by remember(cacheKey, before, after) {
        mutableStateOf(emptySet<Int>())
    }

    when (diffState) {
        FloatingDiffState.Loading -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DotLoading(size = 8.dp)
                Text(
                    text = "正在生成对比…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is FloatingDiffState.Ready -> {
            val doc = diffState.document
            if (doc != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!doc.hasApproximateChanges) {
                        DiffStatsRow(additions = doc.additions, deletions = doc.deletions)
                    }
                    val rows = remember(doc, expandedContextIds) {
                        doc.toDisplayRows(expandedContextIds)
                    }
                    ExpandableDiffView(
                        rows = rows,
                        onExpandContext = { contextId -> expandedContextIds = expandedContextIds + contextId },
                        modifier = Modifier.fillMaxWidth(),
                        softWrap = true,
                    )
                    if (expandedContextIds.isNotEmpty()) {
                        Text(
                            text = "收起未变更上下文",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.End)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { expandedContextIds = emptySet() }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.ex_agent_edit_no_visual_diff),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun FloatingCollapsibleRedactedArgs(
    requestKey: PendingRequestKey,
    toolName: String,
    arguments: kotlinx.serialization.json.JsonElement,
    defaultExpanded: Boolean,
) {
    var expanded by remember(requestKey, defaultExpanded) { mutableStateOf(defaultExpanded) }
    val colors = MaterialTheme.colorScheme

    if (defaultExpanded) {
        val bounded = remember(toolName, arguments) {
            formatFloatingRedactedJson(toolName, arguments)
        }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Code,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.ex_agent_redacted_arguments),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            FloatingRedactedCodeBlock(
                code = bounded.text,
                language = "json",
                truncatedNote = if (bounded.truncated) {
                    "参数较长已节选前 ${bounded.text.length} 字符，完整参数请回应用查看。"
                } else null,
            )
        }
        return
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = colors.surfaceContainer,
        contentColor = colors.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Code,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariant,
                )
                Text(
                    text = stringResource(R.string.ex_agent_redacted_arguments),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurface,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            if (expanded) {
                val bounded = remember(toolName, arguments) {
                    formatFloatingRedactedJson(toolName, arguments)
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 8.dp, bottom = 8.dp),
                ) {
                    FloatingRedactedCodeBlock(
                        code = bounded.text,
                        language = "json",
                        truncatedNote = if (bounded.truncated) {
                            "参数较长已节选前 ${bounded.text.length} 字符，完整参数请回应用查看。"
                        } else null,
                    )
                }
            }
        }
    }
}

/**
 * 悬浮窗专用的安全代码/文本预览块：
 * - 不使用 HighlightCodeBlock（其内部依赖 rememberLauncherForActivityResult、LocalNavController、WebView，在无 Activity 浮层会崩溃）；
 * - 全部语法着色从当前 MaterialTheme.colorScheme 与 MaterialTheme.semanticColors 动态派生，绝不使用固定颜色；
 * - 固定最大高度内可垂直滚动，防止超长内容把操作按钮顶出视口。
 */
@Composable
private fun FloatingRedactedCodeBlock(
    code: String,
    language: String,
    maxHeightDp: Int = MAX_FLOATING_CODE_BLOCK_HEIGHT_DP,
    truncatedNote: String? = null,
) {
    val palette = rememberThemeCodePalette()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .heightIn(max = maxHeightDp.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            CodeHighlightText(
                code = code,
                language = language,
                colors = palette,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                softWrap = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        if (truncatedNote != null) {
            Text(
                text = truncatedNote,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun rememberThemeCodePalette(): HighlightTextColorPalette {
    val scheme = MaterialTheme.colorScheme
    val semantic = MaterialTheme.semanticColors
    return remember(scheme, semantic) {
        HighlightTextColorPalette(
            keyword = scheme.primary,
            string = semantic.success.foreground,
            number = semantic.warning.foreground,
            comment = scheme.onSurfaceVariant,
            function = semantic.info.foreground,
            operator = scheme.onSurfaceVariant,
            punctuation = scheme.onSurfaceVariant,
            className = scheme.tertiary,
            property = scheme.secondary,
            boolean = semantic.warning.foreground,
            variable = scheme.secondary,
            tag = scheme.tertiary,
            attrName = scheme.secondary,
            attrValue = semantic.success.foreground,
            fallback = scheme.onSurface,
        )
    }
}
