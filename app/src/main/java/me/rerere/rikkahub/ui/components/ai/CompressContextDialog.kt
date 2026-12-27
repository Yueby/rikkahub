package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.Remove01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.LocalSheetCanSubmit
import me.rerere.rikkahub.ui.components.ui.animateSheetContentHeight

internal class CompressContextDraft(private val initialPrompt: String) {
    var additionalPrompt by mutableStateOf(initialPrompt)
    // 默认全部压缩，请求前缀与对话一致，缓存命中最好
    private val initialKeepRecentText = "0"
    var keepRecentText by mutableStateOf(initialKeepRecentText)

    val hasUnsavedChanges: Boolean
        get() = additionalPrompt != initialPrompt || keepRecentText != initialKeepRecentText
}

// 压缩上下文页，作为子页面嵌在加号 sheet 里
@Composable
internal fun CompressContextPage(
    draft: CompressContextDraft,
    isCurrent: () -> Boolean,
    onBack: () -> Unit,
    onConfirm: (additionalPrompt: String, keepRecentMessages: Int) -> Unit,
) {
    val keepRecentMessages = draft.keepRecentText.toIntOrNull() ?: 0
    var submitted by remember(draft) { mutableStateOf(false) }
    // AnimatedContent 退场时旧按钮仍可能收到点击，事件发生时再检查页面和草稿。
    val canSubmit = LocalSheetCanSubmit.current
    fun isActive() = !submitted && isCurrent() && canSubmit()
    val enabled = isActive()
    val requestBack = { if (isActive()) onBack() }

    // 确认后压缩在对话里后台进行，整层面板直接关掉：聊天页显示压缩中，停止生成可以取消
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 16.dp),
    ) {
        SheetHeader(
            title = stringResource(R.string.chat_page_compress_context_title),
            navigationIcon = {
                IconButton(
                    enabled = enabled,
                    onClick = requestBack,
                ) {
                    Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .animateSheetContentHeight()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = stringResource(R.string.chat_page_compress_context_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 4.dp),
            )

            // Additional context input
            OutlinedTextField(
                value = draft.additionalPrompt,
                onValueChange = { draft.additionalPrompt = it },
                enabled = enabled,
                label = {
                    Text(stringResource(R.string.chat_page_compress_additional_prompt))
                },
                placeholder = {
                    Text(stringResource(R.string.chat_page_compress_additional_prompt_hint))
                },
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                maxLines = 4,
            )

            Surface(
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.chat_page_compress_keep_recent),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            modifier = Modifier.weight(1f),
                        )
                        FilledTonalIconButton(
                            onClick = { draft.keepRecentText = (keepRecentMessages - 1).toString() },
                            enabled = keepRecentMessages > 0 && enabled,
                        ) {
                            Icon(
                                HugeIcons.Remove01,
                                contentDescription = stringResource(R.string.compress_context_decrease),
                            )
                        }
                        BasicTextField(
                            value = draft.keepRecentText,
                            onValueChange = { input ->
                                val digits = input.filter { it.isDigit() }.take(4)
                                draft.keepRecentText = digits.trimStart('0').ifEmpty { digits.take(1) }
                            },
                            enabled = enabled,
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            textStyle = MaterialTheme.typography.titleMediumEmphasized.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                                textAlign = TextAlign.Center,
                                fontFeatureSettings = "tnum",
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            modifier = Modifier
                                .padding(horizontal = 4.dp)
                                .width(56.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = RoundedCornerShape(12.dp),
                                )
                                .padding(vertical = 8.dp),
                        )
                        FilledTonalIconButton(
                            onClick = { draft.keepRecentText = (keepRecentMessages + 1).coerceAtMost(9999).toString() },
                            enabled = keepRecentMessages < 9999 && enabled,
                        ) {
                            Icon(
                                HugeIcons.Add01,
                                contentDescription = stringResource(R.string.compress_context_increase),
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.chat_page_compress_keep_recent_desc),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 16.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                enabled = enabled,
                onClick = requestBack,
            ) {
                Text(stringResource(R.string.cancel))
            }
            Button(
                enabled = enabled,
                onClick = {
                    if (isActive()) {
                        submitted = true
                        onConfirm(draft.additionalPrompt, draft.keepRecentText.toIntOrNull() ?: 0)
                    }
                },
            ) {
                Text(stringResource(R.string.confirm))
            }
        }
    }
}
