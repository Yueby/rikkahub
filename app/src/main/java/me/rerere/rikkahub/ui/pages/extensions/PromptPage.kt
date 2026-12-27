package me.rerere.rikkahub.ui.pages.extensions

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingToolbarDefaults.ScreenOffset
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.InputChip
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Book01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FileImport
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.PinOff
import me.rerere.hugeicons.stroke.Play
import me.rerere.hugeicons.stroke.Search01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.transformers.collectInjections
import me.rerere.rikkahub.data.export.LorebookSerializer
import me.rerere.rikkahub.data.export.ModeInjectionSerializer
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.data.model.extractContextForMatching
import me.rerere.rikkahub.data.model.matchesKeyword
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.jsonExportItemActions
import me.rerere.rikkahub.ui.components.ui.longPressReorder
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.ExporterState
import me.rerere.rikkahub.ui.hooks.rememberExporter
import me.rerere.rikkahub.ui.hooks.rememberImporter
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.components.Select
import org.koin.androidx.compose.koinViewModel
import sh.calvin.reorderable.ReorderableColumn
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class PromptTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int,
) : PagerTab {
    MODE_INJECTIONS(HugeIcons.MagicWand01, R.string.prompt_page_mode_injection_tab),
    LOREBOOKS(HugeIcons.Book01, R.string.prompt_page_lorebook_tab);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

@Composable
fun PromptPage(vm: PromptVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val pagerState = rememberPagerState { PromptTab.entries.size }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val modeInjectionExporter = rememberExporter(ModeInjectionSerializer)
    val lorebookExporter = rememberExporter(LorebookSerializer)

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                navigationIcon = { BackButton() },
                title = { Text(stringResource(R.string.prompt_page_title)) },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            PagerTabs(
                pagerState = pagerState,
                tabs = PromptTab.entries,
                modifier = Modifier.padding(bottom = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (PromptTab.entries[page]) {
                    PromptTab.MODE_INJECTIONS -> ModeInjectionTab(
                        modeInjections = settings.modeInjections,
                        exporter = modeInjectionExporter,
                        onUpdate = { vm.updateSettings { latest -> latest.copy(modeInjections = it) } }
                    )

                    PromptTab.LOREBOOKS -> LorebookTab(
                        lorebooks = settings.lorebooks,
                        exporter = lorebookExporter,
                        onUpdate = { vm.updateSettings { latest -> latest.copy(lorebooks = it) } }
                    )
                }
            }
        }
    }
}

@Composable
private fun <T> promptItemActions(
    data: T,
    exporter: ExporterState<T>,
    onDelete: () -> Unit,
): List<ItemAction> = jsonExportItemActions(
    data = data,
    exporter = exporter,
) + ItemAction(
    text = stringResource(R.string.prompt_page_delete),
    icon = HugeIcons.Delete01,
    destructive = true,
    onClick = onDelete,
)

@Composable
private fun ModeInjectionTab(
    modeInjections: List<PromptInjection.ModeInjection>,
    exporter: ExporterState<PromptInjection.ModeInjection>,
    onUpdate: (List<PromptInjection.ModeInjection>) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val lazyListState = rememberLazyListState()
    val toaster = LocalToaster.current
    val currentModeInjections by rememberUpdatedState(modeInjections)
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val newList = modeInjections.toMutableList()
        val item = newList.removeAt(from.index)
        newList.add(to.index, item)
        onUpdate(newList)
    }
    val editState = useEditState<PromptInjection.ModeInjection> { edited ->
        val index = modeInjections.indexOfFirst { it.id == edited.id }
        if (index >= 0) {
            onUpdate(modeInjections.toMutableList().apply { set(index, edited) })
        } else {
            onUpdate(modeInjections + edited)
        }
    }
    val importSuccessMsg = stringResource(R.string.export_import_success)
    val importFailedMsg = stringResource(R.string.export_import_failed)
    val importer = rememberImporter(ModeInjectionSerializer) { result ->
        result.onSuccess { imported ->
            onUpdate(currentModeInjections + imported)
            toaster.show(importSuccessMsg)
        }.onFailure { error ->
            toaster.show(importFailedMsg.format(error.message))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (modeInjections.isEmpty()) {
            ExtensionEmptyState(
                message = stringResource(R.string.prompt_page_mode_injection_empty),
                description = stringResource(R.string.prompt_page_empty_hint),
                icon = HugeIcons.MagicWand01,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .floatingToolbarVerticalNestedScroll(
                        expanded = expanded,
                        onExpand = { expanded = true },
                        onCollapse = { expanded = false }
                    ),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 128.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                state = lazyListState
            ) {
                items(modeInjections, key = { it.id }) { injection ->
                    ReorderableItem(
                        state = reorderableState,
                        key = injection.id
                    ) { isDragging ->
                        ModeInjectionCard(
                            injection = injection,
                            exporter = exporter,
                            modifier = longPressReorder(isDragging),
                            onEdit = { editState.open(injection) },
                            onDelete = { onUpdate(modeInjections - injection) }
                        )
                    }
                }
            }
        }

        HorizontalFloatingToolbar(
            expanded = expanded,
            colors = CustomColors.floatingToolbarColors,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -ScreenOffset),
            leadingContent = {
                IconButton(onClick = { importer.importFromFile() }) {
                    Icon(HugeIcons.FileImport, null)
                }
            },
        ) {
            Button(onClick = { editState.open(PromptInjection.ModeInjection()) }) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(HugeIcons.Add01, null)
                    AnimatedVisibility(expanded) {
                        Row {
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.prompt_page_add_mode_injection))
                        }
                    }
                }
            }
        }
    }

    if (editState.isEditing) {
        editState.currentState?.let { state ->
            ModeInjectionEditSheet(
                injection = state,
                onDismiss = { editState.dismiss() },
                onConfirm = { editState.confirm() },
                onEdit = { editState.currentState = it }
            )
        }
    }
}

@Composable
private fun ModeInjectionCard(
    injection: PromptInjection.ModeInjection,
    exporter: ExporterState<PromptInjection.ModeInjection>,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var showDeleteDialog by remember { mutableStateOf(false) }

    Card(
        onClick = onEdit,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = CustomColors.listItemColors.containerColor
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 停用的条目图标褪成中性色
            CardGroupIcon(
                icon = HugeIcons.MagicWand01,
                containerColor = if (injection.enabled) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (injection.enabled) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = injection.name.ifEmpty { stringResource(R.string.prompt_page_unnamed) },
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Tag(type = TagType.INFO) {
                        Text(getPositionLabel(injection.position))
                    }
                    Tag(type = TagType.DEFAULT) {
                        Text(stringResource(R.string.prompt_page_priority_format, injection.priority))
                    }
                    if (!injection.enabled) {
                        Tag(type = TagType.WARNING) {
                            Text(stringResource(R.string.prompt_page_disabled))
                        }
                    }
                }
            }
            ItemActionMenu(
                actions = promptItemActions(
                    data = injection,
                    exporter = exporter,
                    onDelete = { showDeleteDialog = true },
                )
            )
        }
    }

    RikkaConfirmDialog(
        show = showDeleteDialog,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showDeleteDialog = false
            onDelete()
        },
        onDismiss = { showDeleteDialog = false },
        destructive = true,
    ) {
        Text(stringResource(R.string.common_delete_confirm_message, injection.name))
    }
}

@Composable
private fun ModeInjectionEditSheet(
    injection: PromptInjection.ModeInjection,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onEdit: (PromptInjection.ModeInjection) -> Unit
) {
    val scrollState = rememberScrollState()
    val initialInjection = remember(injection.id) { injection }
    var priorityText by remember(injection.id) { mutableStateOf(injection.priority.toString()) }
    var injectDepthText by remember(injection.id) { mutableStateOf(injection.injectDepth.toString()) }

    EditorSheet(
        page = 0,
        onDismiss = onDismiss,
        hasUnsavedChanges = injection != initialInjection ||
            priorityText != initialInjection.priority.toString() ||
            injectDepthText != initialInjection.injectDepth.toString(),
    ) {
        EditorPage(
            title = stringResource(R.string.prompt_page_edit_mode_injection),
            onCancel = onDismiss,
            onConfirm = onConfirm,
            cancelText = stringResource(R.string.prompt_page_cancel),
            confirmText = stringResource(R.string.prompt_page_confirm),
            scrollState = scrollState,
        ) {
            OutlinedTextField(
                shape = MaterialTheme.shapes.medium,
                value = injection.name,
                onValueChange = { onEdit(injection.copy(name = it)) },
                label = { Text(stringResource(R.string.prompt_page_name)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            CardGroup {
                switchItem(
                    checked = injection.enabled,
                    onCheckedChange = { onEdit(injection.copy(enabled = it)) },
                    headlineContent = { Text(stringResource(R.string.prompt_page_enabled)) },
                )
            }

            CardGroup(
                title = { Text(stringResource(R.string.prompt_page_injection_position)) },
            ) {
                formItem {
                    InjectionPositionSelector(
                        position = injection.position,
                        onSelect = { onEdit(injection.copy(position = it)) },
                    )

                    AnimatedVisibility(visible = injection.position == InjectionPosition.AT_DEPTH) {
                        OutlinedTextField(
                            shape = MaterialTheme.shapes.medium,
                            value = injectDepthText,
                            onValueChange = { text ->
                                val parsed = text.toIntOrNull()
                                if (text.isEmpty() || (parsed != null && parsed >= 0)) {
                                    injectDepthText = text
                                    parsed?.let { onEdit(injection.copy(injectDepth = it)) }
                                }
                            },
                            label = { Text(stringResource(R.string.prompt_page_inject_depth)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        )
                    }

                    AnimatedVisibility(visible = injection.position.usesStandaloneMessage()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.prompt_page_injection_role),
                                style = MaterialTheme.typography.titleSmall,
                            )
                            InjectionRoleSelector(
                                role = injection.role,
                                onSelect = { onEdit(injection.copy(role = it)) },
                            )
                        }
                    }
                }

                formItem {
                    OutlinedTextField(
                        shape = MaterialTheme.shapes.medium,
                        value = priorityText,
                        onValueChange = { text ->
                            val parsed = text.toIntOrNull()
                            if (text.isEmpty() || text == "-" || parsed != null) {
                                priorityText = text
                                parsed?.let { onEdit(injection.copy(priority = it)) }
                            }
                        },
                        label = { Text(stringResource(R.string.prompt_page_priority_label)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }
            }

            OutlinedTextField(
                shape = MaterialTheme.shapes.medium,
                value = injection.content,
                onValueChange = { onEdit(injection.copy(content = it)) },
                label = { Text(stringResource(R.string.prompt_page_injection_content)) },
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 180.dp),
                minLines = 6,
                maxLines = 14,
            )
        }
    }
}

@Composable
private fun InjectionPositionSelector(
    position: InjectionPosition,
    onSelect: (InjectionPosition) -> Unit
) {
    Select(
        options = InjectionPosition.entries,
        selectedOption = position,
        onOptionSelected = onSelect,
        optionToString = { getPositionLabel(it) },
        modifier = Modifier.fillMaxWidth()
    )
}

private fun InjectionPosition.usesStandaloneMessage(): Boolean = when (this) {
    InjectionPosition.BEFORE_SYSTEM_PROMPT,
    InjectionPosition.AFTER_SYSTEM_PROMPT -> false

    InjectionPosition.TOP_OF_CHAT,
    InjectionPosition.BOTTOM_OF_CHAT,
    InjectionPosition.AT_DEPTH -> true
}

@Composable
private fun getPositionLabel(position: InjectionPosition): String = when (position) {
    InjectionPosition.BEFORE_SYSTEM_PROMPT -> stringResource(R.string.prompt_page_position_before_system)
    InjectionPosition.AFTER_SYSTEM_PROMPT -> stringResource(R.string.prompt_page_position_after_system)
    InjectionPosition.TOP_OF_CHAT -> stringResource(R.string.prompt_page_position_top_of_chat)
    InjectionPosition.BOTTOM_OF_CHAT -> stringResource(R.string.prompt_page_position_bottom_of_chat)
    InjectionPosition.AT_DEPTH -> stringResource(R.string.prompt_page_position_at_depth)
}

@Composable
private fun InjectionRoleSelector(
    role: MessageRole,
    onSelect: (MessageRole) -> Unit,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
) {
    ConnectedChoiceButtons(
        options = listOf(MessageRole.USER, MessageRole.ASSISTANT),
        selected = role,
        onSelect = onSelect,
        containerColor = containerColor,
    ) { option, selected ->
        ConnectedChoiceLabel(text = getRoleLabel(option), selected = selected)
    }
}

@Composable
private fun getRoleLabel(role: MessageRole): String = when (role) {
    MessageRole.USER -> stringResource(R.string.prompt_page_role_user)
    MessageRole.ASSISTANT -> stringResource(R.string.prompt_page_role_assistant)
    else -> role.name
}

// ==================== Lorebook Tab ====================

@Composable
private fun LorebookTab(
    lorebooks: List<Lorebook>,
    exporter: ExporterState<Lorebook>,
    onUpdate: (List<Lorebook>) -> Unit
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val lazyListState = rememberLazyListState()
    val toaster = LocalToaster.current
    val currentLorebooks by rememberUpdatedState(lorebooks)
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val newList = lorebooks.toMutableList()
        val item = newList.removeAt(from.index)
        newList.add(to.index, item)
        onUpdate(newList)
    }
    val editState = useEditState<Lorebook> { edited ->
        val index = lorebooks.indexOfFirst { it.id == edited.id }
        if (index >= 0) {
            onUpdate(lorebooks.toMutableList().apply { set(index, edited) })
        } else {
            onUpdate(lorebooks + edited)
        }
    }
    val importSuccessMsg = stringResource(R.string.export_import_success)
    val importFailedMsg = stringResource(R.string.export_import_failed)
    val importer = rememberImporter(LorebookSerializer) { result ->
        result.onSuccess { imported ->
            onUpdate(currentLorebooks + imported)
            toaster.show(importSuccessMsg)
        }.onFailure { error ->
            toaster.show(importFailedMsg.format(error.message))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (lorebooks.isEmpty()) {
            ExtensionEmptyState(
                message = stringResource(R.string.prompt_page_lorebook_empty),
                description = stringResource(R.string.prompt_page_empty_hint),
                icon = HugeIcons.Book01,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .floatingToolbarVerticalNestedScroll(
                        expanded = expanded,
                        onExpand = { expanded = true },
                        onCollapse = { expanded = false }
                    ),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 128.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                state = lazyListState
            ) {
                items(lorebooks, key = { it.id }) { book ->
                    ReorderableItem(
                        state = reorderableState,
                        key = book.id
                    ) { isDragging ->
                        LorebookCard(
                            book = book,
                            exporter = exporter,
                            modifier = longPressReorder(isDragging),
                            onEdit = { editState.open(book) },
                            onDelete = { onUpdate(lorebooks - book) }
                        )
                    }
                }
            }
        }

        HorizontalFloatingToolbar(
            expanded = expanded,
            colors = CustomColors.floatingToolbarColors,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -ScreenOffset),
            leadingContent = {
                IconButton(onClick = { importer.importFromFile() }) {
                    Icon(HugeIcons.FileImport, null)
                }
            },
        ) {
            Button(onClick = { editState.open(Lorebook()) }) {
                Row(
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(HugeIcons.Add01, null)
                    AnimatedVisibility(expanded) {
                        Row {
                            Spacer(modifier = Modifier.size(8.dp))
                            Text(stringResource(R.string.prompt_page_add_lorebook))
                        }
                    }
                }
            }
        }
    }

    if (editState.isEditing) {
        editState.currentState?.let { state ->
            LorebookEditSheet(
                book = state,
                onDismiss = { editState.dismiss() },
                onConfirm = { editState.confirm() },
                onEdit = { editState.currentState = it }
            )
        }
    }
}

@Composable
private fun LorebookCard(
    book: Lorebook,
    exporter: ExporterState<Lorebook>,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    var showDeleteDialog by remember { mutableStateOf(false) }

    Card(
        onClick = onEdit,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = CustomColors.listItemColors.containerColor
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 停用的条目图标褪成中性色
            CardGroupIcon(
                icon = HugeIcons.Book01,
                containerColor = if (book.enabled) {
                    MaterialTheme.colorScheme.tertiaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHighest
                },
                contentColor = if (book.enabled) {
                    MaterialTheme.colorScheme.onTertiaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = book.name.ifEmpty { stringResource(R.string.prompt_page_unnamed_lorebook) },
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (book.description.isNotEmpty()) {
                    Text(
                        text = book.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Tag(type = TagType.INFO) {
                        Text(
                            stringResource(
                                R.string.prompt_page_entries_count_format,
                                book.entries.size
                            )
                        )
                    }
                    if (!book.enabled) {
                        Tag(type = TagType.WARNING) {
                            Text(stringResource(R.string.prompt_page_disabled))
                        }
                    }
                }
            }
            ItemActionMenu(
                actions = promptItemActions(
                    data = book,
                    exporter = exporter,
                    onDelete = { showDeleteDialog = true },
                )
            )
        }
    }

    RikkaConfirmDialog(
        show = showDeleteDialog,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showDeleteDialog = false
            onDelete()
        },
        onDismiss = { showDeleteDialog = false },
        destructive = true,
    ) {
        Text(stringResource(R.string.common_delete_confirm_message, book.name))
    }
}

internal enum class LorebookEntryFilter(@param:StringRes val labelRes: Int) {
    ALL(R.string.prompt_page_lorebook_filter_all),
    ENABLED(R.string.prompt_page_enabled),
    CONSTANT(R.string.prompt_page_constant_active),
    KEYWORD(R.string.prompt_page_lorebook_filter_keyword),
}

internal fun filterLorebookEntries(
    entries: List<PromptInjection.RegexInjection>,
    query: String,
    filter: LorebookEntryFilter,
): List<PromptInjection.RegexInjection> {
    val term = query.trim()
    return entries.filter { entry ->
        val matchesFilter = when (filter) {
            LorebookEntryFilter.ALL -> true
            LorebookEntryFilter.ENABLED -> entry.enabled
            LorebookEntryFilter.CONSTANT -> entry.constantActive
            LorebookEntryFilter.KEYWORD -> !entry.constantActive && entry.keywords.isNotEmpty()
        }
        matchesFilter && (term.isEmpty() ||
            entry.name.contains(term, ignoreCase = true) ||
            entry.keywords.any { it.contains(term, ignoreCase = true) } ||
            entry.content.contains(term, ignoreCase = true))
    }
}

internal data class LorebookTriggerMatch(
    val entry: PromptInjection.RegexInjection,
    val matchedKeywords: List<String>,
) {
    val characterCount: Int get() = entry.content.length
}

internal data class LorebookSimulation(val matches: List<LorebookTriggerMatch>) {
    val totalCharacters: Int get() = matches.sumOf { it.characterCount }
}

internal fun simulateLorebookTriggers(book: Lorebook, sampleInput: String): LorebookSimulation {
    val messages = sampleInput.lineSequence()
        .filter { it.isNotBlank() }
        .map { UIMessage.user(it) }
        .toList()
    val matches = collectInjections(
        messages = messages,
        assistant = Assistant(lorebookIds = setOf(book.id)),
        modeInjections = emptyList(),
        lorebooks = listOf(book.copy(enabled = true)),
    ).filterIsInstance<PromptInjection.RegexInjection>()
        .sortedByDescending { it.priority }
        .map { entry ->
            val matchedKeywords = if (entry.constantActive) {
                emptyList()
            } else {
                val context = extractContextForMatching(messages, entry.scanDepth)
                (entry.keywords + entry.secondaryKeywords).filter { keyword ->
                    entry.matchesKeyword(keyword, context)
                }.distinct()
            }
            LorebookTriggerMatch(entry, matchedKeywords)
        }
    return LorebookSimulation(matches)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookSimulatorPane(
    book: Lorebook,
    sample: String,
    onSampleChange: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scrollState = rememberScrollState()
    val maxResultsHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.55f).coerceIn(200.dp, 520.dp)
    val simulation by produceState<LorebookSimulation?>(null, book, sample) {
        delay(150)
        value = withContext(Dispatchers.Default) {
            runCatching { simulateLorebookTriggers(book, sample) }.getOrNull()
        }
    }

    EditorPage(
        title = stringResource(R.string.prompt_page_lorebook_simulator),
        subtitle = book.name.takeIf { it.isNotBlank() },
        isChild = true,
        onCancel = onBack,
        onConfirm = null,
        cancelText = stringResource(R.string.prompt_page_lorebook_close_simulator),
        scrollState = scrollState,
    ) {
        OutlinedTextField(
            shape = MaterialTheme.shapes.medium,
            value = sample,
            onValueChange = onSampleChange,
            label = { Text(stringResource(R.string.prompt_page_lorebook_sample)) },
            supportingText = { Text(stringResource(R.string.prompt_page_lorebook_sample_hint)) },
            minLines = 2,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )

        simulation?.let { result ->
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Tag(type = TagType.INFO) {
                    Text(stringResource(R.string.prompt_page_lorebook_match_count, result.matches.size))
                }
                Tag(type = TagType.DEFAULT) {
                    Text(stringResource(R.string.prompt_page_lorebook_estimated_characters, result.totalCharacters))
                }
            }

            if (result.matches.isEmpty()) {
                Text(
                    text = stringResource(R.string.prompt_page_lorebook_no_entries),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxResultsHeight)
                        .clip(RoundedCornerShape(20.dp)),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                ) {
                    itemsIndexed(result.matches) { index, match ->
                        val entry = match.entry
                        val position = if (entry.position == InjectionPosition.AT_DEPTH) {
                            stringResource(
                                R.string.prompt_page_lorebook_position_depth,
                                entry.injectDepth.coerceAtLeast(1),
                            )
                        } else {
                            getPositionLabel(entry.position)
                        }
                        val reason = when {
                            entry.constantActive -> stringResource(R.string.prompt_page_constant_active)
                            entry.useRegex -> stringResource(
                                R.string.prompt_page_lorebook_matched_regex,
                                match.matchedKeywords.joinToString(),
                            )
                            else -> stringResource(
                                R.string.prompt_page_keywords_format,
                                match.matchedKeywords.joinToString(),
                            )
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = cardGroupItemShape(index, result.matches.size),
                        ) {
                            Column(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = entry.name.ifBlank { stringResource(R.string.prompt_page_unnamed_entry) },
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Tag { Text(position) }
                                    Tag { Text(reason) }
                                    Tag { Text(stringResource(R.string.prompt_page_priority_format, entry.priority)) }
                                    Tag { Text(stringResource(R.string.prompt_page_lorebook_characters, match.characterCount)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class LorebookSheetDestination {
    BOOK,
    ENTRY,
    SIMULATOR,
}

private class LorebookEntrySession(
    val sessionKey: Int,
    private val initialEntry: PromptInjection.RegexInjection,
    val isNew: Boolean,
) {
    var entry by mutableStateOf(initialEntry)
    var newKeyword by mutableStateOf("")
    var priorityText by mutableStateOf(initialEntry.priority.toString())
    var injectDepthText by mutableStateOf(initialEntry.injectDepth.toString())
    var scanDepthText by mutableStateOf(initialEntry.scanDepth.toString())

    val hasUnsavedChanges: Boolean
        get() = entry != initialEntry || newKeyword.isNotEmpty() ||
            priorityText != initialEntry.priority.toString() ||
            injectDepthText != initialEntry.injectDepth.toString() ||
            scanDepthText != initialEntry.scanDepth.toString()
}

@Composable
internal fun LorebookEditSheet(
    book: Lorebook,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    onEdit: (Lorebook) -> Unit
) {
    val copyNameFormat = stringResource(R.string.prompt_page_entry_copy_name_format)
    val initialBook = remember(book.id) { book }
    val latestBook by rememberUpdatedState(book)

    // 滚动、搜索、筛选和模拟输入状态提升在 EditorSheet 之外，切到子页再返回时完整保留
    val bookScrollState = rememberScrollState()
    val filterScrollState = rememberScrollState()
    var query by rememberSaveable(book.id.toString()) { mutableStateOf("") }
    var filter by rememberSaveable(book.id.toString()) { mutableStateOf(LorebookEntryFilter.ALL) }
    var simulatorSample by rememberSaveable(book.id.toString()) { mutableStateOf("") }

    var currentPage by remember(book.id) { mutableStateOf(LorebookSheetDestination.BOOK) }
    // 退出子页时不清空 entrySession，确保 AnimatedContent 滑出动画期间不会闪现空白页
    var entrySession by remember(book.id) { mutableStateOf<LorebookEntrySession?>(null) }
    var nextSessionKey by remember(book.id) { mutableIntStateOf(0) }

    val filtering = query.isNotBlank() || filter != LorebookEntryFilter.ALL
    val visibleEntries = remember(book.entries, query, filter) {
        filterLorebookEntries(book.entries, query, filter)
    }

    fun openEntryEditor(entry: PromptInjection.RegexInjection, isNew: Boolean) {
        if (currentPage != LorebookSheetDestination.BOOK) return
        nextSessionKey += 1
        entrySession = LorebookEntrySession(
            sessionKey = nextSessionKey,
            initialEntry = entry,
            isNew = isNew,
        )
        currentPage = LorebookSheetDestination.ENTRY
    }

    fun openSimulator() {
        if (currentPage != LorebookSheetDestination.BOOK) return
        currentPage = LorebookSheetDestination.SIMULATOR
    }

    fun closeChildPage() {
        if (currentPage == LorebookSheetDestination.BOOK) return
        currentPage = LorebookSheetDestination.BOOK
    }

    fun confirmEntryEditor() {
        if (currentPage != LorebookSheetDestination.ENTRY) return
        val session = entrySession ?: return
        val edited = session.entry
        if (edited.keywords.isEmpty() && !edited.constantActive) return
        val current = latestBook
        val index = current.entries.indexOfFirst { it.id == edited.id }
        val updatedEntries = if (index >= 0) {
            current.entries.toMutableList().apply { set(index, edited) }
        } else {
            current.entries + edited
        }
        onEdit(current.copy(entries = updatedEntries))
        currentPage = LorebookSheetDestination.BOOK
    }

    fun setVisibleEntriesEnabled(enabled: Boolean) {
        val visibleIds = visibleEntries.mapTo(mutableSetOf()) { it.id }
        onEdit(book.copy(entries = book.entries.map { entry ->
            if (entry.id in visibleIds && entry.enabled != enabled) entry.copy(enabled = enabled) else entry
        }))
    }

    @Composable
    fun EntryCard(entry: PromptInjection.RegexInjection, index: Int, modifier: Modifier = Modifier) {
        RegexInjectionEntryCard(
            entry = entry,
            shape = cardGroupItemShape(index, visibleEntries.size),
            modifier = modifier,
            onEdit = { openEntryEditor(entry = entry, isNew = false) },
            onToggleEnabled = { enabled ->
                onEdit(
                    book.copy(
                        entries = book.entries.map {
                            if (it.id == entry.id) it.copy(enabled = enabled) else it
                        }
                    )
                )
            },
            onToggleConstantActive = { constantActive ->
                onEdit(
                    book.copy(
                        entries = book.entries.map {
                            if (it.id == entry.id) {
                                it.copy(constantActive = constantActive)
                            } else {
                                it
                            }
                        }
                    )
                )
            },
            onDuplicate = {
                val insertIndex = book.entries.indexOfFirst { it.id == entry.id }
                val duplicated = entry.copy(
                    id = Uuid.random(),
                    name = if (entry.name.isNotBlank()) {
                        copyNameFormat.format(entry.name)
                    } else {
                        ""
                    },
                )
                val updated = book.entries.toMutableList().apply {
                    if (insertIndex >= 0) {
                        add(insertIndex + 1, duplicated)
                    } else {
                        add(duplicated)
                    }
                }
                onEdit(book.copy(entries = updated))
            },
            onDelete = {
                onEdit(book.copy(entries = book.entries.filterNot { it.id == entry.id }))
            }
        )
    }

    EditorSheet(
        page = currentPage,
        onDismiss = onDismiss,
        hasUnsavedChanges = when (currentPage) {
            LorebookSheetDestination.BOOK -> book != initialBook
            LorebookSheetDestination.ENTRY -> entrySession?.hasUnsavedChanges == true
            LorebookSheetDestination.SIMULATOR -> false
        },
        onBack = if (currentPage != LorebookSheetDestination.BOOK) {
            { closeChildPage() }
        } else {
            null
        },
    ) { destination ->
        when (destination) {
            LorebookSheetDestination.BOOK -> EditorPage(
                title = stringResource(R.string.prompt_page_edit_lorebook),
                onCancel = {
                    if (currentPage == LorebookSheetDestination.BOOK) {
                        onDismiss()
                    }
                },
                onConfirm = {
                    if (currentPage == LorebookSheetDestination.BOOK) {
                        onConfirm()
                    }
                },
                cancelText = stringResource(R.string.prompt_page_cancel),
                confirmText = stringResource(R.string.prompt_page_confirm),
                scrollState = bookScrollState,
            ) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = book.name,
                    onValueChange = { onEdit(book.copy(name = it)) },
                    label = { Text(stringResource(R.string.prompt_page_name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = book.description,
                    onValueChange = { onEdit(book.copy(description = it)) },
                    label = { Text(stringResource(R.string.prompt_page_description)) },
                    modifier = Modifier.fillMaxWidth(),
                )

                CardGroup {
                    switchItem(
                        checked = book.enabled,
                        onCheckedChange = { onEdit(book.copy(enabled = it)) },
                        headlineContent = { Text(stringResource(R.string.prompt_page_enabled)) },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        stringResource(R.string.prompt_page_entries_format, book.entries.size),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = { openSimulator() }) {
                        Icon(HugeIcons.Play, stringResource(R.string.prompt_page_lorebook_simulator))
                    }
                    ItemActionMenu(
                        actions = listOf(
                            ItemAction(
                                text = stringResource(R.string.prompt_page_lorebook_enable_visible),
                                icon = HugeIcons.Add01,
                                enabled = visibleEntries.any { !it.enabled },
                                onClick = { setVisibleEntriesEnabled(true) },
                            ),
                            ItemAction(
                                text = stringResource(R.string.prompt_page_lorebook_disable_visible),
                                icon = HugeIcons.Cancel01,
                                enabled = visibleEntries.any { it.enabled },
                                onClick = { setVisibleEntriesEnabled(false) },
                            ),
                        ),
                    )
                    FilledTonalIconButton(
                        onClick = {
                            openEntryEditor(
                                entry = PromptInjection.RegexInjection(),
                                isNew = true,
                            )
                        },
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(HugeIcons.Add01, stringResource(R.string.prompt_page_add_entry))
                    }
                }

                if (book.entries.size >= 4 || query.isNotEmpty() || filtering) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = query,
                            onValueChange = { query = it },
                            label = { Text(stringResource(R.string.prompt_page_lorebook_search_entries)) },
                            leadingIcon = { Icon(HugeIcons.Search01, contentDescription = null) },
                            trailingIcon = if (query.isNotEmpty()) {
                                {
                                    IconButton(onClick = { query = "" }) {
                                        Icon(HugeIcons.Cancel01, contentDescription = null)
                                    }
                                }
                            } else {
                                null
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Row(
                            modifier = Modifier.horizontalScroll(filterScrollState),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LorebookEntryFilter.entries.forEach { option ->
                                FilterChip(
                                    selected = filter == option,
                                    onClick = { filter = option },
                                    label = { Text(stringResource(option.labelRes)) },
                                )
                            }
                        }
                    }
                }

                if (filtering) {
                    if (visibleEntries.isEmpty()) {
                        Text(
                            text = stringResource(R.string.prompt_page_lorebook_no_entries),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        Column(verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                            visibleEntries.forEachIndexed { index, entry ->
                                key(entry.id) { EntryCard(entry, index) }
                            }
                        }
                    }
                } else {
                    ReorderableColumn(
                        list = book.entries,
                        onSettle = { fromIndex, toIndex ->
                            val entries = book.entries.toMutableList().apply {
                                add(toIndex, removeAt(fromIndex))
                            }
                            onEdit(book.copy(entries = entries))
                        },
                        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    ) { index, entry, isDragging ->
                        key(entry.id) {
                            ReorderableItem {
                                EntryCard(
                                    entry = entry,
                                    index = index,
                                    modifier = longPressReorder(
                                        isDragging = isDragging,
                                        enabled = book.entries.size > 1,
                                    ),
                                )
                            }
                        }
                    }
                }
            }

            LorebookSheetDestination.ENTRY -> {
                val session = entrySession
                if (session != null) {
                    key(session.sessionKey) {
                        LorebookEntryEditorPane(
                            session = session,
                            bookName = book.name,
                            onEdit = { updated ->
                                if (currentPage == LorebookSheetDestination.ENTRY && entrySession === session) {
                                    session.entry = updated
                                }
                            },
                            onBack = { closeChildPage() },
                            onConfirm = { confirmEntryEditor() },
                        )
                    }
                }
            }

            LorebookSheetDestination.SIMULATOR -> LorebookSimulatorPane(
                book = book,
                sample = simulatorSample,
                onSampleChange = { updated ->
                    if (currentPage == LorebookSheetDestination.SIMULATOR) {
                        simulatorSample = updated
                    }
                },
                onBack = { closeChildPage() },
            )
        }
    }
}

@Composable
private fun RegexInjectionEntryCard(
    entry: PromptInjection.RegexInjection,
    shape: Shape,
    modifier: Modifier = Modifier,
    onEdit: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleConstantActive: (Boolean) -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        onClick = onEdit,
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = entry.name.ifEmpty { stringResource(R.string.prompt_page_unnamed_entry) },
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (entry.enabled) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (entry.keywords.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.prompt_page_keywords_format, entry.keywords.joinToString(", ")),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (entry.constantActive) {
                    Tag(type = if (entry.enabled) TagType.INFO else TagType.DEFAULT) {
                        Text(stringResource(R.string.prompt_page_constant_active))
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Switch(
                    checked = entry.enabled,
                    onCheckedChange = onToggleEnabled,
                )
                ItemActionMenu(
                    actions = listOf(
                        ItemAction(
                            text = stringResource(
                                if (entry.constantActive) {
                                    R.string.prompt_page_unset_constant_active
                                } else {
                                    R.string.prompt_page_set_constant_active
                                }
                            ),
                            icon = if (entry.constantActive) HugeIcons.PinOff else HugeIcons.Pin,
                            enabled = !entry.constantActive || entry.keywords.isNotEmpty(),
                            onClick = { onToggleConstantActive(!entry.constantActive) },
                        ),
                        ItemAction(
                            text = stringResource(R.string.prompt_page_duplicate_entry),
                            icon = HugeIcons.Copy01,
                            onClick = onDuplicate,
                        ),
                        ItemAction(
                            text = stringResource(R.string.prompt_page_delete),
                            icon = HugeIcons.Delete01,
                            destructive = true,
                            onClick = onDelete,
                        ),
                    )
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LorebookEntryEditorPane(
    session: LorebookEntrySession,
    bookName: String,
    onEdit: (PromptInjection.RegexInjection) -> Unit,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    val entry = session.entry
    val scrollState = rememberScrollState()
    val canSave = entry.keywords.isNotEmpty() || entry.constantActive

    fun addKeyword() {
        val trimmed = session.newKeyword.trim()
        if (trimmed.isNotEmpty()) {
            if (trimmed !in entry.keywords) {
                onEdit(entry.copy(keywords = entry.keywords + trimmed))
            }
            session.newKeyword = ""
        }
    }

    EditorPage(
        title = stringResource(
            if (session.isNew) R.string.prompt_page_add_entry else R.string.prompt_page_edit_entry
        ),
        subtitle = bookName.takeIf { it.isNotBlank() },
        isChild = true,
        onCancel = onBack,
        onConfirm = onConfirm,
        confirmEnabled = canSave,
        cancelText = stringResource(R.string.prompt_page_cancel),
        confirmText = stringResource(R.string.prompt_page_confirm),
        scrollState = scrollState,
    ) {
        OutlinedTextField(
            shape = MaterialTheme.shapes.medium,
            value = entry.name,
            onValueChange = { onEdit(entry.copy(name = it)) },
            label = { Text(stringResource(R.string.prompt_page_name)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        CardGroup {
            switchItem(
                checked = entry.enabled,
                onCheckedChange = { onEdit(entry.copy(enabled = it)) },
                headlineContent = { Text(stringResource(R.string.prompt_page_enabled)) },
            )
        }

        CardGroup(
            title = { Text(stringResource(R.string.prompt_page_keywords_label)) },
        ) {
            formItem {
                if (entry.keywords.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        entry.keywords.forEach { keyword ->
                            InputChip(
                                selected = false,
                                onClick = {
                                    onEdit(entry.copy(keywords = entry.keywords - keyword))
                                },
                                label = { Text(keyword) },
                                trailingIcon = {
                                    Icon(
                                        imageVector = HugeIcons.Cancel01,
                                        contentDescription = stringResource(R.string.prompt_page_delete),
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        shape = MaterialTheme.shapes.medium,
                        value = session.newKeyword,
                        onValueChange = { session.newKeyword = it },
                        label = { Text(stringResource(R.string.prompt_page_new_keyword)) },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { addKeyword() }),
                    )
                    FilledTonalIconButton(
                        onClick = { addKeyword() },
                        enabled = session.newKeyword.isNotBlank(),
                        shapes = IconButtonDefaults.shapes(),
                    ) {
                        Icon(HugeIcons.Add01, stringResource(R.string.prompt_page_add))
                    }
                }
            }

            switchItem(
                checked = entry.useRegex,
                onCheckedChange = { onEdit(entry.copy(useRegex = it)) },
                headlineContent = { Text(stringResource(R.string.prompt_page_use_regex)) },
            )

            switchItem(
                checked = entry.caseSensitive,
                onCheckedChange = { onEdit(entry.copy(caseSensitive = it)) },
                headlineContent = { Text(stringResource(R.string.prompt_page_case_sensitive)) },
            )

            switchItem(
                checked = entry.constantActive,
                onCheckedChange = { onEdit(entry.copy(constantActive = it)) },
                supportingContent = { Text(stringResource(R.string.prompt_page_constant_active_desc)) },
                headlineContent = { Text(stringResource(R.string.prompt_page_constant_active)) },
            )

            formItem {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = session.scanDepthText,
                    onValueChange = { text ->
                        val parsed = text.toIntOrNull()
                        if (text.isEmpty() || (parsed != null && parsed >= 0)) {
                            session.scanDepthText = text
                            parsed?.let { onEdit(entry.copy(scanDepth = it.coerceAtLeast(0))) }
                        }
                    },
                    label = { Text(stringResource(R.string.prompt_page_scan_depth)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }

        CardGroup(
            title = { Text(stringResource(R.string.prompt_page_injection_position)) },
        ) {
            formItem {
                InjectionPositionSelector(
                    position = entry.position,
                    onSelect = { onEdit(entry.copy(position = it)) },
                )

                AnimatedVisibility(visible = entry.position == InjectionPosition.AT_DEPTH) {
                    OutlinedTextField(
                        shape = MaterialTheme.shapes.medium,
                        value = session.injectDepthText,
                        onValueChange = { text ->
                            val parsed = text.toIntOrNull()
                            if (text.isEmpty() || (parsed != null && parsed >= 0)) {
                                session.injectDepthText = text
                                parsed?.let { onEdit(entry.copy(injectDepth = it)) }
                            }
                        },
                        label = { Text(stringResource(R.string.prompt_page_inject_depth)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                }

                AnimatedVisibility(visible = entry.position.usesStandaloneMessage()) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = stringResource(R.string.prompt_page_injection_role),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        InjectionRoleSelector(
                            role = entry.role,
                            onSelect = { onEdit(entry.copy(role = it)) },
                        )
                    }
                }
            }

            formItem {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = session.priorityText,
                    onValueChange = { text ->
                        val parsed = text.toIntOrNull()
                        if (text.isEmpty() || text == "-" || parsed != null) {
                            session.priorityText = text
                            parsed?.let { onEdit(entry.copy(priority = it)) }
                        }
                    },
                    label = { Text(stringResource(R.string.prompt_page_priority_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
            }
        }

        OutlinedTextField(
            shape = MaterialTheme.shapes.medium,
            value = entry.content,
            onValueChange = { onEdit(entry.copy(content = it)) },
            label = { Text(stringResource(R.string.prompt_page_injection_content)) },
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 180.dp),
            minLines = 6,
            maxLines = 14,
        )
    }
}
