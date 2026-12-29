package me.rerere.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SelectableMenuItemColors
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.ui.R

/**
 * 单选下拉菜单项的统一配色：选中背景使用 [MaterialTheme.colorScheme.primaryContainer]，
 * 选中文字与常规图标使用 [MaterialTheme.colorScheme.onPrimaryContainer]，
 * 未选中与禁用态沿用 Material 3 默认语义色。
 */
@Composable
fun selectableDropdownMenuItemColors(): SelectableMenuItemColors {
    val colorScheme = MaterialTheme.colorScheme
    return MenuDefaults.selectableItemColors(
        selectedContainerColor = colorScheme.primaryContainer,
        selectedTextColor = colorScheme.onPrimaryContainer,
        selectedLeadingIconColor = colorScheme.onPrimaryContainer,
        selectedTrailingContentColor = colorScheme.onPrimaryContainer,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> Select(
    options: List<T>,
    selectedOption: T,
    onOptionSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    optionToString: @Composable (T) -> String = { it.toString() },
    optionLeading: @Composable ((T) -> Unit)? = null,
    leading: @Composable () -> Unit = {},
    trailing: @Composable () -> Unit = {}
) {
    var expanded by remember { mutableStateOf(false) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val toggleOptionsLabel = stringResource(R.string.select_toggle_options)

    Box(modifier = modifier) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shape = CircleShape,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { anchorWidth = it.size.width },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(
                        enabled = options.isNotEmpty(),
                        onClickLabel = toggleOptionsLabel,
                        role = Role.DropdownList,
                    ) { expanded = !expanded }
                    .padding(vertical = 10.dp, horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                leading()
                Text(
                    text = optionToString(selectedOption),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                trailing()
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                )
            }
        }
        SelectOptionsPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            options = options,
            isOptionSelected = { option, _ -> option == selectedOption },
            onOptionSelected = onOptionSelected,
            optionToString = optionToString,
            anchorWidth = anchorWidth,
            optionLeading = optionLeading,
        )
    }
}

/**
 * 文本框 + 预设选项下拉菜单
 *
 * 刻意不使用 ExposedDropdownMenuBox: 它的 ExposedDropdownMenuPositionProvider 在
 * "菜单高度 > 可见窗口高度 - 96dp" 时会 coerceIn(min > max) 直接抛异常 (issue #1549),
 * 小屏设备上点击底部的可编辑输入框会同时弹出输入法, 极易触发。
 * 保留普通弹出菜单的定位逻辑，选项标签与实际存储值不同时由 optionValue 指定匹配值。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> SelectTextField(
    value: String,
    options: List<T>,
    onOptionSelected: (T) -> Unit,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit = {},
    readOnly: Boolean = false,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    optionValue: ((T) -> String)? = null,
    optionToString: @Composable (T) -> String = { it.toString() },
) {
    var expanded by remember { mutableStateOf(false) }
    var anchorWidth by remember { mutableIntStateOf(0) }
    val toggleOptionsLabel = stringResource(R.string.select_toggle_options)

    Box(modifier = modifier) {
        OutlinedTextField(
            shape = MaterialTheme.shapes.medium,
            value = value,
            onValueChange = onValueChange,
            readOnly = readOnly,
            label = label,
            placeholder = placeholder,
            modifier = Modifier
                .fillMaxWidth()
                .onGloballyPositioned { anchorWidth = it.size.width },
            trailingIcon = {
                IconButton(
                    onClick = { if (options.isNotEmpty()) expanded = !expanded },
                    enabled = options.isNotEmpty(),
                ) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = toggleOptionsLabel,
                    )
                }
            },
        )

        // 只读时整个输入框都可点击展开, 且不会抢焦点弹出输入法
        if (readOnly) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = options.isNotEmpty(),
                        onClickLabel = toggleOptionsLabel,
                        role = Role.DropdownList,
                    ) { expanded = !expanded },
            )
        }

        SelectOptionsPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            options = options,
            isOptionSelected = { option, optionLabel -> (optionValue?.invoke(option) ?: optionLabel) == value },
            onOptionSelected = onOptionSelected,
            optionToString = optionToString,
            anchorWidth = anchorWidth,
            modifier = Modifier.heightIn(max = 240.dp),
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun <T> SelectOptionsPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    options: List<T>,
    isOptionSelected: (T, String) -> Boolean,
    onOptionSelected: (T) -> Unit,
    optionToString: @Composable (T) -> String,
    anchorWidth: Int,
    modifier: Modifier = Modifier,
    optionLeading: @Composable ((T) -> Unit)? = null,
) {
    val density = LocalDensity.current
    val widthModifier = if (anchorWidth > 0) {
        Modifier.width(with(density) { anchorWidth.toDp() })
    } else {
        Modifier
    }

    DropdownMenuPopup(
        expanded = expanded && options.isNotEmpty(),
        onDismissRequest = onDismissRequest,
        modifier = widthModifier.then(modifier),
    ) {
        DropdownMenuGroup(
            shapes = MenuDefaults.groupShape(index = 0, count = 1),
            modifier = widthModifier.verticalScroll(rememberScrollState()),
        ) {
            val itemColors = selectableDropdownMenuItemColors()
            options.fastForEachIndexed { index, option ->
                val optionLabel = optionToString(option)
                val selected = isOptionSelected(option, optionLabel)
                SelectableDropdownMenuItem(
                    selected = selected,
                    shapes = MenuDefaults.itemShape(index = index, count = options.size),
                    colors = itemColors,
                    text = {
                        Text(
                            text = optionLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = optionLeading?.let { leading ->
                        { leading(option) }
                    },
                    trailingContent = if (selected) {
                        {
                            Icon(
                                imageVector = HugeIcons.Tick02,
                                contentDescription = null,
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        onDismissRequest()
                        onOptionSelected(option)
                    },
                )
            }
        }
    }
}
