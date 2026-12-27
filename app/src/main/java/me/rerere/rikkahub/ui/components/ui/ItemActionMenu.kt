package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.rikkahub.R

/**
 * 列表 item 的次要操作（复制、导出、重命名、删除等）。
 *
 * 约定：点击 item 本身执行主操作（进入详情/编辑），其余操作统一放进 [ItemActionMenu]；
 * 破坏性操作（删除）放在最后并标记 [destructive]，由调用方负责二次确认或提供撤销。
 */
@Immutable
data class ItemAction(
    val text: String,
    val icon: ImageVector,
    val destructive: Boolean = false,
    val enabled: Boolean = true,
    val iconModifier: Modifier = Modifier,
    val onClick: () -> Unit,
)

@Composable
fun ItemActionMenu(
    actions: List<ItemAction>,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = HugeIcons.MoreVertical,
                contentDescription = stringResource(R.string.more_options),
            )
        }
        ActionMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            actions = actions,
        )
    }
}

@Composable
fun ActionMenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    actions: List<ItemAction>,
    modifier: Modifier = Modifier,
) {
    DropdownMenuPopup(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier = modifier.verticalScroll(rememberScrollState()),
    ) {
        val (destructiveActions, normalActions) = actions.partition { it.destructive }
        val groups = buildList {
            if (normalActions.isNotEmpty()) add(normalActions)
            if (destructiveActions.isNotEmpty()) add(destructiveActions)
        }
        groups.forEachIndexed { groupIndex, groupActions ->
            if (groupIndex > 0) {
                Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            }
            DropdownMenuGroup(
                shapes = MenuDefaults.groupShape(index = groupIndex, count = groups.size),
            ) {
                groupActions.forEachIndexed { itemIndex, action ->
                    DropdownMenuItem(
                        text = { Text(action.text) },
                        leadingIcon = { Icon(action.icon, contentDescription = null, modifier = action.iconModifier) },
                        shape = MenuDefaults.itemShape(index = itemIndex, count = groupActions.size).shape,
                        enabled = action.enabled,
                        colors = if (action.destructive) {
                            val errorColor = MaterialTheme.colorScheme.error
                            MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
                        } else {
                            MenuDefaults.itemColors()
                        },
                        onClick = {
                            onDismissRequest()
                            action.onClick()
                        },
                    )
                }
            }
        }
    }
}
