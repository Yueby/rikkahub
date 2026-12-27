package me.rerere.ui.sketch

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import me.rerere.ui.R
import me.rerere.ui.components.SimpleInputDialog

/**
 * 输入要写到画纸上的文字。单独弹一个框来输，而不是直接在画纸上打字：键盘会盖住画纸的下半边。
 */
@Composable
internal fun SketchTextInput(onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf("") }
    SimpleInputDialog(
        title = stringResource(R.string.sketch_dialog_text),
        value = text,
        onValueChange = { text = it },
        onDismiss = onDismiss,
        onConfirm = { onConfirm(text) },
        confirmText = stringResource(android.R.string.ok),
        cancelText = stringResource(android.R.string.cancel),
        confirmEnabled = text.isNotBlank(),
        maxLines = 5,
    )
}
