package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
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
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.rikkahub.ui.pages.extensions.workspace.statusLabel

// 工作区选择页，作为子页面嵌在加号 sheet 里
@Composable
internal fun WorkspaceSelectPage(
    assistant: Assistant,
    workspaces: List<WorkspaceEntity>,
    onSelect: (String?) -> Unit,
    onManage: () -> Unit,
    onBack: () -> Unit,
) {
    var handled by remember { mutableStateOf(false) }
    val totalItems = workspaces.size + 1

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .maxHeightFraction(0.7f)
            .padding(horizontal = 16.dp),
    ) {
        SheetHeader(
            title = stringResource(R.string.workspace_select),
            navigationIcon = {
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
            },
        )

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .animateSheetContentHeight()
                .selectableGroup(),
            contentPadding = PaddingValues(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        ) {
            item(key = "__unbound__") {
                WorkspaceSelectItem(
                    title = stringResource(R.string.workspace_no_binding),
                    selected = assistant.workspaceId == null,
                    shapes = ListItemDefaults.segmentedShapes(index = 0, count = totalItems),
                    onClick = {
                        if (!handled) {
                            handled = true
                            onSelect(null)
                        }
                    },
                )
            }
            itemsIndexed(workspaces, key = { _, workspace -> workspace.id }) { index, workspace ->
                WorkspaceSelectItem(
                    title = workspace.name,
                    status = workspace.statusLabel(),
                    selected = workspace.id == assistant.workspaceId?.toString(),
                    shapes = ListItemDefaults.segmentedShapes(index = index + 1, count = totalItems),
                    onClick = {
                        if (!handled) {
                            handled = true
                            onSelect(workspace.id)
                        }
                    },
                )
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
        trailingContent = if (selected) {
            {
                Icon(
                    imageVector = HugeIcons.Tick02,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        } else null,
    ) {
        Text(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
