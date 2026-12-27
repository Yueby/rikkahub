package me.rerere.rikkahub.enhancement.reliability

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Clean
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.theme.CustomColors
import kotlin.math.roundToInt

@Composable
fun PromptDebugSheet(
    conversationId: String,
    onDismiss: () -> Unit,
) {
    var refreshKey by remember(conversationId) { mutableIntStateOf(0) }
    val diagnosis = remember(conversationId, refreshKey) {
        PromptDebugCache.diagnose(conversationId)
    }
    var expandedIndices by remember(conversationId, refreshKey) {
        mutableStateOf(emptySet<Int>())
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        if (diagnosis == null) {
            PromptDebugEmptyState(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 28.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.85f),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 0.dp,
                    bottom = 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item(key = "header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_reliability_prompt_cache),
                            style = MaterialTheme.typography.titleLargeEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        TextButton(
                            onClick = {
                                PromptDebugCache.clear(conversationId)
                                refreshKey++
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.Clean,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(stringResource(R.string.ex_reliability_clear))
                        }
                    }
                }

                item(key = "overview") {
                    PromptDebugOverviewCard(diagnosis = diagnosis)
                }

                item(key = "cache_trend") {
                    Spacer(Modifier.height(10.dp))
                    PromptCacheTrendCard(diagnosis)
                }

                if (diagnosis.tokenBreakdown.totalTokens > 0) {
                    item(key = "breakdown_spacer") {
                        Spacer(Modifier.height(10.dp))
                    }
                    item(key = "token_breakdown") {
                        PromptTokenBreakdownCard(breakdown = diagnosis.tokenBreakdown)
                    }
                }

                if (diagnosis.beforeSnippet != null || diagnosis.afterSnippet != null) {
                    item(key = "diff_spacer") {
                        Spacer(Modifier.height(14.dp))
                    }
                    item(key = "diff_header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.ex_reliability_compare_snippets),
                                style = MaterialTheme.typography.titleSmallEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            diagnosis.divergenceIndex?.let { idx ->
                                Text(
                                    text = stringResource(R.string.ex_reliability_divergence_position, idx),
                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                    item(key = "diff_card") {
                        PromptDebugDiffCard(
                            beforeSnippet = diagnosis.beforeSnippet,
                            afterSnippet = diagnosis.afterSnippet,
                        )
                    }
                }

                item(key = "messages_spacer") {
                    Spacer(Modifier.height(14.dp))
                }

                item(key = "messages_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 4.dp, end = 4.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.ex_reliability_prefix_details),
                            style = MaterialTheme.typography.titleSmallEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.ex_reliability_message_count, diagnosis.messages.size),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                itemsIndexed(
                    items = diagnosis.messages,
                    key = { _, item -> "msg:${item.index}" },
                ) { idx, item ->
                    val expanded = item.index in expandedIndices
                    DiagnosedMessageCard(
                        item = item,
                        index = idx,
                        count = diagnosis.messages.size,
                        isDivergencePoint = diagnosis.divergenceIndex == item.index,
                        expanded = expanded,
                        onToggleExpand = {
                            expandedIndices = if (expanded) {
                                expandedIndices - item.index
                            } else {
                                expandedIndices + item.index
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun PromptDebugEmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .background(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = MaterialShapes.Cookie9Sided.toShape(),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = HugeIcons.DashboardSpeed02,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.ex_reliability_no_cache_records),
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Text(
                text = stringResource(R.string.ex_reliability_no_cache_records_description),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun PromptDebugOverviewCard(diagnosis: PromptCacheDiagnosis) {
    val badge = divergenceBadgeStyle(diagnosis.divergenceKind)
    val hitRateColor = when (diagnosis.divergenceKind) {
        PrefixDivergenceKind.APPEND_ONLY -> MaterialTheme.colorScheme.primary
        PrefixDivergenceKind.PREFIX_APPENDED -> MaterialTheme.colorScheme.tertiary
        PrefixDivergenceKind.FIRST_REQUEST -> MaterialTheme.colorScheme.onSurface
        PrefixDivergenceKind.CONTENT_CHANGED,
        PrefixDivergenceKind.INSERTED_OR_REMOVED,
        -> MaterialTheme.colorScheme.error
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "${diagnosis.hitRatePercent}%",
                        style = MaterialTheme.typography.displaySmallEmphasized.copy(
                            fontFeatureSettings = "tnum",
                        ),
                        color = hitRateColor,
                    )
                    Text(
                        text = stringResource(R.string.ex_reliability_estimated_hit_rate),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusBadge(
                    text = badge.label,
                    containerColor = badge.containerColor,
                    contentColor = badge.contentColor,
                )
            }

            LinearProgressIndicator(
                progress = { (diagnosis.hitRatePercent / 100f).coerceIn(0f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp),
                color = hitRateColor,
                trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                strokeCap = StrokeCap.Round,
            )

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ) {
                Text(
                    text = diagnosis.modelId,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = FontFamily.Monospace,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                MetricTile(
                    label = stringResource(R.string.ex_reliability_prefix_messages),
                    value = stringResource(R.string.ex_reliability_prefix_message_count, diagnosis.commonPrefixMessages, diagnosis.currentCount),
                    modifier = Modifier.weight(1f),
                )
                MetricTile(
                    label = stringResource(R.string.ex_reliability_estimated_tokens),
                    value = "~${diagnosis.estimatedPrefixTokens} / ~${diagnosis.estimatedTotalTokens} tok",
                    modifier = Modifier.weight(1f),
                )
            }

            diagnosis.toolDeclarations?.takeIf { it.count > 0 }?.let { metrics ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Tools,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = stringResource(
                                R.string.ex_reliability_tool_declaration_stats,
                                metrics.count,
                                metrics.utf8Bytes,
                                metrics.estimatedTokens,
                                metrics.duplicateDescriptionCount,
                            ),
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = localizedDivergenceSummary(diagnosis),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                )
            }
        }
    }
}

@Composable
private fun PromptCacheTrendCard(diagnosis: PromptCacheDiagnosis) {
    val trend = diagnosis.trend
    val measured = trend.filter { it.divergenceKind != PrefixDivergenceKind.FIRST_REQUEST }
    val average = if (measured.isEmpty()) 0 else measured.map { it.hitRatePercent }.average().roundToInt()
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.ex_reliability_cache_trend),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Row(
                modifier = Modifier.fillMaxWidth().height(40.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                trend.forEach { point ->
                    val style = divergenceBadgeStyle(point.divergenceKind)
                    Box(
                        Modifier.weight(1f)
                            .height((40 * point.hitRatePercent.coerceIn(0, 100) / 100f).coerceAtLeast(3f).dp)
                            .background(style.containerColor, CircleShape),
                    )
                }
            }
            if (measured.isNotEmpty()) {
                Text(
                    stringResource(R.string.ex_reliability_average_hit_rate, average),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(
                stringResource(R.string.ex_reliability_cumulative_reuse, diagnosis.cumulativeSavedTokens),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PromptTokenBreakdownCard(breakdown: PromptTokenBreakdown) {
    val segments = listOf(
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_system),
            tokens = breakdown.systemTokens,
            color = MaterialTheme.colorScheme.primary,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_memory),
            tokens = breakdown.memoryTokens,
            color = MaterialTheme.colorScheme.tertiary,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_lorebook),
            tokens = breakdown.lorebookTokens,
            color = MaterialTheme.colorScheme.tertiaryContainer,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_extensions),
            tokens = breakdown.extensionTokens,
            color = MaterialTheme.colorScheme.primaryContainer,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_documents_media),
            tokens = breakdown.documentTokens,
            color = MaterialTheme.colorScheme.secondary,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_tool_calls),
            tokens = breakdown.toolTokens,
            color = MaterialTheme.colorScheme.error,
        ),
        TokenBreakdownSegment(
            label = stringResource(R.string.ex_reliability_conversation_history),
            tokens = breakdown.historyTokens,
            color = MaterialTheme.colorScheme.outline,
        ),
    ).filter { it.tokens > 0 }

    if (segments.isEmpty() || breakdown.totalTokens <= 0) return

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(R.string.ex_reliability_context_token_breakdown),
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "~${breakdown.totalTokens} tok",
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val minSegmentWeight = breakdown.totalTokens * 0.015f
                segments.forEach { segment ->
                    Box(
                        modifier = Modifier
                            .weight(segment.tokens.toFloat().coerceAtLeast(minSegmentWeight))
                            .fillMaxHeight()
                            .background(segment.color),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                segments.forEach { segment ->
                    val rawPercent = (segment.tokens * 100.0) / breakdown.totalTokens
                    val percentText = if (rawPercent < 1.0) "<1%" else "${rawPercent.roundToInt()}%"
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(segment.color),
                            )
                            Text(
                                text = segment.label,
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                            )
                            Text(
                                text = "~${segment.tokens} tok · $percentText",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class TokenBreakdownSegment(
    val label: String,
    val tokens: Int,
    val color: Color,
)

@Composable
private fun MetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PromptDebugDiffCard(
    beforeSnippet: String?,
    afterSnippet: String?,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = CustomColors.listItemColors.containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (beforeSnippet != null) {
                DiffSnippetBlock(
                    label = stringResource(R.string.ex_reliability_previous),
                    snippet = beforeSnippet,
                    badgeContainerColor = MaterialTheme.colorScheme.errorContainer,
                    badgeContentColor = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
            if (afterSnippet != null) {
                DiffSnippetBlock(
                    label = stringResource(R.string.ex_reliability_current),
                    snippet = afterSnippet,
                    badgeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    badgeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
    }
}

@Composable
private fun DiffSnippetBlock(
    label: String,
    snippet: String,
    badgeContainerColor: Color,
    badgeContentColor: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        StatusBadge(
            text = label,
            containerColor = badgeContainerColor,
            contentColor = badgeContentColor,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            SelectionContainer {
                Text(
                    text = snippet,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        lineHeight = 16.sp,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun DiagnosedMessageCard(
    item: DiagnosedMessage,
    index: Int,
    count: Int,
    isDivergencePoint: Boolean,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
) {
    val shape = cardGroupItemShape(index = index, count = count)
    val missContainer = if (isDivergencePoint) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.surfaceVariant
    }
    val missContent = if (isDivergencePoint) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }

    val containerColor = if (isDivergencePoint) {
        MaterialTheme.colorScheme.errorContainer
            .copy(alpha = 0.35f)
            .compositeOver(CustomColors.listItemColors.containerColor)
    } else {
        CustomColors.listItemColors.containerColor
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onToggleExpand),
        shape = shape,
        color = containerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = MaterialTheme.motionScheme.fastSpatialSpec())
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "#${item.index}",
                    style = MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontFeatureSettings = "tnum",
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                StatusBadge(
                    text = item.message.role,
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                Text(
                    text = "~${item.message.estimatedTokens} tok",
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                StatusBadge(
                    text = if (item.matchesPrefix) stringResource(R.string.ex_reliability_prefix_matched) else stringResource(R.string.ex_reliability_prefix_missed),
                    containerColor = if (item.matchesPrefix) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        missContainer
                    },
                    contentColor = if (item.matchesPrefix) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        missContent
                    },
                )
                Icon(
                    imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = if (isDivergencePoint) {
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                ) {
                    SelectionContainer {
                        Text(
                            text = item.message.fullText.ifEmpty { stringResource(R.string.ex_reliability_empty_content) },
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                                lineHeight = 16.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        )
                    }
                }
            } else {
                Text(
                    text = item.message.preview.ifEmpty { stringResource(R.string.ex_reliability_empty_content) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        shape = CircleShape,
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

// The cache exposes the character position only in its diagnostic summary.
private val DivergenceCharacterOffset = Regex("""(?:第|[（]) ?(\d+) ?字""")

@Composable
private fun localizedDivergenceSummary(diagnosis: PromptCacheDiagnosis): String {
    val messageNumber = diagnosis.commonPrefixMessages + 1
    val characterOffset = DivergenceCharacterOffset.find(diagnosis.divergenceSummary)
        ?.groupValues?.get(1)?.toIntOrNull()
    return when (diagnosis.divergenceKind) {
        PrefixDivergenceKind.FIRST_REQUEST -> stringResource(R.string.ex_reliability_reason_first_request)
        PrefixDivergenceKind.APPEND_ONLY -> stringResource(R.string.ex_reliability_reason_full_match)
        PrefixDivergenceKind.PREFIX_APPENDED -> when {
            characterOffset == null -> stringResource(R.string.ex_reliability_reason_appended_generic, messageNumber)
            diagnosis.beforeSnippet == null -> stringResource(R.string.ex_reliability_reason_appended_after_prefix, messageNumber, characterOffset)
            else -> stringResource(R.string.ex_reliability_reason_appended, messageNumber, characterOffset)
        }
        PrefixDivergenceKind.CONTENT_CHANGED -> when {
            diagnosis.divergenceSummary == "切换了模型，前缀缓存重新计算" -> stringResource(R.string.ex_reliability_reason_model_changed)
            diagnosis.divergenceSummary == "工具定义发生变化，前缀缓存重新计算" -> stringResource(R.string.ex_reliability_reason_tools_changed)
            characterOffset == null -> stringResource(R.string.ex_reliability_reason_changed_generic, messageNumber)
            else -> stringResource(R.string.ex_reliability_reason_changed, messageNumber, characterOffset)
        }
        PrefixDivergenceKind.INSERTED_OR_REMOVED -> stringResource(R.string.ex_reliability_reason_inserted_removed, messageNumber)
    }
}

private data class DivergenceBadgeStyle(
    val label: String,
    val containerColor: Color,
    val contentColor: Color,
)

@Composable
private fun divergenceBadgeStyle(kind: PrefixDivergenceKind): DivergenceBadgeStyle = when (kind) {
    PrefixDivergenceKind.FIRST_REQUEST -> DivergenceBadgeStyle(
        label = stringResource(R.string.ex_reliability_first_request),
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    )
    PrefixDivergenceKind.APPEND_ONLY -> DivergenceBadgeStyle(
        label = stringResource(R.string.ex_reliability_full_prefix_match),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    PrefixDivergenceKind.PREFIX_APPENDED -> DivergenceBadgeStyle(
        label = stringResource(R.string.ex_reliability_prefix_extended),
        containerColor = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
    )
    PrefixDivergenceKind.CONTENT_CHANGED -> DivergenceBadgeStyle(
        label = stringResource(R.string.ex_reliability_content_changed),
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    )
    PrefixDivergenceKind.INSERTED_OR_REMOVED -> DivergenceBadgeStyle(
        label = stringResource(R.string.ex_reliability_messages_added_removed),
        containerColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    )
}
