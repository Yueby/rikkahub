package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.ui.DiffMetadata
import me.rerere.ai.ui.DocumentMetadata
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.ai.ui.metadataAs
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.rikkahub.ui.components.richtext.CodeHighlightText
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ComputerTerminal01
import me.rerere.hugeicons.stroke.FileAdd
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.FileView
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.tools.READ_DOCUMENT_TOOL
import me.rerere.rikkahub.data.ai.tools.workspaceNameOfLabel
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.enhancement.settingsagent.CollapsibleRawCallDetails
import me.rerere.rikkahub.enhancement.settingsagent.CompactDiffLines
import me.rerere.rikkahub.enhancement.settingsagent.DiffStatsRow
import me.rerere.rikkahub.enhancement.settingsagent.StatusPill
import me.rerere.rikkahub.enhancement.settingsagent.InlineDiffPreview
import me.rerere.rikkahub.enhancement.settingsagent.ToolErrorBanner
import me.rerere.rikkahub.enhancement.settingsagent.buildExpandableTextDiff
import me.rerere.rikkahub.enhancement.settingsagent.extractCompactDiffFromUnifiedDiff
import me.rerere.rikkahub.enhancement.settingsagent.extractCompactDiffLines
import me.rerere.rikkahub.enhancement.settingsagent.extractCompactFileName
import me.rerere.rikkahub.enhancement.settingsagent.isFastSyncDiff
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.enhancement.settingsagent.rememberDiffCalculation
import me.rerere.rikkahub.service.BackgroundShellManager
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.ui.components.ai.BackgroundTaskLog
import me.rerere.rikkahub.ui.components.richtext.HighlightCodeBlock
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.generateUnifiedDiff
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.richtext.DiffStats
import me.rerere.ui.richtext.DiffView
import me.rerere.ui.richtext.parseDiffStats
import me.rerere.ui.theme.semanticColors
import org.koin.compose.koinInject

internal fun JsonElement.workspaceDisplayName(): String? = getStringContent("workspace")
    ?.takeIf { it.isNotBlank() }
    ?.let(::workspaceNameOfLabel)
    ?.let(::redactFreeTextSecrets)

internal fun JsonElement.workspaceContextScope(): ToolContextScope.Workspace? {
    val raw = getStringContent("workspace")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val displayName = redactFreeTextSecrets(workspaceNameOfLabel(raw)).takeIf { it.isNotBlank() } ?: return null
    return ToolContextScope.Workspace(key = raw, displayName = displayName)
}

/** 放在最前面: 标题过长会省略末尾, 而审批时必须看得到要在哪个工作区执行 */
internal fun ToolUIContext.withWorkspaceName(
    title: String,
    inheritedContext: ToolContextScope? = null,
): String {
    val scope = arguments.workspaceContextScope() ?: return title
    if (inheritedContext == scope) return title
    return "${scope.displayName} · $title"
}

internal data class WorkspaceToolFailure(
    val message: String?,
    val code: String?,
    val imageArch: String?,
    val requiredArch: String?,
    val isDenied: Boolean,
    val hasExplicitError: Boolean,
)

internal fun workspaceToolFailure(context: ToolUIContext): WorkspaceToolFailure? {
    val deniedState = context.tool.approvalState as? ToolApprovalState.Denied
    val obj = context.content?.jsonObjectOrNull
    val errorElement = obj?.get("error")?.takeUnless { it is JsonNull }
    if (deniedState == null && errorElement == null) return null

    val explicitMessage = when (errorElement) {
        is JsonPrimitive -> errorElement.content.trim().takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
        is JsonObject -> errorElement.getStringContent("message")?.trim()?.takeIf { it.isNotEmpty() }
            ?.let(::redactFreeTextSecrets)
            ?: redactFreeTextSecrets(errorElement.toString())
        null -> null
        else -> redactFreeTextSecrets(errorElement.toString())
    }
    val deniedReason = deniedState?.reason?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val code = obj?.getStringContent("code")?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val imageArch = obj?.getStringContent("imageArch")?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val requiredArch = obj?.getStringContent("requiredArch")?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)

    return WorkspaceToolFailure(
        message = explicitMessage ?: deniedReason,
        code = code,
        imageArch = imageArch,
        requiredArch = requiredArch,
        isDenied = deniedState != null,
        hasExplicitError = errorElement != null,
    )
}

@Composable
private fun workspaceFailureHeadline(failure: WorkspaceToolFailure, defaultActionFailed: String): String = when {
    failure.isDenied -> stringResource(R.string.chat_message_tool_denied)
    failure.code == "rootfs_architecture_mismatch" -> defaultActionFailed
    failure.code == "tool_execution_failed" -> "工作区工具执行失败，操作未完成"
    failure.code == "invalid_arguments" -> "工具参数无效，操作未完成"
    else -> defaultActionFailed
}

@Composable
private fun workspaceFailureDetail(failure: WorkspaceToolFailure): String? = when {
    failure.code == "rootfs_architecture_mismatch" &&
        failure.imageArch != null &&
        failure.requiredArch != null ->
        stringResource(R.string.workspace_rootfs_architecture_mismatch, failure.imageArch, failure.requiredArch)

    else -> failure.message?.takeIf { it.isNotBlank() }
}

@Composable
private fun WorkspaceInlineFailureSummary(
    failure: WorkspaceToolFailure,
    defaultActionFailed: String,
) {
    if (!failure.hasExplicitError) return
    val headline = workspaceFailureHeadline(failure, defaultActionFailed)
    val detail = workspaceFailureDetail(failure)
    ToolErrorBanner(detail ?: headline)
}

@Composable
private fun WorkspaceToolFailurePreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    failure: WorkspaceToolFailure,
    defaultActionFailed: String,
) {
    val workspaceName = context.arguments.workspaceDisplayName()
    val path = context.arguments.getStringContent("path")?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
    val headline = workspaceFailureHeadline(failure, defaultActionFailed)
    val detail = workspaceFailureDetail(failure)
    var showRawDetails by remember(context.tool.toolCallId) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToolDetailHeader(
            renderer = renderer,
            context = context,
            title = renderer.title(context),
            showToolName = false,
        )

        ToolWorkspaceTargetLine(
            workspaceName = workspaceName,
            path = path,
            isPending = true,
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert02,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }

        CollapsibleRawCallDetails(
            context = context,
            expanded = showRawDetails,
            onToggle = { showRawDetails = !showRawDetails },
        )
    }
}

/**
 * 工作空间编辑文件: 摘要显示增删统计与精简 diff, 详情为完整 diff view
 */
object EditFileToolUI : ToolUIRenderer {
    override val toolName: String = "workspace_edit_file"

    override val genericTitleRes: Int = R.string.tool_ui_edit_file_default

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        context.arguments.workspaceContextScope()

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    private fun pathOf(context: ToolUIContext): String? =
        (context.arguments.getStringContent("path") ?: context.content.getStringContent("path"))
            ?.let(::redactFreeTextSecrets)
            ?.takeIf { it.isNotBlank() }

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val action = context.withWorkspaceName(stringResource(genericTitleRes))
        val count = replacements(context)
        return if (count != null) {
            "$action · ${stringResource(R.string.ex_agent_edit_hunk_count, count)}"
        } else {
            action
        }
    }

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        if (workspaceToolFailure(context) != null) return null
        val rawPath = context.arguments.getStringContent("path") ?: context.content.getStringContent("path")
        val preview = rememberSummaryDiff(context)?.preview
        return ToolCompactEditPreview(
            target = extractCompactFileName(rawPath),
            removedLine = preview?.removedLine,
            addedLine = preview?.addedLine,
        ).takeUnless { it.isEmpty }
    }

    private data class SummaryDiff(val stats: DiffStats, val preview: CompactDiffLines?)

    private fun recordedDiff(context: ToolUIContext): String? =
        context.tool.output.firstOrNull()?.metadataAs<DiffMetadata>()?.diff

    @Composable
    private fun rememberSummaryDiff(context: ToolUIContext): SummaryDiff? {
        if (context.tool.isExecuted) {
            val diff = remember(context.tool.output) { recordedDiff(context) } ?: return null
            return rememberDiffCalculation(diff, isFastSyncDiff(diff, null)) {
                SummaryDiff(parseDiffStats(it), extractCompactDiffFromUnifiedDiff(it))
            }
        }
        val oldText = context.arguments.getStringContent("old_text") ?: return null
        val newText = context.arguments.getStringContent("new_text") ?: return null
        return rememberDiffCalculation(oldText to newText, isFastSyncDiff(oldText, newText)) { (old, new) ->
            buildExpandableTextDiff(old.ifEmpty { null }, new.ifEmpty { null })?.let { document ->
                if (document.hasApproximateChanges) null else SummaryDiff(
                    DiffStats(document.additions, document.deletions),
                    extractCompactDiffLines(document),
                )
            }
        }
    }

    /**
     * 执行后读取输出部件 metadata 中的全文件 diff;
     * 未执行 (如等待审批) 时基于入参的 old_text/new_text 片段生成预览 diff
     */
    private fun diffOf(context: ToolUIContext): String? {
        if (workspaceToolFailure(context) != null) return null
        if (context.tool.isExecuted) {
            return recordedDiff(context)
        }
        val path = context.arguments.getStringContent("path") ?: return null
        val oldText = context.arguments.getStringContent("old_text") ?: return null
        val newText = context.arguments.getStringContent("new_text") ?: return null
        return generateUnifiedDiff(oldText, newText, path)
    }

    private fun replacements(context: ToolUIContext): Int? =
        context.content?.jsonObjectOrNull?.get("replacements")?.jsonPrimitiveOrNull
            ?.intOrNull?.takeIf { it >= 0 }

    override fun hasSummary(context: ToolUIContext): Boolean {
        val failure = workspaceToolFailure(context)
        if (failure != null) {
            return failure.hasExplicitError || pathOf(context) != null || context.arguments.workspaceDisplayName() != null
        }
        return pathOf(context) != null ||
            context.arguments.workspaceDisplayName() != null ||
            (replacements(context)?.let { it > 1 } == true) ||
            context.tool.isExecuted && recordedDiff(context) != null
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        ToolWorkspaceTargetLine(
            workspaceName = context.arguments.workspaceDisplayName(),
            path = pathOf(context),
            isPending = context.tool.isPending,
        )
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceInlineFailureSummary(failure = failure, defaultActionFailed = "编辑文件未完成")
            return
        }
        val diff = rememberSummaryDiff(context)
        if (diff == null) {
            replacements(context)?.takeIf { it > 1 }?.let { count ->
                Text(
                    text = stringResource(R.string.ex_agent_edit_hunk_count, count),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            return
        }
        val shownRemoved = if (diff.preview?.removedLine != null) 1 else 0
        val shownAdded = if (diff.preview?.addedLine != null) 1 else 0
        if (diff.stats.deletions > shownRemoved || diff.stats.additions > shownAdded) {
            DiffStatsRow(
                additions = diff.stats.additions,
                deletions = diff.stats.deletions,
            )
        }
        diff.preview?.let { InlineDiffPreview(it) }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceToolFailurePreview(
                renderer = this,
                context = context,
                failure = failure,
                defaultActionFailed = "编辑文件未完成",
            )
            return
        }
        val diff = remember(context) { diffOf(context) }
        if (diff == null) {
            DefaultToolPreview(context = context)
            return
        }
        val stats = remember(diff) { parseDiffStats(diff) }
        val workspaceName = context.arguments.workspaceDisplayName()
        val path = context.arguments.getStringContent("path") ?: toolName
        var showRawDetails by remember(context.tool.toolCallId) { mutableStateOf(false) }
        Column(
            modifier = Modifier
                .toolDetailSize()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ToolDetailHeader(
                renderer = EditFileToolUI,
                context = context,
                title = title(context),
                showToolName = false,
            )
            if (workspaceName != null) {
                StatusPill(
                    text = workspaceName,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                )
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = path,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        DiffStatsRow(
                            additions = stats.additions,
                            deletions = stats.deletions,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    ) {
                        DiffView(
                            diff = diff,
                            modifier = Modifier.fillMaxWidth(),
                            showFileHeader = false,
                            showHunkHeader = false,
                            softWrap = true,
                        )
                    }
                }
            }
            CollapsibleRawCallDetails(
                context = context,
                expanded = showRawDetails,
                onToggle = { showRawDetails = !showRawDetails },
            )
        }
    }
}

internal fun compactFileTitle(
    action: String,
    context: ToolUIContext,
    inheritedContext: ToolContextScope? = null,
): String {
    val path = context.content.getStringContent("path") ?: context.arguments.getStringContent("path")
    return context.withWorkspaceName(
        title = toolRowTitle(action, extractCompactFileName(path)),
        inheritedContext = inheritedContext,
    )
}

/**
 * 工作空间读取文件: 摘要显示内容首部预览, 详情为带语法高亮的完整内容
 */
object ReadFileToolUI : ToolUIRenderer {
    override val toolName: String = "workspace_read_file"

    override val genericTitleRes: Int = R.string.tool_ui_read_file_default

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        context.arguments.workspaceContextScope()

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileView

    private fun pathOf(context: ToolUIContext): String? =
        (context.arguments.getStringContent("path") ?: context.content.getStringContent("path"))
            ?.let(::redactFreeTextSecrets)
            ?.takeIf { it.isNotBlank() }

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        compactFileTitle(stringResource(genericTitleRes), context)

    /** 已执行且未失败时从输出 JSON 读取文件内容 */
    private fun textOf(context: ToolUIContext): String? =
        if (workspaceToolFailure(context) != null) null else context.content.getStringContent("text")

    override fun hasSummary(context: ToolUIContext): Boolean {
        val failure = workspaceToolFailure(context)
        if (failure != null) {
            return failure.hasExplicitError || pathOf(context) != null || context.arguments.workspaceDisplayName() != null
        }
        return pathOf(context) != null ||
            context.arguments.workspaceDisplayName() != null ||
            textOf(context) != null
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        ToolWorkspaceTargetLine(
            workspaceName = context.arguments.workspaceDisplayName(),
            path = pathOf(context),
            isPending = context.tool.isPending,
        )
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceInlineFailureSummary(failure = failure, defaultActionFailed = "读取文件未完成")
            return
        }
        val text = remember(context) { textOf(context) } ?: return
        FileContentSummary(
            text = text,
            path = context.arguments.getStringContent("path"),
            loading = context.loading,
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceToolFailurePreview(
                renderer = this,
                context = context,
                failure = failure,
                defaultActionFailed = "读取文件未完成",
            )
            return
        }
        val text = remember(context) { textOf(context) }
        if (text == null) {
            DefaultToolPreview(context = context)
            return
        }
        FileContentPreview(
            renderer = this,
            context = context,
            workspaceName = context.arguments.workspaceDisplayName(),
            path = context.arguments.getStringContent("path"),
            code = text,
        )
    }
}

/**
 * 读取对话附件，文件名和搜索词显示在内容区。
 */
object ReadDocumentToolUI : ToolUIRenderer {
    override val toolName: String = READ_DOCUMENT_TOOL

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileView

    private fun nameOf(context: ToolUIContext): String? =
        context.tool.output.firstOrNull()?.metadataAs<DocumentMetadata>()?.documentName

    private fun textOf(context: ToolUIContext): String? =
        (context.tool.output.firstOrNull() as? UIMessagePart.Text)?.text

    override val genericTitleRes: Int = R.string.tool_ui_read_file_default

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    private fun target(context: ToolUIContext) = listOfNotNull(
        nameOf(context),
        context.arguments.getStringContent("query")?.takeIf { it.isNotBlank() },
    ).joinToString(" · ").takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)

    override fun hasSummary(context: ToolUIContext): Boolean = textOf(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val text = textOf(context) ?: return
        ToolWorkspaceTargetLine(workspaceName = null, path = target(context), isPending = context.tool.isPending)
        FileContentSummary(text = text, path = null, loading = context.loading)
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val text = textOf(context)
        if (text == null) {
            DefaultToolPreview(context = context)
            return
        }
        FileContentPreview(renderer = this, context = context, workspaceName = null, path = target(context), code = text)
    }
}

/**
 * 工作空间写入文件: 未执行或成功时展示内容预览; 执行失败或被拒绝时展示明确错误, 不再把未写入的草稿当成成功结果
 */
object WriteFileToolUI : ToolUIRenderer {
    override val toolName: String = "workspace_write_file"

    override val genericTitleRes: Int = R.string.tool_ui_write_file_default

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        context.arguments.workspaceContextScope()

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileAdd

    private fun pathOf(context: ToolUIContext): String? =
        (context.arguments.getStringContent("path") ?: context.content.getStringContent("path"))
            ?.let(::redactFreeTextSecrets)
            ?.takeIf { it.isNotBlank() }

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        compactFileTitle(stringResource(genericTitleRes), context)

    private fun textOf(context: ToolUIContext): String? =
        if (workspaceToolFailure(context) != null) null else context.arguments.getStringContent("text")

    override fun hasSummary(context: ToolUIContext): Boolean {
        val failure = workspaceToolFailure(context)
        if (failure != null) {
            return failure.hasExplicitError || pathOf(context) != null || context.arguments.workspaceDisplayName() != null
        }
        return pathOf(context) != null ||
            context.arguments.workspaceDisplayName() != null ||
            textOf(context) != null
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        ToolWorkspaceTargetLine(
            workspaceName = context.arguments.workspaceDisplayName(),
            path = pathOf(context),
            isPending = context.tool.isPending,
        )
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceInlineFailureSummary(failure = failure, defaultActionFailed = "写入文件未完成")
            return
        }
        val text = remember(context) { textOf(context) } ?: return
        FileContentSummary(
            text = text,
            path = context.arguments.getStringContent("path"),
            loading = context.loading,
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceToolFailurePreview(
                renderer = this,
                context = context,
                failure = failure,
                defaultActionFailed = "写入文件未完成",
            )
            return
        }
        val text = remember(context) { textOf(context) }
        if (text == null) {
            DefaultToolPreview(context = context)
            return
        }
        FileContentPreview(
            renderer = this,
            context = context,
            workspaceName = context.arguments.workspaceDisplayName(),
            path = context.arguments.getStringContent("path"),
            code = text,
        )
    }
}

/** 内联摘要: 按扩展名语法高亮展示文件内容首部若干行 */
@Composable
private fun FileContentSummary(text: String, path: String?, loading: Boolean) {
    val preview = remember(text) {
        redactFreeTextSecrets(text.lineSequence().take(FILE_SUMMARY_MAX_LINES).joinToString("\n"))
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .padding(horizontal = 8.dp, vertical = 6.dp)
            .shimmer(isLoading = loading),
    ) {
        CodeHighlightText(
            code = preview,
            language = languageOf(path),
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = FILE_SUMMARY_MAX_LINES,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** BottomSheet 详情: 统一动作头 + 工作区/路径 + 按扩展名语法高亮的完整内容 */
@Composable
private fun FileContentPreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    workspaceName: String?,
    path: String?,
    code: String,
) {
    val safePath = path?.let(::redactFreeTextSecrets)?.takeIf { it.isNotBlank() }
    Column(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToolDetailHeader(
            renderer = renderer,
            context = context,
            title = renderer.title(context),
            showToolName = false,
        )
        if (!workspaceName.isNullOrBlank()) {
            StatusPill(
                text = workspaceName,
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            )
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = safePath ?: stringResource(R.string.tool_ui_file),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                ) {
                    HighlightCodeBlock(
                        code = code,
                        language = languageOf(path),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/**
 * 工作空间执行 Shell: 标题固定为执行命令, 工作区/描述/命令/退出状态与输出首部均放在内容区
 */
object ShellToolUI : ToolUIRenderer {
    private const val SUMMARY_MAX_LINES = 4
    private const val SUMMARY_COMMAND_MAX_LINES = 3

    private fun descriptionOf(context: ToolUIContext): String? =
        context.arguments.getStringContent("description")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::redactFreeTextSecrets)

    override val toolName: String = "workspace_shell"

    override val genericTitleRes: Int = R.string.workspace_detail_tool_shell

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        context.arguments.workspaceContextScope()

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.ComputerTerminal01

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    private fun summaryCommandOf(context: ToolUIContext): String? =
        context.arguments.getStringContent("command")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let(::redactFreeTextSecrets)

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.arguments.workspaceDisplayName() != null ||
            descriptionOf(context) != null ||
            summaryCommandOf(context) != null ||
            workspaceToolFailure(context)?.hasExplicitError == true ||
            (context.content != null && (
                shellSucceeded(context.content) != true ||
                    !context.content.getStringContent("stdout").isNullOrBlank() ||
                    !context.content.getStringContent("stderr").isNullOrBlank()
                ))

    @Composable
    override fun Summary(context: ToolUIContext) {
        val workspaceName = remember(context) { context.arguments.workspaceDisplayName() }
        val description = remember(context) { descriptionOf(context) }
        val command = remember(context) { summaryCommandOf(context) }
        val failure = remember(context) { workspaceToolFailure(context) }
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (workspaceName != null || description != null) {
                ToolTargetLine(
                    target = ToolTargetLabel(
                        primary = workspaceName ?: description!!,
                        secondary = if (workspaceName != null) description else null,
                    ),
                    maxLines = if (context.tool.isPending) Int.MAX_VALUE else 2,
                )
            }
            if (command != null) {
                Text(
                    text = command,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = if (workspaceName == null && description == null) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    maxLines = if (context.tool.isPending) 6 else SUMMARY_COMMAND_MAX_LINES,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (failure != null) {
                WorkspaceInlineFailureSummary(failure, stringResource(R.string.error_title_operation))
                return@Column
            }
            val content = context.content ?: return@Column
            if (shellSucceeded(content) != true) {
                ShellExitStatus(content, MaterialTheme.typography.labelSmall)
            }
            val combined = remember(content) {
                listOfNotNull(content.getStringContent("stdout"), content.getStringContent("stderr"))
                    .filterNot { it.isBlank() }
                    .joinToString("\n")
                    .trim()
                    .lineSequence()
                    .take(SUMMARY_MAX_LINES)
                    .joinToString("\n")
                    .let(::redactFreeTextSecrets)
            }
            if (combined.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainer)
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                        .shimmer(isLoading = context.loading),
                ) {
                    Text(
                        text = combined,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        maxLines = SUMMARY_MAX_LINES,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val failure = remember(context) { workspaceToolFailure(context) }
        if (failure != null) {
            WorkspaceToolFailurePreview(this, context, failure, stringResource(R.string.error_title_operation))
            return
        }
        val content = context.content
        if (content == null) {
            DefaultToolPreview(context = context)
            return
        }
        val workspaceName = context.arguments.workspaceDisplayName()
        val description = descriptionOf(context)
        val command = context.arguments.getStringContent("command").orEmpty()
        val cwd = context.arguments.getStringContent("cwd")
        val stdout = content.getStringContent("stdout").orEmpty()
        val stderr = content.getStringContent("stderr").orEmpty()
        Column(
            modifier = Modifier
                .toolDetailSize()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ToolDetailHeader(
                renderer = ShellToolUI,
                context = context,
                title = title(context),
                showToolName = false,
                actions = { ShellExitStatus(content, MaterialTheme.typography.labelMedium) },
            )
            if (workspaceName != null || description != null) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (workspaceName != null) {
                        StatusPill(
                            text = workspaceName,
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    if (description != null) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodyMedium.copy(lineBreak = LineBreak.Heading),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            HighlightCodeBlock(
                code = buildString {
                    workspaceName?.let { appendLine("# workspace: $it") }
                    if (!cwd.isNullOrBlank()) appendLine("# cwd: $cwd")
                    append(command)
                },
                language = "bash",
                modifier = Modifier.fillMaxWidth(),
            )
            content.getStringContent("taskId")?.let { BackgroundTaskPreviewLog(it) }
            if (stdout.isNotEmpty()) {
                Text(text = "stdout", style = MaterialTheme.typography.labelMedium)
                HighlightCodeBlock(
                    code = stdout,
                    language = "plaintext",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (stderr.isNotEmpty()) {
                Text(
                    text = "stderr",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.semanticColors.error.foreground,
                )
                HighlightCodeBlock(
                    code = stderr,
                    language = "plaintext",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** 后台命令的实时状态; 任务只存在内存里, 应用重启后查不到时只显示任务 ID */
@Composable
private fun BackgroundTaskStatus(taskId: String, style: androidx.compose.ui.text.TextStyle) {
    val manager = koinInject<BackgroundShellManager>()
    val tasks by manager.tasks.collectAsStateWithLifecycle()
    val task = tasks[taskId]
    val colors = MaterialTheme.semanticColors
    Text(
        text = when (task?.status) {
            BackgroundShellStatus.RUNNING -> stringResource(R.string.tool_ui_shell_background_running, taskId)
            BackgroundShellStatus.EXITED -> stringResource(R.string.tool_ui_shell_exit, "${task.exitCode}") + " · $taskId"
            BackgroundShellStatus.KILLED -> stringResource(R.string.tool_ui_shell_background_stopped, taskId)
            null -> stringResource(R.string.tool_ui_shell_background, taskId)
        },
        style = style,
        color = when {
            task?.status == BackgroundShellStatus.RUNNING -> colors.info.foreground
            task?.status == BackgroundShellStatus.EXITED ->
                if (task.exitCode == 0) colors.success.foreground else colors.error.foreground
            else -> colors.muted
        },
    )
}

/** 工具卡片详情里的日志, 任务已经不存在时不显示 */
@Composable
private fun BackgroundTaskPreviewLog(taskId: String) {
    val manager = koinInject<BackgroundShellManager>()
    val tasks by manager.tasks.collectAsStateWithLifecycle()
    val task = tasks[taskId] ?: return
    BackgroundTaskLog(
        task = task,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 360.dp),
    )
}

/** 后台任务和不可解析的输出还不能确定退出状态。 */
internal fun shellSucceeded(content: JsonElement?): Boolean? = when {
    content == null || content.getStringContent("taskId") != null -> null
    content.boolean("timedOut") == true -> false
    else -> content.int("exitCode")?.let { it == 0 }
}

/** Shell 退出状态文本: exit code 为 0 显示绿色, 超时或非零显示错误色 */
@Composable
private fun ShellExitStatus(content: JsonElement, style: androidx.compose.ui.text.TextStyle) {
    val taskId = content.getStringContent("taskId")
    if (taskId != null) {
        BackgroundTaskStatus(taskId, style)
        return
    }
    val exitCode = content.int("exitCode")
    val timedOut = content.boolean("timedOut") ?: false
    val ok = shellSucceeded(content) == true
    val colors = MaterialTheme.semanticColors
    Text(
        text = when {
            timedOut -> stringResource(R.string.tool_ui_shell_timeout)
            else -> stringResource(R.string.tool_ui_shell_exit, exitCode?.toString() ?: "?")
        },
        style = style,
        color = if (ok) colors.success.foreground else colors.error.foreground,
    )
}

/** 从工具输出 JSON 读取布尔字段 */
private fun JsonElement?.boolean(key: String): Boolean? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.booleanOrNull

/** 从工具输出 JSON 读取整型字段 */
private fun JsonElement?.int(key: String): Int? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.intOrNull

/** 从工具输出 JSON 读取长整型字段 */
private fun JsonElement?.long(key: String): Long? =
    this?.jsonObjectOrNull?.get(key)?.jsonPrimitiveOrNull?.longOrNull

private const val FILE_SUMMARY_MAX_LINES = 4

/** 由文件扩展名推断语法高亮语言 */
internal fun languageOf(path: String?): String = when (
    path?.substringAfterLast('.', "")?.lowercase().orEmpty()
) {
    "kt", "kts" -> "kotlin"
    "java" -> "java"
    "js", "mjs", "cjs" -> "javascript"
    "ts" -> "typescript"
    "tsx" -> "tsx"
    "jsx" -> "jsx"
    "py" -> "python"
    "rb" -> "ruby"
    "go" -> "go"
    "rs" -> "rust"
    "c", "h" -> "c"
    "cpp", "cc", "cxx", "hpp", "hxx" -> "cpp"
    "cs" -> "csharp"
    "swift" -> "swift"
    "php" -> "php"
    "sh", "bash", "zsh" -> "bash"
    "json" -> "json"
    "xml" -> "xml"
    "html", "htm" -> "html"
    "css" -> "css"
    "scss" -> "scss"
    "yaml", "yml" -> "yaml"
    "toml" -> "toml"
    "md", "markdown" -> "markdown"
    "sql" -> "sql"
    "gradle" -> "groovy"
    else -> "plaintext"
}
