package me.rerere.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SimpleInputDialog(
    title: String,
    value: String,
    onValueChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    confirmText: String,
    cancelText: String,
    confirmEnabled: Boolean = true,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    minLines: Int = 1,
    maxLines: Int = 1,
) {
    val resolvedMaxLines = maxLines.coerceAtLeast(1)
    val isMultiLine = resolvedMaxLines > 1
    val resolvedMinLines = if (isMultiLine) minLines.coerceIn(1, resolvedMaxLines) else 1
    val canConfirm = confirmEnabled && !isError

    var submitted by remember(value, confirmEnabled, isError, supportingText) { mutableStateOf(false) }
    var submitRequested by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }

    // 输入法可能在提交候选词的同一帧发出 Done，等父级用新值完成校验再提交。
    if (submitRequested) {
        SideEffect {
            submitRequested = false
            if (!dismissed && canConfirm && !submitted) {
                submitted = true
                onConfirm()
            }
        }
    }

    fun dismiss() {
        if (dismissed) return
        dismissed = true
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = ::dismiss,
        modifier = Modifier.imePadding(),
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLargeEmphasized,
            )
        },
        text = {
            val focusRequester = remember { FocusRequester() }
            val keyboardController = LocalSoftwareKeyboardController.current
            val scrollState = rememberScrollState()

            LaunchedEffect(focusRequester) {
                focusRequester.requestFocus()
                keyboardController?.show()
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(scrollState),
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester),
                    label = label?.takeIf { it.isNotBlank() }?.let { text ->
                        { Text(text) }
                    },
                    placeholder = placeholder?.takeIf { it.isNotBlank() }?.let { text ->
                        { Text(text) }
                    },
                    supportingText = supportingText?.takeIf { it.isNotBlank() }?.let { text ->
                        { Text(text) }
                    },
                    isError = isError,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = keyboardType,
                        imeAction = if (isMultiLine) ImeAction.Default else ImeAction.Done,
                    ),
                    keyboardActions = if (isMultiLine) {
                        KeyboardActions.Default
                    } else {
                        KeyboardActions(onDone = { submitRequested = true })
                    },
                    singleLine = !isMultiLine,
                    minLines = resolvedMinLines,
                    maxLines = resolvedMaxLines,
                    shape = MaterialTheme.shapes.medium,
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { submitRequested = true },
                enabled = canConfirm,
                shapes = ButtonDefaults.shapes(),
            ) {
                Text(confirmText)
            }
        },
        dismissButton = {
            TextButton(onClick = ::dismiss) {
                Text(cancelText)
            }
        },
    )
}
