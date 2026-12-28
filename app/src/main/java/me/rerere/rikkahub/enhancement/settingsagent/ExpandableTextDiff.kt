package me.rerere.rikkahub.enhancement.settingsagent

import android.content.res.Resources
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEachIndexed
import com.github.difflib.DiffUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.ui.components.DotLoading
import me.rerere.ui.richtext.DIFF_WRAPPED_LINE_MAX_CHARS
import me.rerere.ui.richtext.DiffDisplayRow
import me.rerere.ui.richtext.DiffRowKind
import me.rerere.ui.richtext.ExpandableDiffView
import me.rerere.ui.richtext.chunkDiffLineForWrap
import me.rerere.ui.theme.semanticColors
import java.text.NumberFormat
import java.util.Locale

internal const val DEFAULT_DIFF_CONTEXT_LINES = 3
internal const val DEFAULT_EXPANDED_PATCH_DIFFS = 4
internal const val SYNC_DIFF_MAX_CHARS = 2_000
private const val MYERS_MAX_CHANGED_LINES = 600
private const val MYERS_MAX_COMPLEXITY = 120_000L
private const val LONG_SINGLE_LINE_FOCUS_THRESHOLD = 240
private const val LONG_LINE_CONTEXT_CHARS = 80
private const val LONG_LINE_OMIT_MIN_CHARS = 120

internal const val PATCH_DETAIL_INCOMPLETE_NOTICE = "此记录未保留完整对比内容"
internal const val PATCH_DETAIL_REDACTED_NOTICE = "已脱敏，不展示具体内容"
private const val PATCH_DETAIL_GENERATING_DIFF = "正在生成对比…"
private const val PATCH_DETAIL_COLLAPSE_CONTEXT = "收起未变更上下文"

internal sealed interface TextDiffBlock {
    data class Equal(
        val id: Int,
        val lines: List<String>,
    ) : TextDiffBlock

    data class Change(
        val id: Int,
        val removed: List<String>,
        val added: List<String>,
        val isApproximate: Boolean = false,
    ) : TextDiffBlock
}

internal data class TextDiffDocument(
    val blocks: List<TextDiffBlock>,
    val additions: Int,
    val deletions: Int,
) {
    val hasApproximateChanges = blocks.any { it is TextDiffBlock.Change && it.isApproximate }

    fun toDisplayRows(
        expandedContextIds: Set<Int>,
        contextLines: Int = DEFAULT_DIFF_CONTEXT_LINES,
    ): List<DiffDisplayRow> = buildList {
        blocks.forEachIndexed { blockIndex, block ->
            when (block) {
                is TextDiffBlock.Equal -> appendEqualBlock(
                    block = block,
                    isLeading = blockIndex == 0,
                    isTrailing = blockIndex == blocks.lastIndex,
                    expanded = block.id in expandedContextIds,
                    contextLines = contextLines,
                )

                is TextDiffBlock.Change -> appendChangeBlock(
                    block = block,
                    expandedContextIds = expandedContextIds,
                )
            }
        }
    }
}

private fun MutableList<DiffDisplayRow>.appendWrappedLines(
    kind: DiffRowKind,
    lines: List<String>,
) {
    for (line in lines) {
        chunkDiffLineForWrap(line, DIFF_WRAPPED_LINE_MAX_CHARS).forEachIndexed { idx, chunk ->
            add(DiffDisplayRow.Line(kind = kind, text = chunk, isContinuation = idx > 0))
        }
    }
}

private fun MutableList<DiffDisplayRow>.appendEqualBlock(
    block: TextDiffBlock.Equal,
    isLeading: Boolean,
    isTrailing: Boolean,
    expanded: Boolean,
    contextLines: Int,
) {
    val lines = block.lines
    if (lines.isEmpty()) return
    if (expanded) {
        appendWrappedLines(DiffRowKind.CONTEXT, lines)
        return
    }
    when {
        isLeading && isTrailing -> {
            appendWrappedLines(DiffRowKind.CONTEXT, lines)
        }

        isLeading -> {
            if (lines.size > contextLines) {
                val hidden = lines.size - contextLines
                add(DiffDisplayRow.CollapsedContext(block.id, formatExpandLinesLabel(hidden)))
                appendWrappedLines(DiffRowKind.CONTEXT, lines.subList(hidden, lines.size))
            } else {
                appendWrappedLines(DiffRowKind.CONTEXT, lines)
            }
        }

        isTrailing -> {
            if (lines.size > contextLines) {
                val hidden = lines.size - contextLines
                appendWrappedLines(DiffRowKind.CONTEXT, lines.subList(0, contextLines))
                add(DiffDisplayRow.CollapsedContext(block.id, formatExpandLinesLabel(hidden)))
            } else {
                appendWrappedLines(DiffRowKind.CONTEXT, lines)
            }
        }

        else -> {
            if (lines.size > contextLines * 2) {
                val hidden = lines.size - contextLines * 2
                appendWrappedLines(DiffRowKind.CONTEXT, lines.subList(0, contextLines))
                add(DiffDisplayRow.CollapsedContext(block.id, formatExpandLinesLabel(hidden)))
                appendWrappedLines(DiffRowKind.CONTEXT, lines.subList(lines.size - contextLines, lines.size))
            } else {
                appendWrappedLines(DiffRowKind.CONTEXT, lines)
            }
        }
    }
}

private fun MutableList<DiffDisplayRow>.appendChangeBlock(
    block: TextDiffBlock.Change,
    expandedContextIds: Set<Int>,
) {
    if (block.removed.size == 1 && block.added.size == 1) {
        val oldLine = block.removed[0]
        val newLine = block.added[0]
        if (maxOf(oldLine.length, newLine.length) > LONG_SINGLE_LINE_FOCUS_THRESHOLD &&
            appendFocusedLongSingleLine(block.id, oldLine, newLine, expandedContextIds)
        ) {
            return
        }
    }
    appendWrappedLines(DiffRowKind.REMOVED, block.removed)
    appendWrappedLines(DiffRowKind.ADDED, block.added)
}

/**
 * 对超长单行变更折叠前后大段未变更字符，默认直接定位到实际差异附近，点击可展开完整上下文。
 */
private fun MutableList<DiffDisplayRow>.appendFocusedLongSingleLine(
    blockId: Int,
    oldLine: String,
    newLine: String,
    expandedContextIds: Set<Int>,
): Boolean {
    var commonPrefix = 0
    val minLen = minOf(oldLine.length, newLine.length)
    while (commonPrefix < minLen && oldLine[commonPrefix] == newLine[commonPrefix]) {
        commonPrefix++
    }
    commonPrefix = oldLine.safeTextBoundary(commonPrefix)

    var commonSuffix = 0
    val maxSuffix = minLen - commonPrefix
    while (
        commonSuffix < maxSuffix &&
        oldLine[oldLine.length - 1 - commonSuffix] == newLine[newLine.length - 1 - commonSuffix]
    ) {
        commonSuffix++
    }
    if (commonSuffix > 0) {
        val safeStart = oldLine.safeTextBoundary(oldLine.length - commonSuffix, forward = true)
        commonSuffix = (oldLine.length - safeStart).coerceAtLeast(0)
    }

    val leadKeepStart = if (commonPrefix >= LONG_LINE_CONTEXT_CHARS + LONG_LINE_OMIT_MIN_CHARS) {
        oldLine.safeTextBoundary(commonPrefix - LONG_LINE_CONTEXT_CHARS)
    } else {
        0
    }
    val rawOmittedTrail = if (commonSuffix >= LONG_LINE_CONTEXT_CHARS + LONG_LINE_OMIT_MIN_CHARS) {
        commonSuffix - LONG_LINE_CONTEXT_CHARS
    } else {
        0
    }
    val oldEndIdx = if (rawOmittedTrail > 0) {
        oldLine.safeTextBoundary(oldLine.length - rawOmittedTrail, forward = true).coerceAtLeast(leadKeepStart)
    } else {
        oldLine.length
    }
    val actualOmittedTrail = (oldLine.length - oldEndIdx).coerceAtLeast(0)
    if (leadKeepStart == 0 && actualOmittedTrail == 0) return false

    val newEndIdx = (newLine.length - actualOmittedTrail).coerceAtLeast(leadKeepStart)
    val leadContextId = -(blockId * 2 + 1)
    val trailContextId = -(blockId * 2 + 2)
    val leadExpanded = leadContextId in expandedContextIds
    val trailExpanded = trailContextId in expandedContextIds

    if (leadKeepStart > 0) {
        if (leadExpanded) {
            appendWrappedLines(DiffRowKind.CONTEXT, listOf(oldLine.substring(0, leadKeepStart)))
        } else {
            add(DiffDisplayRow.CollapsedContext(leadContextId, formatExpandCharsLabel(leadKeepStart)))
        }
    }

    val leadEllipsis = if (leadKeepStart > 0 && !leadExpanded) "…" else ""
    val trailEllipsis = if (actualOmittedTrail > 0 && !trailExpanded) "…" else ""
    appendWrappedLines(
        DiffRowKind.REMOVED,
        listOf(leadEllipsis + oldLine.substring(leadKeepStart, oldEndIdx) + trailEllipsis),
    )
    appendWrappedLines(
        DiffRowKind.ADDED,
        listOf(leadEllipsis + newLine.substring(leadKeepStart, newEndIdx) + trailEllipsis),
    )

    if (actualOmittedTrail > 0) {
        if (trailExpanded) {
            appendWrappedLines(DiffRowKind.CONTEXT, listOf(oldLine.substring(oldEndIdx)))
        } else {
            add(DiffDisplayRow.CollapsedContext(trailContextId, formatExpandCharsLabel(actualOmittedTrail)))
        }
    }
    return true
}

private fun formatExpandLinesLabel(count: Int): String =
    "展开省略的 ${NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)} 行未变更上下文"

private fun formatExpandCharsLabel(count: Int): String =
    "展开省略的 ${NumberFormat.getIntegerInstance(Locale.getDefault()).format(count)} 字未变更内容"

internal fun isFastSyncDiff(before: String?, after: String?): Boolean =
    (before?.length ?: 0) + (after?.length ?: 0) <= SYNC_DIFF_MAX_CHARS

private fun splitLinesForDiff(before: String?, after: String?): Pair<List<String>, List<String>> {
    fun normalize(text: String): String = text.replace("\r\n", "\n").replace('\r', '\n')
    val normBefore = before?.let(::normalize)
    val normAfter = after?.let(::normalize)
    val stripSharedTrailingNewline = when {
        normBefore == null -> normAfter?.endsWith('\n') == true
        normAfter == null -> normBefore.endsWith('\n')
        else -> normBefore.endsWith('\n') && normAfter.endsWith('\n')
    }
    fun toLines(text: String?): List<String> {
        if (text.isNullOrEmpty()) return emptyList()
        val trimmed = if (stripSharedTrailingNewline && text.endsWith('\n')) text.dropLast(1) else text
        return if (trimmed.isEmpty()) listOf("") else trimmed.split('\n')
    }
    return toLines(normBefore) to toLines(normAfter)
}

/**
 * 构建可展开上下文的差异文档。
 * 先以线性时间裁剪公共前后缀行，再对受控规模的中间变化区执行 Myers diff，超预算时退回块级对比。
 */
internal fun buildExpandableTextDiff(before: String?, after: String?): TextDiffDocument? {
    if (before == null && after == null) return null
    if (before != null && after != null && before == after) return null

    val (oldLines, newLines) = splitLinesForDiff(before, after)
    if (oldLines == newLines) return null

    var prefix = 0
    while (prefix < oldLines.size && prefix < newLines.size && oldLines[prefix] == newLines[prefix]) {
        prefix++
    }
    var oldEnd = oldLines.size
    var newEnd = newLines.size
    while (oldEnd > prefix && newEnd > prefix && oldLines[oldEnd - 1] == newLines[newEnd - 1]) {
        oldEnd--
        newEnd--
    }
    if (prefix == oldEnd && prefix == newEnd) return null

    val rawBlocks = mutableListOf<TextDiffBlock>()
    var nextId = 0

    if (prefix > 0) {
        rawBlocks += TextDiffBlock.Equal(id = nextId++, lines = oldLines.subList(0, prefix).toList())
    }

    val oldMid = oldLines.subList(prefix, oldEnd)
    val newMid = newLines.subList(prefix, newEnd)
    if (oldMid.isEmpty() || newMid.isEmpty() ||
        oldMid.size + newMid.size > MYERS_MAX_CHANGED_LINES ||
        oldMid.size.toLong() * newMid.size.toLong() > MYERS_MAX_COMPLEXITY
    ) {
        rawBlocks += TextDiffBlock.Change(
            id = nextId++,
            removed = oldMid.toList(),
            added = newMid.toList(),
            isApproximate = oldMid.isNotEmpty() && newMid.isNotEmpty(),
        )
    } else {
        val patch = DiffUtils.diff(oldMid, newMid)
        val deltas = patch.deltas.sortedBy { it.source.position }
        var oldCursor = 0
        for (delta in deltas) {
            val srcPos = delta.source.position
            if (srcPos > oldCursor) {
                rawBlocks += TextDiffBlock.Equal(
                    id = nextId++,
                    lines = oldMid.subList(oldCursor, srcPos).toList(),
                )
            }
            val removed = delta.source.lines.toList()
            val added = delta.target.lines.toList()
            if (removed.isNotEmpty() || added.isNotEmpty()) {
                rawBlocks += TextDiffBlock.Change(
                    id = nextId++,
                    removed = removed,
                    added = added,
                )
            }
            oldCursor = srcPos + removed.size
        }
        if (oldCursor < oldMid.size) {
            rawBlocks += TextDiffBlock.Equal(
                id = nextId++,
                lines = oldMid.subList(oldCursor, oldMid.size).toList(),
            )
        }
    }

    if (oldEnd < oldLines.size) {
        rawBlocks += TextDiffBlock.Equal(id = nextId++, lines = oldLines.subList(oldEnd, oldLines.size).toList())
    }

    // 合并相邻的未变更区块，保证 Equal 与 Change 严格交替
    val merged = mutableListOf<TextDiffBlock>()
    var mergedId = 0
    for (block in rawBlocks) {
        val prev = merged.lastOrNull()
        if (block is TextDiffBlock.Equal && prev is TextDiffBlock.Equal) {
            merged[merged.lastIndex] = prev.copy(lines = prev.lines + block.lines)
        } else if (block is TextDiffBlock.Equal) {
            merged += block.copy(id = mergedId++)
        } else if (block is TextDiffBlock.Change) {
            merged += block.copy(id = mergedId++)
        }
    }

    var additions = 0
    var deletions = 0
    for (block in merged) {
        if (block is TextDiffBlock.Change) {
            additions += block.added.size
            deletions += block.removed.size
        }
    }
    if (additions == 0 && deletions == 0) return null
    return TextDiffDocument(blocks = merged, additions = additions, deletions = deletions)
}

internal sealed interface PatchDetailEntryState {
    data class Diff(
        val before: String?,
        val after: String?,
        val badgeOp: String?,
    ) : PatchDetailEntryState

    data class Unchanged(val displayValue: String?) : PatchDetailEntryState

    data class EmptyTextOp(
        val badgeOp: String?,
        val displayValue: String,
    ) : PatchDetailEntryState

    data class Redacted(val badgeOp: String?) : PatchDetailEntryState

    data class Incomplete(
        val badgeOp: String?,
        val structuralSummary: String? = null,
    ) : PatchDetailEntryState
}

internal fun resolvePatchDetailEntryState(
    diffs: List<SettingDiffItem>,
    index: Int,
    textChange: PatchTextChange?,
    settings: Settings,
    resources: Resources,
): PatchDetailEntryState {
    val diff = diffs[index]
    val badgeOp = diff.op.takeIf { it != "replace" }

    if (isSensitiveSettingsPath(diff.path)) {
        return PatchDetailEntryState.Redacted(badgeOp = badgeOp)
    }

    if (textChange != null) {
        if (textChange == PatchTextChange.Unchanged) return PatchDetailEntryState.Unchanged(displayValue = null)
        if (!isSafePatchTextChange(diff.path, textChange)) {
            return PatchDetailEntryState.Redacted(badgeOp = badgeOp)
        }
        // Adding an existing key replaces it. Removing one can restore a non-empty default.
        if (diff.op in listOf("add", "remove") && textChange.before != null && textChange.after != null) {
            return PatchDetailEntryState.Diff(textChange.before, textChange.after, badgeOp)
        }
        return when (diff.op) {
            "replace" -> when {
                textChange.before == null || textChange.after == null ->
                    PatchDetailEntryState.Incomplete(badgeOp = null)

                textChange.before == textChange.after ->
                    PatchDetailEntryState.Unchanged(
                        displayValue = textChange.after
                            .takeIf { it.length <= 120 && '\n' !in it && '\r' !in it }
                            ?.ifEmpty { resources.getString(R.string.tool_ui_list_files_empty) },
                    )

                else ->
                    PatchDetailEntryState.Diff(before = textChange.before, after = textChange.after, badgeOp = null)
            }

            "add" -> when {
                textChange.after == null -> PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
                textChange.after.isEmpty() -> PatchDetailEntryState.EmptyTextOp(
                    badgeOp = badgeOp,
                    displayValue = resources.getString(R.string.tool_ui_list_files_empty),
                )

                else -> PatchDetailEntryState.Diff(before = null, after = textChange.after, badgeOp = badgeOp)
            }

            "remove" -> when {
                textChange.before == null -> PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
                textChange.before.isEmpty() -> PatchDetailEntryState.EmptyTextOp(
                    badgeOp = badgeOp,
                    displayValue = resources.getString(R.string.tool_ui_list_files_empty),
                )

                else -> PatchDetailEntryState.Diff(before = textChange.before, after = null, badgeOp = badgeOp)
            }

            "merge" -> when {
                textChange.before != null && textChange.after != null && textChange.before != textChange.after ->
                    PatchDetailEntryState.Diff(before = textChange.before, after = textChange.after, badgeOp = badgeOp)

                textChange.before != null && textChange.before == textChange.after ->
                    PatchDetailEntryState.Unchanged(displayValue = null)

                else -> PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
            }

            else -> PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
        }
    }

    // 无逐项原文元数据时，批量修改同一路径或父子路径的端点摘要会失真，不伪造逐项 diff 或未变化标记。
    if (!diff.hasSummaries || isRepeatedOrOverlappingPatchPath(diffs, index)) {
        return PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
    }

    val hasBefore = !diff.beforeSummary.isMissingPatchSummary()
    val hasAfter = !diff.afterSummary.isMissingPatchSummary()
    val beforeFormatted = if (hasBefore) formatPatchValue(resources, settings, diff.path, diff.beforeSummary) else ""
    val afterFormatted = if (hasAfter) formatPatchValue(resources, settings, diff.path, diff.afterSummary) else ""

    val beforeRedacted = hasBefore && (
        beforeFormatted.isRedactedPatchValue() ||
            diff.beforeSummary.containsRedactionMarker() ||
            redactFreeTextSecrets(beforeFormatted) != beforeFormatted
        )
    val afterRedacted = hasAfter && (
        afterFormatted.isRedactedPatchValue() ||
            diff.afterSummary.containsRedactionMarker() ||
            redactFreeTextSecrets(afterFormatted) != afterFormatted
        )
    val relevantRedacted = when (diff.op) {
        "add" -> afterRedacted
        "remove" -> beforeRedacted
        else -> beforeRedacted || afterRedacted
    }
    if (relevantRedacted) {
        return PatchDetailEntryState.Redacted(badgeOp = badgeOp)
    }

    if (diff.unchanged) {
        return PatchDetailEntryState.Unchanged(
            displayValue = afterFormatted.takeUnless { isIncompletePatchValue(diff.afterSummary, it) },
        )
    }

    val beforeComplete = hasBefore && diff.beforeSummary.isCompletePatchScalar() &&
        !isIncompletePatchValue(diff.beforeSummary, beforeFormatted)
    val afterComplete = hasAfter && diff.afterSummary.isCompletePatchScalar() &&
        !isIncompletePatchValue(diff.afterSummary, afterFormatted)

    return when (diff.op) {
        "replace" -> {
            if (beforeComplete && afterComplete && beforeFormatted != afterFormatted) {
                PatchDetailEntryState.Diff(before = beforeFormatted, after = afterFormatted, badgeOp = null)
            } else {
                val structural = afterFormatted.takeIf { hasAfter && isStructuralPatchSummary(diff.afterSummary) }
                    ?: beforeFormatted.takeIf { hasBefore && isStructuralPatchSummary(diff.beforeSummary) }
                PatchDetailEntryState.Incomplete(badgeOp = null, structuralSummary = structural)
            }
        }

        "add" -> {
            if (afterComplete) {
                PatchDetailEntryState.Diff(before = null, after = afterFormatted, badgeOp = badgeOp)
            } else {
                val structural = afterFormatted.takeIf { hasAfter && isStructuralPatchSummary(diff.afterSummary) }
                PatchDetailEntryState.Incomplete(badgeOp = badgeOp, structuralSummary = structural)
            }
        }

        "remove" -> {
            if (beforeComplete) {
                PatchDetailEntryState.Diff(before = beforeFormatted, after = null, badgeOp = badgeOp)
            } else {
                val structural = beforeFormatted.takeIf { hasBefore && isStructuralPatchSummary(diff.beforeSummary) }
                PatchDetailEntryState.Incomplete(badgeOp = badgeOp, structuralSummary = structural)
            }
        }

        "merge" -> {
            val structural = afterFormatted.takeIf { hasAfter && isStructuralPatchSummary(diff.afterSummary) }
                ?: beforeFormatted.takeIf { hasBefore && isStructuralPatchSummary(diff.beforeSummary) }
            PatchDetailEntryState.Incomplete(badgeOp = badgeOp, structuralSummary = structural)
        }

        else -> PatchDetailEntryState.Incomplete(badgeOp = badgeOp)
    }
}

private data class PatchDetailOperation(
    val index: Int,
    val title: String,
    val state: PatchDetailEntryState,
)

private sealed interface AsyncTextDiffState {
    data object Loading : AsyncTextDiffState
    data class Ready(val document: TextDiffDocument?) : AsyncTextDiffState
}

@Composable
internal fun DiffIndexChip(index: Int) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
    ) {
        Text(
            text = "#${index + 1}",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = FontFamily.Monospace,
                fontFeatureSettings = "tnum",
                fontSize = 10.sp,
            ),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
internal fun DiffStatsRow(
    additions: Int,
    deletions: Int,
    showZeroAdditions: Boolean = false,
) {
    val colors = MaterialTheme.semanticColors
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (additions > 0 || showZeroAdditions) {
            Text(
                text = "+$additions",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = colors.success.foreground,
            )
        }
        if (deletions > 0) {
            Text(
                text = "-$deletions",
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = colors.error.foreground,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsPatchDetailBody(
    context: ToolUIContext,
    onNavigateToSnapshot: (String) -> Unit,
) {
    val settings = LocalSettings.current
    val resources = LocalResources.current
    val contentObj = context.content?.jsonObjectOrNull
    val diffs = rememberPatchDiffs(context)
    val snapshotId = contentObj.stringValue("snapshotId")?.takeIf { it.isNotBlank() }
    val note = contentObj.stringValue("note")?.takeIf { it.isNotBlank() }

    val operations = remember(context.tool, diffs, settings, resources.configuration.locales) {
        diffs.mapIndexed { index, diff ->
            val title = settingsPatchTargetTitle(diff.path, settings, compact = false) { resources.getString(it) }
            val textChange = context.tool.patchTextChange(index, diff)
            val state = resolvePatchDetailEntryState(
                diffs = diffs,
                index = index,
                textChange = textChange,
                settings = settings,
                resources = resources,
            )
            PatchDetailOperation(index = index, title = title, state = state)
        }
    }

    val diffIndices = remember(operations) {
        operations.filter { it.state is PatchDetailEntryState.Diff }.map { it.index }
    }
    var expandedDiffIndices by remember(context.tool.toolCallId, diffIndices) {
        mutableStateOf(diffIndices.take(DEFAULT_EXPANDED_PATCH_DIFFS).toSet())
    }
    val styles = rememberPatchDiffTextStyles()
    val showIndex = operations.size > 1

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (operations.isNotEmpty()) {
            if (diffIndices.size > DEFAULT_EXPANDED_PATCH_DIFFS) {
                val allExpanded = expandedDiffIndices.size == diffIndices.size
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.ex_agent_edit_hunk_count, diffIndices.size),
                        style = MaterialTheme.typography.titleSmallEmphasized.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    TextButton(
                        onClick = {
                            expandedDiffIndices = if (allExpanded) emptySet() else diffIndices.toSet()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (allExpanded) {
                                    R.string.ex_agent_edit_collapse_all
                                } else {
                                    R.string.ex_agent_edit_expand_all
                                },
                            ),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                operations.fastForEachIndexed { position, op ->
                    val shape = cardGroupItemShape(index = position, count = operations.size)
                    val styledTitle = remember(op.title, styles) {
                        buildAnnotatedString { appendPatchTargetTitle(op.title, styles) }
                    }
                    when (val state = op.state) {
                        is PatchDetailEntryState.Diff -> {
                            val isExpanded = op.index in expandedDiffIndices
                            PatchDiffOperationCard(
                                toolCallId = context.tool.toolCallId,
                                index = op.index,
                                styledTitle = styledTitle,
                                state = state,
                                showIndex = showIndex,
                                shape = shape,
                                expanded = isExpanded,
                                onToggle = {
                                    expandedDiffIndices = if (isExpanded) {
                                        expandedDiffIndices - op.index
                                    } else {
                                        expandedDiffIndices + op.index
                                    }
                                },
                            )
                        }

                        is PatchDetailEntryState.Unchanged -> {
                            PatchStatusOperationCard(
                                index = op.index,
                                styledTitle = styledTitle,
                                showIndex = showIndex,
                                shape = shape,
                                badgeOp = "unchanged",
                                primaryLine = null,
                                secondaryLine = state.displayValue,
                            )
                        }

                        is PatchDetailEntryState.EmptyTextOp -> {
                            PatchStatusOperationCard(
                                index = op.index,
                                styledTitle = styledTitle,
                                showIndex = showIndex,
                                shape = shape,
                                badgeOp = state.badgeOp,
                                primaryLine = null,
                                secondaryLine = state.displayValue,
                            )
                        }

                        is PatchDetailEntryState.Redacted -> {
                            PatchStatusOperationCard(
                                index = op.index,
                                styledTitle = styledTitle,
                                showIndex = showIndex,
                                shape = shape,
                                badgeOp = state.badgeOp,
                                primaryLine = null,
                                secondaryLine = PATCH_DETAIL_REDACTED_NOTICE,
                            )
                        }

                        is PatchDetailEntryState.Incomplete -> {
                            PatchStatusOperationCard(
                                index = op.index,
                                styledTitle = styledTitle,
                                showIndex = showIndex,
                                shape = shape,
                                badgeOp = state.badgeOp,
                                primaryLine = state.structuralSummary,
                                secondaryLine = PATCH_DETAIL_INCOMPLETE_NOTICE,
                            )
                        }
                    }
                }
            }
        }

        if (snapshotId != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SnapshotJumpChip(
                    snapshotId = snapshotId,
                    label = stringResource(R.string.ex_agent_snapshot),
                    actionLabel = stringResource(R.string.ex_agent_open_restore),
                    onClick = { onNavigateToSnapshot(snapshotId) },
                )
            }
        }

        if (note != null) {
            val localizedNote = if (note.contains("Existing persisted conversations", ignoreCase = true)) {
                stringResource(R.string.ex_agent_settings_apply_to_new_chats)
            } else {
                note
            }
            Text(
                text = localizedNote,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PatchDiffOperationCard(
    toolCallId: String,
    index: Int,
    styledTitle: AnnotatedString,
    state: PatchDetailEntryState.Diff,
    showIndex: Boolean,
    shape: Shape,
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    val fastSync = remember(state.before, state.after) {
        isFastSyncDiff(state.before, state.after)
    }
    val diffState: AsyncTextDiffState? = if (!expanded) {
        null
    } else if (fastSync) {
        val doc = remember(state.before, state.after) {
            buildExpandableTextDiff(state.before, state.after)
        }
        AsyncTextDiffState.Ready(doc)
    } else {
        val asyncState by produceState<AsyncTextDiffState>(
            initialValue = AsyncTextDiffState.Loading,
            state.before,
            state.after,
        ) {
            val computed = withContext(Dispatchers.Default) {
                buildExpandableTextDiff(state.before, state.after)
            }
            value = AsyncTextDiffState.Ready(computed)
        }
        asyncState
    }

    var expandedContextIds by remember(toolCallId, index, state.before, state.after) {
        mutableStateOf(emptySet<Int>())
    }
    val readyDoc = (diffState as? AsyncTextDiffState.Ready)?.document

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onToggle)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showIndex) {
                    DiffIndexChip(index = index)
                }
                Text(
                    text = styledTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (state.badgeOp != null) {
                    PatchOpBadge(op = state.badgeOp, shape = CircleShape)
                }
                if (readyDoc != null && !readyDoc.hasApproximateChanges) {
                    DiffStatsRow(
                        additions = readyDoc.additions,
                        deletions = readyDoc.deletions,
                    )
                }
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (diffState) {
                        null, AsyncTextDiffState.Loading -> {
                            Row(
                                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                DotLoading(size = 8.dp)
                                Text(
                                    text = PATCH_DETAIL_GENERATING_DIFF,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        is AsyncTextDiffState.Ready -> {
                            val doc = diffState.document
                            if (doc != null) {
                                val rows = remember(doc, expandedContextIds) {
                                    doc.toDisplayRows(expandedContextIds)
                                }
                                ExpandableDiffView(
                                    rows = rows,
                                    onExpandContext = { contextId ->
                                        expandedContextIds = expandedContextIds + contextId
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    softWrap = true,
                                )
                                if (expandedContextIds.isNotEmpty()) {
                                    Text(
                                        text = PATCH_DETAIL_COLLAPSE_CONTEXT,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .align(Alignment.End)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { expandedContextIds = emptySet() }
                                            .padding(horizontal = 6.dp, vertical = 3.dp),
                                    )
                                }
                            } else {
                                Text(
                                    text = stringResource(R.string.ex_agent_edit_no_visual_diff),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PatchStatusOperationCard(
    index: Int,
    styledTitle: AnnotatedString,
    showIndex: Boolean,
    shape: Shape,
    badgeOp: String?,
    primaryLine: String?,
    secondaryLine: String?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showIndex) {
                    DiffIndexChip(index = index)
                }
                Text(
                    text = styledTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                if (badgeOp != null) {
                    PatchOpBadge(op = badgeOp, shape = CircleShape)
                }
            }
            if (!primaryLine.isNullOrBlank()) {
                Text(
                    text = primaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            if (!secondaryLine.isNullOrBlank()) {
                Text(
                    text = secondaryLine,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
