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

// 压缩上下文页，作为子页面嵌在加号 sheet 里
@Composable
internal fun CompressContextPage(
    initialPrompt: String,
    onBack: () -> Unit,
    onConfirm: (additionalPrompt: String, keepRecentMessages: Int) -> Unit,
) {
    var additionalPrompt by remember { mutableStateOf(initialPrompt) }
    // 默认全部压缩，请求前缀与对话一致，缓存命中最好
    var keepRecentText by remember { mutableStateOf("0") }
    val keepRecentMessages = keepRecentText.toIntOrNull() ?: 0
    var submitted by remember { mutableStateOf(false) }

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
                    enabled = !submitted,
                    onClick = {
                        if (!submitted) {
                            submitted = true
                            onBack()
                        }
                    },
                ) {
                    Icon(HugeIcons.ArrowLeft01, contentDescription = stringResource(R.string.back))
                }
            },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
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
                value = additionalPrompt,
                onValueChange = { additionalPrompt = it },
                enabled = !submitted,
                label = {
                    Text(stringResource(R.string.chat_page_compress_additional_prompt))
                },
                placeholder = {
                    Text(stringResource(R.string.chat_page_compress_additional_prompt_hint))
                },
                shape = MaterialTheme.shapes.large,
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
                            onClick = { keepRecentText = (keepRecentMessages - 1).toString() },
                            enabled = keepRecentMessages > 0 && !submitted,
                        ) {
                            Icon(
                                HugeIcons.Remove01,
                                contentDescription = stringResource(R.string.compress_context_decrease),
                            )
                        }
                        BasicTextField(
                            value = keepRecentText,
                            onValueChange = { input ->
                                val digits = input.filter { it.isDigit() }.take(4)
                                keepRecentText = digits.trimStart('0').ifEmpty { digits.take(1) }
                            },
                            enabled = !submitted,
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
                            onClick = { keepRecentText = (keepRecentMessages + 1).coerceAtMost(9999).toString() },
                            enabled = keepRecentMessages < 9999 && !submitted,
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
                enabled = !submitted,
                onClick = {
                    if (!submitted) {
                        submitted = true
                        onBack()
                    }
                },
            ) {
                Text(stringResource(R.string.cancel))
            }
            Button(
                enabled = !submitted,
                onClick = {
                    if (!submitted) {
                        submitted = true
                        onConfirm(additionalPrompt, keepRecentMessages)
                    }
                },
            ) {
                Text(stringResource(R.string.confirm))
            }
        }
    }
}
