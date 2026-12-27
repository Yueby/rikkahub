package me.rerere.rikkahub.ui.components.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Download04
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.hooks.ExporterState

enum class ExportAction {
    SAVE,
    SHARE,
}

@Composable
fun <T> jsonExportItemActions(
    data: T,
    exporter: ExporterState<T>,
): List<ItemAction> = listOf(
    ItemAction(
        text = stringResource(R.string.export_save_json),
        icon = HugeIcons.Download04,
        enabled = !exporter.isBusy,
        onClick = { exporter.exportToFile(data) },
    ),
    ItemAction(
        text = stringResource(R.string.export_share_json),
        icon = HugeIcons.Share04,
        enabled = !exporter.isBusy,
        onClick = { exporter.exportAndShare(data) },
    ),
)

@Composable
fun ExportActionRow(
    onSave: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier = Modifier,
    loadingAction: ExportAction? = null,
    enabled: Boolean = loadingAction == null,
    saveText: String = stringResource(R.string.export_save_file),
    shareText: String = stringResource(R.string.export_share),
) {
    val actionEnabled = enabled && loadingAction == null
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ExportActionButton(
            text = saveText,
            icon = HugeIcons.Download04,
            loading = loadingAction == ExportAction.SAVE,
            enabled = actionEnabled,
            primary = false,
            onClick = onSave,
            modifier = Modifier.weight(1f),
        )
        ExportActionButton(
            text = shareText,
            icon = HugeIcons.Share04,
            loading = loadingAction == ExportAction.SHARE,
            enabled = actionEnabled,
            primary = true,
            onClick = onShare,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ExportActionButton(
    text: String,
    icon: ImageVector,
    loading: Boolean,
    enabled: Boolean,
    primary: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val iconSize = ButtonDefaults.iconSizeFor(height)
    val textStyle = ButtonDefaults.textStyleFor(height)
    val maxFontSize = if (textStyle.fontSize.isSp && textStyle.fontSize.value > 0f) {
        textStyle.fontSize
    } else {
        16.sp
    }
    val minFontSize = if (maxFontSize.value < 11f) maxFontSize else 11.sp
    val content: @Composable RowScope.() -> Unit = {
        if (loading) {
            LoadingIndicator(modifier = Modifier.size(iconSize))
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(iconSize),
            )
        }
        Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        Text(
            text = text,
            style = textStyle,
            autoSize = TextAutoSize.StepBased(
                minFontSize = minFontSize,
                maxFontSize = maxFontSize,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
    val buttonModifier = modifier.heightIn(min = height)
    val shapes = ButtonDefaults.shapesFor(height)
    val contentPadding = ButtonDefaults.contentPaddingFor(height, hasStartIcon = true)
    if (primary) {
        Button(
            onClick = onClick,
            enabled = enabled,
            shapes = shapes,
            contentPadding = contentPadding,
            modifier = buttonModifier,
            content = content,
        )
    } else {
        FilledTonalButton(
            onClick = onClick,
            enabled = enabled,
            shapes = shapes,
            contentPadding = contentPadding,
            modifier = buttonModifier,
            content = content,
        )
    }
}
