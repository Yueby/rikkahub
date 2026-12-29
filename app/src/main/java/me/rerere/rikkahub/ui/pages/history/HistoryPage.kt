package me.rerere.rikkahub.ui.pages.history

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.LoadState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.utils.navigateToChatPage
import me.rerere.rikkahub.utils.plus
import me.rerere.rikkahub.utils.toLocalDateTime
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Tooltip
import org.koin.androidx.compose.koinViewModel
import kotlin.uuid.Uuid

@Composable
fun HistoryPage(vm: HistoryVM = koinViewModel()) {
    val navController = LocalNavController.current
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val assistantId = assistant?.id
    var showDeleteAllDialog by remember(assistantId) { mutableStateOf(false) }
    var showDeleteSelectedDialog by remember(assistantId) { mutableStateOf(false) }
    // null 表示不在多选状态
    var selectedIds by remember(assistantId) { mutableStateOf<Set<Uuid>?>(null) }

    val conversations = vm.conversations.collectAsLazyPagingItems()
    val snapshot = conversations.itemSnapshotList
    val refreshState = conversations.loadState.refresh

    LaunchedEffect(assistantId, snapshot, refreshState) {
        val selected = selectedIds ?: return@LaunchedEffect
        if (assistantId == null || selected.isEmpty() || refreshState !is LoadState.NotLoading) {
            return@LaunchedEffect
        }
        // 刷新后的分页快照可能缺少仍存在的已选会话。
        val loadedIds = snapshot.items.mapTo(HashSet()) { it.id }
        val missing = findMissingHistorySelection(selected, loadedIds) { unloaded ->
            vm.getExistingSelection(assistantId, unloaded)
        }
        if (missing.isNotEmpty()) {
            selectedIds = selectedIds?.minus(missing)
            if (selectedIds.isNullOrEmpty()) showDeleteSelectedDialog = false
        }
    }

    BackHandler(enabled = selectedIds != null) {
        selectedIds = null
    }

    fun toggleSelection(id: Uuid) {
        selectedIds = selectedIds?.let { if (id in it) it - id else it + id }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    val selected = selectedIds
                    if (selected != null) {
                        Text(stringResource(R.string.history_page_selected_count, selected.size))
                    } else {
                        Text(stringResource(R.string.history_page_title))
                    }
                },
                navigationIcon = {
                    BackButton()
                },
                actions = {
                    if (selectedIds == null) {
                        IconButton(
                            onClick = {
                                navController.navigate(Screen.MessageSearch)
                            }
                        ) {
                            Icon(
                                HugeIcons.GlobalSearch,
                                contentDescription = stringResource(R.string.history_page_search_messages)
                            )
                        }
                        if (snapshot.items.any { it.assistantId == assistantId }) {
                            val selectLabel = stringResource(R.string.history_page_select)
                            Tooltip(tooltip = { Text(selectLabel) }) {
                                IconButton(onClick = { selectedIds = emptySet() }) {
                                    Icon(HugeIcons.CheckList, contentDescription = selectLabel)
                                }
                            }
                        }
                        IconButton(
                            onClick = {
                                showDeleteAllDialog = true
                            }
                        ) {
                            Icon(
                                HugeIcons.Delete01,
                                contentDescription = stringResource(R.string.history_page_delete_all)
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            val selected = selectedIds
            HistorySelectionBar(
                visible = selected != null,
                selectedCount = selected?.size ?: 0,
                onExit = { selectedIds = null },
                onDelete = { showDeleteSelectedDialog = true },
            )
        }
    ) { contentPadding ->
        LazyColumn(
            contentPadding = contentPadding + PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(
                count = conversations.itemCount,
                key = conversations.itemKey { it.id },
            ) { index ->
                val conversation = conversations[index] ?: return@items
                if (conversation.assistantId != assistantId) return@items
                val selected = selectedIds
                ConversationItem(
                    conversation = conversation,
                    selected = selected?.let { conversation.id in it },
                    onClick = {
                        if (selected != null) {
                            toggleSelection(conversation.id)
                        } else {
                            navigateToChatPage(navController, conversation.id)
                        }
                    },
                    onLongClick = {
                        if (selected != null) {
                            toggleSelection(conversation.id)
                        } else {
                            selectedIds = setOf(conversation.id)
                        }
                    },
                    onTogglePin = { vm.togglePinStatus(conversation.id) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .animateItem()
                )
            }
        }
    }

    RikkaConfirmDialog(
        show = showDeleteSelectedDialog,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showDeleteSelectedDialog = false
            if (assistantId != null) {
                selectedIds?.let { vm.deleteConversations(assistantId, it) }
            }
            selectedIds = null
        },
        onDismiss = { showDeleteSelectedDialog = false },
        destructive = true,
    ) {
        Text(stringResource(R.string.history_page_delete_selected_text, selectedIds?.size ?: 0))
    }

    RikkaConfirmDialog(
        show = showDeleteAllDialog,
        title = stringResource(R.string.history_page_delete_all_conversations),
        confirmText = stringResource(R.string.history_page_delete),
        dismissText = stringResource(R.string.history_page_cancel),
        onConfirm = {
            if (assistantId != null) vm.deleteAllConversations(assistantId)
            showDeleteAllDialog = false
        },
        onDismiss = { showDeleteAllDialog = false },
        destructive = true,
    ) {
        Text(stringResource(R.string.history_page_delete_all_confirmation))
    }
}

/** 多选时的底部悬浮操作栏：退出多选、显示已选数量、删除选中的对话。 */
@Composable
private fun HistorySelectionBar(
    visible: Boolean,
    selectedCount: Int,
    onExit: () -> Unit,
    onDelete: () -> Unit,
) {
    var lastVisibleCount by remember { mutableIntStateOf(selectedCount) }
    if (visible) {
        SideEffect { lastVisibleCount = selectedCount }
    }
    val displayCount = if (visible) selectedCount else lastVisibleCount

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(
            initialOffsetY = { it * 2 },
        ),
        exit = slideOutVertically(
            targetOffsetY = { it * 2 },
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(top = 8.dp, bottom = FloatingToolbarDefaults.ScreenOffset),
            contentAlignment = Alignment.Center,
        ) {
            // 进入多选只是底部多出一条工具栏，读屏用户察觉不到；标成窗格让 TalkBack 出现时播报
            val paneName = stringResource(R.string.history_page_select)
            HorizontalFloatingToolbar(
                expanded = true,
                modifier = Modifier.semantics { paneTitle = paneName },
            ) {
                val exitLabel = stringResource(R.string.history_page_exit_selection)
                Tooltip(tooltip = { Text(exitLabel) }) {
                    IconButton(onClick = onExit) {
                        Icon(HugeIcons.Cancel01, contentDescription = exitLabel)
                    }
                }
                Text(
                    text = stringResource(R.string.history_page_selected_count, displayCount),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 4.dp, end = 12.dp),
                )
                Button(
                    onClick = onDelete,
                    enabled = visible && selectedCount > 0,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
                ) {
                    Icon(
                        imageVector = HugeIcons.Delete01,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(stringResource(R.string.delete))
                }
            }
        }
    }
}

/**
 * [selected] 为 null 表示不在多选状态，此时右侧是置顶按钮；多选时换成勾选框，点整行切换选中。
 */
@Composable
private fun ConversationItem(
    conversation: Conversation,
    selected: Boolean?,
    modifier: Modifier = Modifier,
    onTogglePin: () -> Unit = {},
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    val shape = RoundedCornerShape(25)
    Surface(
        tonalElevation = 2.dp,
        color = if (selected == true) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface,
        shape = shape,
        modifier = modifier
            .clip(shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick,
                onLongClickLabel = stringResource(R.string.history_page_select),
            )
    ) {
        ListItem(
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (conversation.isPinned) {
                        Icon(
                            imageVector = HugeIcons.Pin,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Text(
                        text = conversation.title.ifBlank { stringResource(R.string.history_page_new_conversation) }
                            .trim(),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            },
            supportingContent = {
                Text(conversation.createAt.toLocalDateTime())
            },
            trailingContent = {
                if (selected != null) {
                    Checkbox(checked = selected, onCheckedChange = null)
                } else {
                    IconButton(
                        onClick = onTogglePin
                    ) {
                        Icon(
                            if (conversation.isPinned) HugeIcons.PinOff else HugeIcons.Pin,
                            contentDescription = if (conversation.isPinned) {
                                stringResource(R.string.history_page_unpin)
                            } else {
                                stringResource(R.string.history_page_pin)
                            }
                        )
                    }
                }
            }
        )
    }
}
