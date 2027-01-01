package me.rerere.rikkahub.ui.components.ai

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.Flash
import me.rerere.hugeicons.stroke.ShieldAlert
import me.rerere.hugeicons.stroke.ShieldCheck
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.ai.tools.ToolApprovalModeStore
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.selectableDropdownMenuItemColors
import me.rerere.ui.theme.semanticColors
import kotlin.uuid.Uuid

private val OrderedToolApprovalModes = listOf(
    ToolApprovalMode.ASK,
    ToolApprovalMode.ACCEPT_EDITS,
    ToolApprovalMode.AUTO,
    ToolApprovalMode.FULL,
)

@Stable
private class ToolApprovalModeController(
    private val modeState: State<ToolApprovalMode>,
    private val expandedState: MutableState<Boolean>,
    private val onSelect: (ToolApprovalMode) -> Unit,
) {
    val mode: ToolApprovalMode get() = modeState.value
    val expanded: Boolean get() = expandedState.value

    fun openMenu() {
        expandedState.value = true
    }

    fun dismissMenu() {
        expandedState.value = false
    }

    fun selectMode(target: ToolApprovalMode) {
        expandedState.value = false
        onSelect(target)
    }
}

@Composable
private fun rememberToolApprovalModeController(assistantId: Uuid): ToolApprovalModeController {
    val context = LocalContext.current
    val store = remember(context) { ToolApprovalModeStore.forContext(context) }
    val modeFlow = remember(store, assistantId) { store.modeFlow(assistantId) }
    val modeState = modeFlow.collectAsStateWithLifecycle()
    val expandedState = remember(assistantId) { mutableStateOf(false) }
    var showFullAccessConfirm by remember(assistantId) { mutableStateOf(false) }

    RikkaConfirmDialog(
        show = showFullAccessConfirm,
        title = "开启完全访问？",
        confirmText = "确认开启",
        dismissText = "取消",
        destructive = true,
        onConfirm = {
            showFullAccessConfirm = false
            store.setMode(assistantId, ToolApprovalMode.FULL)
        },
        onDismiss = { showFullAccessConfirm = false },
        text = {
            Text(
                text = "当前助手在本设备上的所有对话都将免审批使用已启用的工具，可修改文件、删除数据和执行命令。即使全局敏感写入开关关闭，也能修改凭据和网络设置。系统权限仍然有效。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
    )

    return remember(assistantId, store, modeState, expandedState) {
        ToolApprovalModeController(
            modeState = modeState,
            expandedState = expandedState,
            onSelect = { target ->
                if (target == modeState.value) return@ToolApprovalModeController
                if (target == ToolApprovalMode.FULL) {
                    showFullAccessConfirm = true
                } else {
                    store.setMode(assistantId, target)
                }
            },
        )
    }
}

// 助手本地工具页的审批权限分组入口
@Composable
fun ToolApprovalModeCardGroup(
    assistantId: Uuid,
    modifier: Modifier = Modifier,
) {
    val controller = rememberToolApprovalModeController(assistantId)
    val mode = controller.mode

    CardGroup(modifier = modifier) {
        item(
            onClick = controller::openMenu,
            overlineContent = { Text("当前助手 · 本设备生效") },
            headlineContent = { Text("工具权限") },
            supportingContent = { Text(mode.approvalSubtitle()) },
            leadingContent = {
                CardGroupIcon(
                    icon = mode.approvalIcon(),
                    containerColor = mode.approvalContainerColor(),
                    contentColor = mode.approvalIconTint(),
                )
            },
            trailingContent = {
                ToolApprovalModeTrailingAnchor(controller = controller)
            },
        )
    }
}

// 无状态的工具审批档位选择行，点击整行弹出共享的 ToolApprovalModeDropdownMenu
@Composable
internal fun ToolApprovalModeField(
    selectedMode: ToolApprovalMode,
    onSelectMode: (ToolApprovalMode) -> Unit,
    modifier: Modifier = Modifier,
    title: String = "工具权限",
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        onClick = { expanded = true },
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CardGroupIcon(
                    icon = selectedMode.approvalIcon(),
                    containerColor = selectedMode.approvalContainerColor(),
                    contentColor = selectedMode.approvalIconTint(),
                )
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Box {
                    ToolApprovalModeBadge(
                        mode = selectedMode,
                        expanded = expanded,
                    )
                    ToolApprovalModeDropdownMenu(
                        expanded = expanded,
                        selectedMode = selectedMode,
                        onDismissRequest = { expanded = false },
                        onSelectMode = { mode ->
                            expanded = false
                            onSelectMode(mode)
                        },
                    )
                }
            }
            Text(
                text = selectedMode.approvalSubtitle(),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// 聊天输入框下排的工具审批权限图标按钮
@Composable
internal fun ToolApprovalModeIconButton(
    assistantId: Uuid,
    modifier: Modifier = Modifier,
) {
    val controller = rememberToolApprovalModeController(assistantId)
    val mode = controller.mode
    val contentColor by animateColorAsState(
        targetValue = mode.approvalIconTint(),
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "ToolApprovalIconButtonContent",
    )

    Box(modifier = modifier) {
        IconButton(
            onClick = controller::openMenu,
            shapes = IconButtonDefaults.shapes(),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = Color.Transparent,
                contentColor = contentColor,
            ),
        ) {
            Icon(
                imageVector = mode.approvalIcon(),
                contentDescription = "工具权限，当前为${mode.approvalTitle()}",
            )
        }
        ToolApprovalModeDropdownMenu(
            expanded = controller.expanded,
            selectedMode = mode,
            onDismissRequest = controller::dismissMenu,
            onSelectMode = controller::selectMode,
        )
    }
}

@Composable
private fun ToolApprovalModeTrailingAnchor(
    controller: ToolApprovalModeController,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        ToolApprovalModeBadge(
            mode = controller.mode,
            expanded = controller.expanded,
        )
        ToolApprovalModeDropdownMenu(
            expanded = controller.expanded,
            selectedMode = controller.mode,
            onDismissRequest = controller::dismissMenu,
            onSelectMode = controller::selectMode,
        )
    }
}

@Composable
internal fun ToolApprovalModeBadge(
    mode: ToolApprovalMode,
    expanded: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor by animateColorAsState(
        targetValue = mode.approvalContainerColor(),
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "ToolApprovalBadgeContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = mode.approvalIconTint(),
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
        label = "ToolApprovalBadgeContent",
    )
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "ToolApprovalChevronRotation",
    )

    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = mode.approvalTitle(),
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Icon(
                imageVector = HugeIcons.ArrowDown01,
                contentDescription = null,
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
            )
        }
    }
}

@Composable
internal fun ToolApprovalModeDropdownMenu(
    expanded: Boolean,
    selectedMode: ToolApprovalMode,
    onDismissRequest: () -> Unit,
    onSelectMode: (ToolApprovalMode) -> Unit,
) {
    DropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        DropdownMenuGroup(
            shapes = MenuDefaults.groupShape(index = 0, count = 1),
            modifier = Modifier
                .widthIn(min = 256.dp, max = 328.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            val itemColors = selectableDropdownMenuItemColors()
            OrderedToolApprovalModes.fastForEachIndexed { index, option ->
                val selected = option == selectedMode
                val isFull = option == ToolApprovalMode.FULL
                SelectableDropdownMenuItem(
                    selected = selected,
                    shapes = MenuDefaults.itemShape(index = index, count = OrderedToolApprovalModes.size),
                    colors = itemColors,
                    leadingIcon = {
                        Icon(
                            imageVector = option.approvalIcon(),
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = option.menuIconTint(selected = selected),
                        )
                    },
                    text = {
                        Column(
                            modifier = Modifier.padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = option.approvalTitle(),
                                style = MaterialTheme.typography.titleSmall,
                                color = if (isFull) {
                                    option.menuIconTint(selected = selected)
                                } else {
                                    LocalContentColor.current
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = option.approvalSubtitle(),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) {
                                    LocalContentColor.current.copy(alpha = 0.8f)
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    trailingContent = if (selected) {
                        {
                            Icon(
                                imageVector = HugeIcons.Tick02,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = option.menuIconTint(selected = true),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = { onSelectMode(option) },
                )
            }
        }
    }
}

internal fun ToolApprovalMode.approvalTitle(): String = when (this) {
    ToolApprovalMode.ASK -> "需审批"
    ToolApprovalMode.ACCEPT_EDITS -> "自动接受编辑"
    ToolApprovalMode.AUTO -> "自动"
    ToolApprovalMode.FULL -> "完全访问"
}

internal fun ToolApprovalMode.approvalSubtitle(): String = when (this) {
    ToolApprovalMode.ASK -> "修改内容或执行命令前询问（默认）"
    ToolApprovalMode.ACCEPT_EDITS -> "自动批准普通文本、记忆和本地工作区文档编辑"
    ToolApprovalMode.AUTO -> "快速模型辅助审批，另可调整部分显示设置、开关世界书条目"
    ToolApprovalMode.FULL -> "已启用工具免审批，仍受系统权限约束"
}

internal fun ToolApprovalMode.approvalIcon(): ImageVector = when (this) {
    ToolApprovalMode.ASK -> HugeIcons.ShieldCheck
    ToolApprovalMode.ACCEPT_EDITS -> HugeIcons.FileEdit
    ToolApprovalMode.AUTO -> HugeIcons.Flash
    ToolApprovalMode.FULL -> HugeIcons.ShieldAlert
}

@Composable
internal fun ToolApprovalMode.approvalContainerColor(): Color {
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    val semantic = MaterialTheme.semanticColors
    return when (this) {
        ToolApprovalMode.ASK -> primaryContainer
        ToolApprovalMode.ACCEPT_EDITS -> lerp(primaryContainer, semantic.success.container, 0.70f)
        ToolApprovalMode.AUTO -> lerp(primaryContainer, semantic.warning.container, 0.75f)
        ToolApprovalMode.FULL -> lerp(primaryContainer, semantic.error.container, 0.85f)
    }
}

@Composable
internal fun ToolApprovalMode.approvalIconTint(): Color {
    val primary = MaterialTheme.colorScheme.primary
    val semantic = MaterialTheme.semanticColors
    return when (this) {
        ToolApprovalMode.ASK -> primary
        ToolApprovalMode.ACCEPT_EDITS -> lerp(primary, semantic.success.foreground, 0.70f)
        ToolApprovalMode.AUTO -> lerp(primary, semantic.warning.foreground, 0.75f)
        ToolApprovalMode.FULL -> lerp(primary, semantic.error.foreground, 0.85f)
    }
}

@Composable
private fun ToolApprovalMode.menuIconTint(selected: Boolean): Color {
    val baseTint = approvalIconTint()
    if (!selected) return baseTint
    val onSelected = LocalContentColor.current
    if (this == ToolApprovalMode.ASK) return onSelected
    val containerLum = MaterialTheme.colorScheme.primaryContainer.luminance()
    val samePolarity = (baseTint.luminance() > containerLum) == (onSelected.luminance() > containerLum)
    val startFraction = if (samePolarity) 0.20f else 0.65f
    val initial = lerp(baseTint, onSelected, startFraction)
    if (contrastRatio(initial.luminance(), containerLum) >= 4.5f) return initial
    for (step in 1..15) {
        val fraction = startFraction + (1f - startFraction) * (step / 15f)
        val candidate = lerp(baseTint, onSelected, fraction)
        if (contrastRatio(candidate.luminance(), containerLum) >= 4.5f) return candidate
    }
    return onSelected
}

private fun contrastRatio(l1: Float, l2: Float): Float =
    (maxOf(l1, l2) + 0.05f) / (minOf(l1, l2) + 0.05f)
