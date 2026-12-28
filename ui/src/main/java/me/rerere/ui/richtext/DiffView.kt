package me.rerere.ui.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import me.rerere.ui.theme.SemanticColors
import me.rerere.ui.theme.semanticColors

private const val LAZY_DIFF_THRESHOLD = 80

/** unified diff 的增删行数统计 */
data class DiffStats(val additions: Int, val deletions: Int)

fun parseDiffStats(diff: String): DiffStats {
    var additions = 0
    var deletions = 0
    diff.lineSequence().forEach { line ->
        when {
            line.startsWith("+++") || line.startsWith("---") -> {}
            line.startsWith("+") -> additions++
            line.startsWith("-") -> deletions++
        }
    }
    return DiffStats(additions, deletions)
}

/** 单行最多显示的字符数 */
internal const val DIFF_LINE_MAX_CHARS = 1000

/**
 * 截断超长行 (如 base64 资源、压缩过的 JS), 末尾标出省略的字符数
 *
 * Compose 的 Constraints 最多只能表示约 26 万像素的宽度, 整行渲染会在测量时崩溃
 */
internal fun truncateDiffLine(line: String, maxChars: Int = DIFF_LINE_MAX_CHARS): String {
    if (line.length <= maxChars) return line
    // 不从 surrogate pair 中间切开
    val end = if (line[maxChars - 1].isHighSurrogate()) maxChars - 1 else maxChars
    return "${line.substring(0, end)}… +${line.length - end} chars"
}

/**
 * 渲染 unified diff 文本。较长的完整差异在有界区域内按需加载，摘要仍由调用方限制行数。
 *
 * 超过 [DIFF_LINE_MAX_CHARS] 的行只显示开头部分
 *
 * @param maxLines 最多渲染的行数, 超出部分折叠为一行提示
 * @param showFileHeader 是否渲染开头的 `---`/`+++` 文件头
 */
@Composable
fun DiffView(
    diff: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    showFileHeader: Boolean = true,
) {
    val allLines = remember(diff, showFileHeader) {
        val lines = diff.lines()
        if (!showFileHeader && lines.size >= 2 &&
            lines[0].startsWith("---") && lines[1].startsWith("+++")
        ) {
            lines.drop(2)
        } else {
            lines
        }
    }
    val colors = MaterialTheme.semanticColors
    val container = modifier
        .clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerLow)
        .horizontalScroll(rememberScrollState())
    if (allLines.size > LAZY_DIFF_THRESHOLD && allLines.size <= maxLines) {
        LazyColumn(
            modifier = container.heightIn(max = 360.dp).padding(vertical = 4.dp),
        ) {
            items(allLines) { line -> DiffLine(line, colors) }
        }
        return
    }

    val lines = remember(allLines, maxLines) { allLines.take(maxLines) }
    val truncated = allLines.size - lines.size
    Column(
        modifier = container
            .width(IntrinsicSize.Max)
            .padding(vertical = 4.dp),
    ) {
        lines.fastForEach { line ->
            DiffLine(line, colors)
        }
        if (truncated > 0) {
            Text(
                text = "… +$truncated lines",
                color = colors.muted,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun DiffLine(line: String, colors: SemanticColors) {
    val (textColor, background) = when {
        line.startsWith("+++") || line.startsWith("---") ->
            colors.muted to Color.Transparent

        line.startsWith("@@") ->
            colors.info.foreground to Color.Transparent

        line.startsWith("+") ->
            colors.success.foreground to colors.success.container

        line.startsWith("-") ->
            colors.error.foreground to colors.error.container

        else ->
            MaterialTheme.colorScheme.onSurface to Color.Transparent
    }
    Text(
        text = remember(line) { truncateDiffLine(line).ifEmpty { " " } },
        color = textColor,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        softWrap = false,
        modifier = Modifier
            .fillMaxWidth()
            .background(background)
            .padding(horizontal = 8.dp),
    )
}
