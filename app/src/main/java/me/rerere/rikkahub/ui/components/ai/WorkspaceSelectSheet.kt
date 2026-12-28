package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Codesandbox
import me.rerere.hugeicons.stroke.Settings02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.boundWorkspaces
import me.rerere.rikkahub.data.model.withBoundWorkspaces
import me.rerere.rikkahub.ui.components.ui.GuardedModalBottomSheet
import me.rerere.rikkahub.ui.components.ui.LocalSheetDismissRequest
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.rikkahub.ui.pages.extensions.workspace.statusLabel

@Composable
internal fun WorkspaceSelectSheet(
    assistant: Assistant,
    workspaces: List<WorkspaceEntity>,
    onUpdateAssistant: (Assistant) -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    GuardedModalBottomSheet(onDismiss = onDismiss) {
        BottomSheetDefaults.DragHandle()
        WorkspaceSelectPage(assistant, workspaces, onUpdateAssistant, onManage)
    }
}

/** 助手设置和加号菜单共用。本地工作区单选，远程工作区多选。 */
@Composable
internal fun WorkspaceSelectPage(
    assistant: Assistant,
    workspaces: List<WorkspaceEntity>,
    onUpdateAssistant: (Assistant) -> Unit,
    onManage: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    var handled by remember { mutableStateOf(false) }
    val dismiss = onBack ?: LocalSheetDismissRequest.current
    val (remotes, locals) = workspaces.partition { it.isRemote() }
    val (sandboxes, servers) = remotes.partition { it.isSandbox() }
    val showSections = workspaces.distinctBy { it.type }.size > 1
    val bound = assistant.boundWorkspaces(workspaces)
    val boundLocal = bound.find { !it.isRemote() }
    fun selectLocal(local: WorkspaceEntity?) {
        if (handled) return
        if (local != boundLocal) {
            onUpdateAssistant(assistant.withBoundWorkspaces(listOfNotNull(local) + bound.filter { it.isRemote() }))
        }
        if (remotes.isEmpty()) {
            handled = true
            dismiss()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .maxHeightFraction(0.7f)
            .padding(horizontal = 16.dp),
    ) {
        SheetHeader(
            title = stringResource(R.string.workspace_select),
            navigationIcon = {
                if (onBack != null) {
                    IconButton(
                        onClick = {
                            if (!handled) {
                                handled = true
                                onBack()
                            }
                        },
                    ) {
                        Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                    }
                }
            },
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .animateSheetContentHeight(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            if (locals.isNotEmpty()) {
                if (showSections) item { SectionTitle(stringResource(R.string.workspace_page_type_local)) }
                item(key = "__unbound__") {
                    WorkspaceSelectItem(
                        title = stringResource(R.string.workspace_no_binding),
                        selected = boundLocal == null,
                        shapes = ListItemDefaults.segmentedShapes(index = 0, count = locals.size + 1),
                        onClick = { selectLocal(null) },
                    )
                }
                itemsIndexed(locals, key = { _, workspace -> workspace.id }) { index, workspace ->
                    WorkspaceSelectItem(
                        title = workspace.name,
                        status = workspace.statusLabel(),
                        selected = workspace.id == boundLocal?.id,
                        shapes = ListItemDefaults.segmentedShapes(index = index + 1, count = locals.size + 1),
                        onClick = { selectLocal(workspace) },
                    )
                }
            }
            for ((title, group) in listOf(
                R.string.workspace_page_type_ssh to servers,
                R.string.workspace_page_type_sandbox to sandboxes,
            )) {
                if (group.isEmpty()) continue
                if (showSections) item { SectionTitle(stringResource(title)) }
                itemsIndexed(group, key = { _, workspace -> workspace.id }) { index, workspace ->
                    val selected = bound.any { it.id == workspace.id }
                    SegmentedListItem(
                        checked = selected,
                        onCheckedChange = { checked ->
                            if (!handled) {
                                val updated = if (checked) bound + workspace else bound.filter { it.id != workspace.id }
                                onUpdateAssistant(assistant.withBoundWorkspaces(updated))
                            }
                        },
                        shapes = ListItemDefaults.segmentedShapes(index = index, count = group.size),
                        leadingContent = { Icon(HugeIcons.Codesandbox, contentDescription = null) },
                        supportingContent = { Text(workspace.statusLabel(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        trailingContent = { Switch(checked = selected, onCheckedChange = null) },
                    ) {
                        Text(workspace.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }

        // 管理工作区
        SegmentedListItem(
            onClick = {
                if (!handled) {
                    handled = true
                    onManage()
                }
            },
            shapes = ListItemDefaults.segmentedShapes(index = 0, count = 1),
            modifier = Modifier.padding(top = 4.dp, bottom = 16.dp),
            leadingContent = {
                Icon(HugeIcons.Settings02, contentDescription = null)
            },
            trailingContent = {
                Icon(
                    imageVector = HugeIcons.ArrowRight01,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
        ) {
            Text(stringResource(R.string.workspace_manage))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleSmallEmphasized,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

@Composable
private fun WorkspaceSelectItem(
    title: String,
    selected: Boolean,
    shapes: ListItemShapes,
    onClick: () -> Unit,
    status: String? = null,
) {
    SegmentedListItem(
        selected = selected,
        onClick = onClick,
        shapes = shapes,
        leadingContent = {
            Icon(HugeIcons.Codesandbox, contentDescription = null)
        },
        supportingContent = status?.let {
            {
                Text(
                    text = it,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        trailingContent = {
            // 点击由整行处理
            RadioButton(selected = selected, onClick = null)
        },
    ) {
        Text(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
