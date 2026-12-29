package me.rerere.ui.sketch

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SelectableMenuItemColors
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AspectRatio
import me.rerere.hugeicons.stroke.Image02
import me.rerere.hugeicons.stroke.ImageRemove01
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.ui.R
import me.rerere.ui.components.selectableDropdownMenuItemColors
import kotlin.math.abs

/**
 * 选画纸：空白画纸的比例，或者垫一张图片在上面画。垫了图片时画纸的比例跟着图片走。
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SketchPaperMenu(state: SketchState, onChooseImage: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val hasImage = state.background != null
    val ratioCount = SketchDefaults.AspectRatios.size + 1

    @Composable
    fun RatioItem(text: String, ratio: Float?, index: Int, colors: SelectableMenuItemColors) {
        val current = state.aspectRatio
        val selected = !hasImage &&
            if (ratio == null || current == null) ratio == current else abs(ratio - current) < 0.01f
        SelectableDropdownMenuItem(
            selected = selected,
            shapes = MenuDefaults.itemShape(index = index, count = ratioCount),
            colors = colors,
            text = { Text(text) },
            enabled = !hasImage,
            trailingContent = if (selected) {
                { Icon(HugeIcons.Tick02, contentDescription = null) }
            } else {
                null
            },
            onClick = {
                expanded = false
                state.useAspectRatio(ratio)
            },
        )
    }

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(HugeIcons.AspectRatio, contentDescription = stringResource(R.string.sketch_dialog_paper))
        }
        DropdownMenuPopup(expanded = expanded, onDismissRequest = { expanded = false }) {
            Box(modifier = Modifier.weight(1f, fill = false)) {
                DropdownMenuGroup(
                    shapes = MenuDefaults.groupShape(index = 0, count = 2),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    val itemColors = selectableDropdownMenuItemColors()
                    RatioItem(
                        text = stringResource(R.string.sketch_dialog_paper_auto),
                        ratio = null,
                        index = 0,
                        colors = itemColors,
                    )
                    SketchDefaults.AspectRatios.forEachIndexed { idx, (width, height) ->
                        RatioItem(
                            text = "$width:$height",
                            ratio = width.toFloat() / height,
                            index = idx + 1,
                            colors = itemColors,
                        )
                    }
                }
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            val imageActionCount = if (hasImage) 2 else 1
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.sketch_dialog_choose_image)) },
                    leadingIcon = { Icon(HugeIcons.Image02, contentDescription = null) },
                    shape = MenuDefaults.itemShape(index = 0, count = imageActionCount).shape,
                    onClick = {
                        expanded = false
                        onChooseImage()
                    },
                )
                if (hasImage) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.sketch_dialog_remove_image)) },
                        leadingIcon = { Icon(HugeIcons.ImageRemove01, contentDescription = null) },
                        shape = MenuDefaults.itemShape(index = 1, count = imageActionCount).shape,
                        onClick = {
                            expanded = false
                            state.useBackground(null)
                        },
                    )
                }
            }
        }
    }
}
