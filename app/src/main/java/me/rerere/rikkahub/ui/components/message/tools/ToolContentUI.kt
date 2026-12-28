package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.toolDisplayName
import me.rerere.rikkahub.data.model.stripMcpToolPrefix
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape

/**
 * 工具内容区与分组子项的结构化目标标识：分离主体目标与附加属性（字段名、工作区、来源等），
 * 避免对本地化展示字符串做中点/冒号切分。
 */
data class ToolTargetLabel(
    val primary: String,
    val secondary: String? = null,
    val monospacePrimary: Boolean = false,
)

@Composable
internal fun ToolTargetLine(
    target: ToolTargetLabel,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val primaryStyle = remember(onSurface, target.monospacePrimary) {
        SpanStyle(
            color = onSurface,
            fontWeight = FontWeight.Medium,
            fontFamily = if (target.monospacePrimary) FontFamily.Monospace else null,
        )
    }
    val text = remember(target, primaryStyle) {
        buildAnnotatedString {
            withStyle(primaryStyle) {
                append(target.primary)
            }
            if (!target.secondary.isNullOrBlank()) {
                append(" · ")
                append(target.secondary)
            }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
internal fun ToolQueryLine(
    query: String,
    modifier: Modifier = Modifier,
    maxLines: Int = 2,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Icon(
            imageVector = HugeIcons.Search01,
            contentDescription = null,
            modifier = Modifier.size(13.dp),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = query,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false),
        )
    }
}

/**
 * 工作区工具目标行：工作区名放在最前，审批态不截断，防止目标路径或工作区被省略。
 */
@Composable
internal fun ToolWorkspaceTargetLine(
    workspaceName: String?,
    path: String?,
    isPending: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val cleanWorkspace = workspaceName?.takeIf { it.isNotBlank() }
    val cleanPath = path?.takeIf { it.isNotBlank() }
    if (cleanWorkspace == null && cleanPath == null) return

    val maxLines = if (isPending) Int.MAX_VALUE else 2
    val onSurface = MaterialTheme.colorScheme.onSurface
    val onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
    val workspaceStyle = remember(onSurface) {
        SpanStyle(color = onSurface, fontWeight = FontWeight.Medium)
    }
    val pathStyle = remember(onSurface, onSurfaceVariant, cleanWorkspace) {
        SpanStyle(
            color = if (cleanWorkspace == null) onSurface else onSurfaceVariant,
            fontWeight = if (cleanWorkspace == null) FontWeight.Medium else FontWeight.Normal,
            fontFamily = FontFamily.Monospace,
        )
    }
    val text = remember(cleanWorkspace, cleanPath, workspaceStyle, pathStyle) {
        buildAnnotatedString {
            if (cleanWorkspace != null) {
                withStyle(workspaceStyle) { append(cleanWorkspace) }
                if (cleanPath != null) append(" · ")
            }
            if (cleanPath != null) {
                withStyle(pathStyle) { append(cleanPath) }
            }
        }
    }
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(lineBreak = LineBreak.Heading),
        color = onSurfaceVariant,
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

/**
 * 批量只读与批量修改统一使用的 M3E 分段容器，与 CardGroup 保持一致的圆角与表面色阶。
 */
@Composable
internal fun ToolSegmentedItemSurface(
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = cardGroupItemShape(index = index, count = count)
    val body: @Composable () -> Unit = {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            content = content,
        )
    }
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            content = body,
        )
    } else {
        Surface(
            modifier = modifier.fillMaxWidth(),
            shape = shape,
            color = MaterialTheme.colorScheme.surfaceContainer,
            contentColor = MaterialTheme.colorScheme.onSurface,
            content = body,
        )
    }
}

@Composable
internal fun ToolExpandToggleRow(
    expanded: Boolean,
    moreText: String,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 4.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = if (expanded) stringResource(R.string.chain_of_thought_collapse) else moreText,
            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Icon(
            imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
            contentDescription = null,
            modifier = Modifier.size(14.dp),
            tint = MaterialTheme.colorScheme.primary,
        )
    }
}

internal enum class DynamicToolSourceKind {
    MCP,
    EXTENSION,
    GENERIC,
}

internal data class DynamicToolIdentity(
    val kind: DynamicToolSourceKind,
    val rawName: String,
    val sourceName: String?,
    val displayName: String,
)

private const val MCP_TOOL_PREFIX = "mcp__"
private const val EXT_TOOL_PREFIX = "ext__"
private const val DYNAMIC_TOOL_SEPARATOR = "__"

internal fun parseDynamicToolIdentity(
    toolName: String,
    mcpServer: McpServerConfig?,
): DynamicToolIdentity = when {
    toolName.startsWith(MCP_TOOL_PREFIX) -> {
        val rest = toolName.removePrefix(MCP_TOOL_PREFIX)
        val parsedServer = rest.substringBefore(DYNAMIC_TOOL_SEPARATOR, missingDelimiterValue = "")
            .takeIf { it.isNotBlank() }
        val display = mcpServer?.toolDisplayName(toolName)?.takeIf { it.isNotBlank() }
            ?: stripMcpToolPrefix(toolName)
        DynamicToolIdentity(
            kind = DynamicToolSourceKind.MCP,
            rawName = toolName,
            sourceName = mcpServer?.commonOptions?.name?.takeIf { it.isNotBlank() } ?: parsedServer,
            displayName = display,
        )
    }

    toolName.startsWith(EXT_TOOL_PREFIX) -> {
        val rest = toolName.removePrefix(EXT_TOOL_PREFIX)
        val parsedExtId = rest.substringBefore(DYNAMIC_TOOL_SEPARATOR, missingDelimiterValue = "")
            .takeIf { it.isNotBlank() }
        DynamicToolIdentity(
            kind = DynamicToolSourceKind.EXTENSION,
            rawName = toolName,
            sourceName = parsedExtId,
            displayName = stripMcpToolPrefix(toolName),
        )
    }

    else -> DynamicToolIdentity(
        kind = DynamicToolSourceKind.GENERIC,
        rawName = toolName,
        sourceName = null,
        displayName = ToolUIRegistry.displayToolName(toolName),
    )
}
