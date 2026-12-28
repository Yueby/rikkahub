package me.rerere.ui.richtext

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.ui.theme.SemanticColors
import me.rerere.ui.theme.semanticColors
import java.text.NumberFormat
import java.util.Locale

private const val LAZY_DIFF_THRESHOLD = 80

private val HUNK_HEADER_REGEX = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@.*$""")

private fun formatDiffCount(count: Int): String =
    NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)

/** 软换行模式下单个渲染分段的最大字符数，避免单段超长文本造成排版卡顿 */
const val DIFF_WRAPPED_LINE_MAX_CHARS = 800

/** unified diff 的增删行数统计 */
data class DiffStats(val additions: Int, val deletions: Int)

fun parseDiffStats(diff: String): DiffStats {
    var additions = 0
    var deletions = 0
    val lines = diff.lines()
    val hasLeadingFileHeader = lines.size >= 2 &&
        lines[0].startsWith("---") && lines[1].startsWith("+++")
    var inHunk = false
    for ((index, line) in lines.withIndex()) {
        if (!inHunk && hasLeadingFileHeader && index < 2) continue
        if (HUNK_HEADER_REGEX.matches(line) || (!inHunk && line.startsWith("@@"))) {
            inHunk = true
            continue
        }
        if (!inHunk && (line.startsWith("+++") || line.startsWith("---"))) continue
        when {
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
 * 将超长单行按自然标点或安全 UTF-16 边界切分为软换行分段，避免详情页超过单行截断上限时丢失后续差异。
 */
fun chunkDiffLineForWrap(
    text: String,
    maxChars: Int = DIFF_WRAPPED_LINE_MAX_CHARS,
): List<String> {
    val limit = maxChars.coerceAtLeast(2)
    if (text.length <= limit) return listOf(text)
    val result = mutableListOf<String>()
    var start = 0
    while (start < text.length) {
        val remaining = text.length - start
        if (remaining <= limit) {
            result.add(text.substring(start))
            break
        }
        var end = start + limit
        if (text[end - 1].isHighSurrogate() && end < text.length && text[end].isLowSurrogate()) {
            end--
        }
        val minBreak = start + (limit * 4) / 5
        var naturalBreak = -1
        for (i in end - 1 downTo minBreak) {
            val ch = text[i]
            if (ch == ' ' || ch == '\t' || ch in "。，、；：！？,.;:") {
                naturalBreak = i + 1
                break
            }
        }
        val cut = if (naturalBreak > start) naturalBreak else end
        val safeCut = if (cut > start) cut else (start + 1).coerceAtMost(text.length)
        result.add(text.substring(start, safeCut))
        start = safeCut
    }
    return result
}

enum class DiffRowKind {
    ADDED,
    REMOVED,
    CONTEXT,
    HUNK_HEADER,
    FILE_HEADER,
}

sealed interface DiffDisplayRow {
    data class Line(
        val kind: DiffRowKind,
        val text: String,
        val isContinuation: Boolean = false,
    ) : DiffDisplayRow

    data class CollapsedContext(
        val id: Int,
        val label: String,
    ) : DiffDisplayRow

    data class ContextSeparator(
        val label: String,
    ) : DiffDisplayRow
}

/**
 * 将 unified diff 文本解析为结构化展示行。
 * 默认隐藏技术性的 `@@ -a,b +c,d @@` 区块头，并在多个区块之间插入简洁的上下文分隔行。
 */
fun parseUnifiedDiffRows(
    diff: String,
    showFileHeader: Boolean = true,
    showHunkHeader: Boolean = false,
    wrapLongLines: Boolean = true,
): List<DiffDisplayRow> {
    val lines = diff.lines()
    val hasLeadingFileHeader = lines.size >= 2 &&
        lines[0].startsWith("---") && lines[1].startsWith("+++")
    var inHunk = false
    var prevOldEnd: Int? = null

    fun MutableList<DiffDisplayRow>.appendLine(kind: DiffRowKind, body: String) {
        if (wrapLongLines) {
            chunkDiffLineForWrap(body).forEachIndexed { idx, chunk ->
                add(DiffDisplayRow.Line(kind = kind, text = chunk, isContinuation = idx > 0))
            }
        } else {
            add(DiffDisplayRow.Line(kind = kind, text = body))
        }
    }

    return buildList {
        for ((index, line) in lines.withIndex()) {
            if (!inHunk && hasLeadingFileHeader && index < 2) {
                if (showFileHeader) {
                    add(DiffDisplayRow.Line(DiffRowKind.FILE_HEADER, line))
                }
                continue
            }

            val hunkMatch = HUNK_HEADER_REGEX.matchEntire(line)
            if (hunkMatch != null || (!inHunk && line.startsWith("@@"))) {
                val oldStart = hunkMatch?.groupValues?.get(1)?.toIntOrNull()
                val oldCount = hunkMatch?.groupValues?.get(2)?.let {
                    if (it.isEmpty()) 1 else it.toIntOrNull()
                }
                if (showHunkHeader) {
                    add(DiffDisplayRow.Line(DiffRowKind.HUNK_HEADER, line))
                } else if (inHunk) {
                    val omitted = if (prevOldEnd != null && oldStart != null) {
                        (oldStart - prevOldEnd).coerceAtLeast(0)
                    } else {
                        null
                    }
                    val label = if (omitted != null && omitted > 0) {
                        "省略 ${formatDiffCount(omitted)} 行未变更上下文"
                    } else {
                        "省略未变更上下文"
                    }
                    add(DiffDisplayRow.ContextSeparator(label))
                }
                inHunk = true
                prevOldEnd = if (oldStart != null && oldCount != null) oldStart + oldCount else null
                continue
            }

            if (!inHunk && (line.startsWith("+++") || line.startsWith("---"))) {
                if (showFileHeader) {
                    add(DiffDisplayRow.Line(DiffRowKind.FILE_HEADER, line))
                }
                continue
            }

            if (line == "\\ No newline at end of file") continue

            when {
                line.startsWith("+") -> appendLine(DiffRowKind.ADDED, line.drop(1))
                line.startsWith("-") -> appendLine(DiffRowKind.REMOVED, line.drop(1))
                else -> appendLine(DiffRowKind.CONTEXT, if (line.startsWith(" ")) line.drop(1) else line)
            }
        }
    }
}

/**
 * 渲染 unified diff 文本，视觉与 [ExpandableDiffView] 统一。
 * 默认隐藏技术性的 `@@` 区块头并启用安全软换行，较长的完整差异在有界区域内按需加载。
 *
 * @param maxLines 最多渲染的行数, 超出部分折叠为一行提示
 * @param showFileHeader 是否渲染开头的 `---`/`+++` 文件头
 * @param showHunkHeader 是否渲染 `@@ -... @@` 区块头，默认隐藏
 * @param softWrap 是否对行内容启用安全软换行
 */
@Composable
fun DiffView(
    diff: String,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
    showFileHeader: Boolean = true,
    showHunkHeader: Boolean = false,
    softWrap: Boolean = true,
) {
    val allRows = remember(diff, showFileHeader, showHunkHeader, softWrap) {
        parseUnifiedDiffRows(
            diff = diff,
            showFileHeader = showFileHeader,
            showHunkHeader = showHunkHeader,
            wrapLongLines = softWrap,
        )
    }
    val visibleRows = remember(allRows, maxLines) {
        if (maxLines == Int.MAX_VALUE) allRows else allRows.take(maxLines)
    }
    val truncated = (allRows.size - visibleRows.size).coerceAtLeast(0)
    ExpandableDiffView(
        rows = visibleRows,
        onExpandContext = {},
        modifier = modifier,
        softWrap = softWrap,
        footerText = if (truncated > 0) "… +$truncated lines" else null,
    )
}

/**
 * 渲染支持省略上下文展开与安全长行换行的结构化差异视图。
 */
@Composable
fun ExpandableDiffView(
    rows: List<DiffDisplayRow>,
    onExpandContext: (Int) -> Unit,
    modifier: Modifier = Modifier,
    softWrap: Boolean = true,
    footerText: String? = null,
) {
    val colors = MaterialTheme.semanticColors
    val baseContainer = modifier
        .clip(RoundedCornerShape(8.dp))
        .background(MaterialTheme.colorScheme.surfaceContainerLow)

    if (rows.size > LAZY_DIFF_THRESHOLD) {
        LazyColumn(
            modifier = baseContainer
                .then(
                    if (!softWrap) {
                        Modifier.horizontalScroll(rememberScrollState())
                    } else {
                        Modifier.fillMaxWidth()
                    }
                )
                .heightIn(max = 360.dp)
                .padding(vertical = 4.dp),
        ) {
            items(rows) { row ->
                ExpandableDiffRow(
                    row = row,
                    colors = colors,
                    softWrap = softWrap,
                    onExpandContext = onExpandContext,
                )
            }
            if (footerText != null) {
                item { DiffFooterLine(footerText, colors) }
            }
        }
        return
    }

    Column(
        modifier = baseContainer
            .then(
                if (!softWrap) {
                    Modifier
                        .horizontalScroll(rememberScrollState())
                        .width(IntrinsicSize.Max)
                } else {
                    Modifier.fillMaxWidth()
                }
            )
            .padding(vertical = 4.dp),
    ) {
        rows.fastForEach { row ->
            ExpandableDiffRow(
                row = row,
                colors = colors,
                softWrap = softWrap,
                onExpandContext = onExpandContext,
            )
        }
        if (footerText != null) {
            DiffFooterLine(footerText, colors)
        }
    }
}

@Composable
private fun DiffFooterLine(text: String, colors: SemanticColors) {
    Text(
        text = text,
        color = colors.muted,
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        lineHeight = 16.sp,
        modifier = Modifier.padding(horizontal = 8.dp),
    )
}

@Composable
private fun ExpandableDiffRow(
    row: DiffDisplayRow,
    colors: SemanticColors,
    softWrap: Boolean,
    onExpandContext: (Int) -> Unit,
) {
    when (row) {
        is DiffDisplayRow.Line -> {
            val (textColor, background) = when (row.kind) {
                DiffRowKind.FILE_HEADER -> colors.muted to Color.Transparent
                DiffRowKind.HUNK_HEADER -> colors.info.foreground to Color.Transparent
                DiffRowKind.ADDED -> colors.success.foreground to colors.success.container
                DiffRowKind.REMOVED -> colors.error.foreground to colors.error.container
                DiffRowKind.CONTEXT -> MaterialTheme.colorScheme.onSurface to Color.Transparent
            }
            val displayText = remember(row, softWrap) {
                val raw = when {
                    row.isContinuation -> " ${row.text}"
                    row.kind == DiffRowKind.ADDED -> "+${row.text}"
                    row.kind == DiffRowKind.REMOVED -> "-${row.text}"
                    row.kind == DiffRowKind.CONTEXT -> " ${row.text}"
                    else -> row.text
                }
                val safe = if (softWrap) raw else truncateDiffLine(raw)
                safe.ifEmpty { " " }
            }
            Text(
                text = displayText,
                color = textColor,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 16.sp,
                softWrap = softWrap,
                modifier = Modifier
                    .fillMaxWidth()
                    .background(background)
                    .padding(horizontal = 8.dp),
            )
        }

        is DiffDisplayRow.CollapsedContext -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable { onExpandContext(row.id) }
                    .padding(horizontal = 8.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(12.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = row.label,
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontWeight = FontWeight.Medium,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }

        is DiffDisplayRow.ContextSeparator -> {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = row.label,
                    color = colors.muted,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        fontFeatureSettings = "tnum",
                    ),
                )
            }
        }
    }
}
