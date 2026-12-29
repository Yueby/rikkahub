package me.rerere.rikkahub.ui.pages.chat

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.utils.generateUnifiedDiff
import me.rerere.ui.components.selectableDropdownMenuItemColors
import kotlin.uuid.Uuid

internal data class BranchNodeEntry(
    val id: Uuid,
    val turn: Int,
    val role: MessageRole,
    val selectIndex: Int,
    val branches: List<BranchEntry>,
)

internal data class BranchEntry(
    val id: Uuid,
    val text: String,
    val preview: String,
    val modelId: Uuid?,
    val modelName: String?,
    val createdAt: LocalDateTime,
)

internal fun buildBranchTreeEntries(nodes: List<MessageNode>): List<BranchNodeEntry> =
    nodes.mapIndexedNotNull { index, node ->
        if (node.messages.size < 2) return@mapIndexedNotNull null
        BranchNodeEntry(
            id = node.id,
            turn = index + 1,
            role = node.role,
            selectIndex = node.selectIndex.coerceIn(node.messages.indices),
            branches = node.messages.map { message ->
                val text = message.parts.filterIsInstance<UIMessagePart.Text>().joinToString("\n") { it.text }
                val preview = text.trim()
                BranchEntry(
                    id = message.id,
                    text = text,
                    preview = if (preview.length > 160) preview.take(160) + "…" else preview,
                    modelId = message.modelId,
                    modelName = message.modelSnapshot?.displayName,
                    createdAt = message.createdAt,
                )
            },
        )
    }

// Null indicates that the texts are too large to compare.
internal fun branchComparisonSummary(first: String, second: String): List<String>? {
    if (first == second) return emptyList()
    if (first.length > 16_000 || second.length > 16_000 ||
        first.count { it == '\n' } > 300 || second.count { it == '\n' } > 300
    ) {
        return null
    }
    return generateUnifiedDiff(first, second, "branch", contextLines = 0)
        ?.lines()?.drop(2).orEmpty()
}

@Composable
internal fun ChatBranchTreeSheet(
    nodes: List<MessageNode>,
    resolveModelName: (Uuid?) -> String?,
    onSelect: (Uuid, Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val entries = remember(nodes) { buildBranchTreeEntries(nodes) }
    var compareNode by remember { mutableStateOf<Uuid?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        ),
    ) {
        Text(
            stringResource(R.string.chat_page_branch_tree_title),
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
            style = MaterialTheme.typography.titleLargeEmphasized,
        )
        if (entries.isEmpty()) {
            Text(
                stringResource(R.string.chat_page_branch_tree_empty),
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 28.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(entries, key = { it.id.toString() }) { entry ->
                    val role = stringResource(
                        when (entry.role) {
                            MessageRole.USER -> R.string.chat_page_branch_tree_role_user
                            MessageRole.ASSISTANT -> R.string.chat_page_branch_tree_role_assistant
                            MessageRole.SYSTEM -> R.string.chat_page_branch_tree_role_system
                            MessageRole.TOOL -> R.string.chat_page_branch_tree_role_tool
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        CardGroup(title = {
                            Text(stringResource(R.string.chat_page_branch_tree_node, entry.turn, role, entry.branches.size))
                        }) {
                            entry.branches.forEachIndexed { index, branch ->
                                val selected = index == entry.selectIndex
                                item(
                                    onClick = { onSelect(entry.id, index) },
                                    headlineContent = {
                                        val labelRes = if (selected) {
                                            R.string.chat_page_branch_tree_current
                                        } else {
                                            R.string.chat_page_branch_tree_branch
                                        }
                                        Text(stringResource(labelRes, index + 1))
                                    },
                                    supportingContent = {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            val model = branch.modelName ?: resolveModelName(branch.modelId)
                                            val time = branch.createdAt.toString().replace('T', ' ').take(16)
                                            Text(listOfNotNull(model, time).joinToString(" · "))
                                            Text(
                                                branch.preview.ifBlank { stringResource(R.string.chat_page_branch_tree_no_text) },
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    },
                                )
                            }
                        }
                        val comparing = compareNode == entry.id
                        FilledTonalButton(onClick = { compareNode = if (comparing) null else entry.id }) {
                            val actionRes = if (comparing) {
                                R.string.chat_page_branch_tree_hide_comparison
                            } else {
                                R.string.chat_page_branch_tree_compare
                            }
                            Text(stringResource(actionRes))
                        }
                        if (comparing) BranchComparison(entry)
                    }
                }
            }
        }
    }
}

@Composable
private fun BranchComparison(entry: BranchNodeEntry) {
    val branchIds = entry.branches.map { it.id }
    var first by remember(branchIds) { mutableIntStateOf(entry.selectIndex) }
    var second by remember(branchIds) { mutableIntStateOf((first + 1) % entry.branches.size) }
    val firstText = entry.branches[first].text
    val secondText = entry.branches[second].text
    val summary = remember(firstText, secondText) { branchComparisonSummary(firstText, secondText) }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BranchPicker("A", first, second, entry.branches.size) { first = it }
                BranchPicker("B", second, first, entry.branches.size) { second = it }
            }
            val colors = MaterialTheme.colorScheme
            Text(
                text = when {
                    summary == null -> AnnotatedString(stringResource(R.string.chat_page_branch_tree_diff_too_long))
                    summary.isEmpty() -> AnnotatedString(stringResource(R.string.chat_page_branch_tree_same_text))
                    else -> buildAnnotatedString {
                        summary.forEachIndexed { index, line ->
                            if (index > 0) append('\n')
                            val style = when {
                                line.startsWith('-') -> SpanStyle(
                                    color = colors.onErrorContainer,
                                    background = colors.errorContainer,
                                )
                                line.startsWith('+') -> SpanStyle(
                                    color = colors.onTertiaryContainer,
                                    background = colors.tertiaryContainer,
                                )
                                else -> SpanStyle(color = colors.onSurfaceVariant)
                            }
                            withStyle(style) { append(line) }
                        }
                    }
                },
                style = MaterialTheme.typography.bodyMedium,
            )
            val noText = stringResource(R.string.chat_page_branch_tree_no_text)
            Text(
                stringResource(R.string.chat_page_branch_tree_comparison_label, "A", first + 1),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(firstText.ifBlank { noText })
            Text(
                stringResource(R.string.chat_page_branch_tree_comparison_label, "B", second + 1),
                style = MaterialTheme.typography.titleSmallEmphasized,
            )
            Text(secondText.ifBlank { noText })
        }
    }
}

@Composable
private fun BranchPicker(label: String, index: Int, excluded: Int, count: Int, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) {
            Text(stringResource(R.string.chat_page_branch_tree_comparison_label, label, index + 1))
        }
        DropdownMenuPopup(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (count > 0) {
                DropdownMenuGroup(
                    shapes = MenuDefaults.groupShape(index = 0, count = 1),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    val itemColors = selectableDropdownMenuItemColors()
                    repeat(count) { option ->
                        SelectableDropdownMenuItem(
                            selected = option == index,
                            shapes = MenuDefaults.itemShape(index = option, count = count),
                            colors = itemColors,
                            text = { Text(stringResource(R.string.chat_page_branch_tree_branch, option + 1)) },
                            enabled = option != excluded,
                            onClick = {
                                expanded = false
                                onSelect(option)
                            },
                        )
                    }
                }
            }
        }
    }
}
