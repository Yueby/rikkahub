package me.rerere.rikkahub.ui.components.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAny
import androidx.compose.ui.util.fastFilter
import androidx.compose.ui.util.fastForEach
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.filterByKeywords
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.DragDropHorizontal
import me.rerere.hugeicons.stroke.Favourite
import me.rerere.hugeicons.stroke.Image03
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Text
import me.rerere.hugeicons.stroke.Tick02
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.hooks.rememberSharedPreferenceString
import me.rerere.rikkahub.utils.toDp
import me.rerere.ui.icons.HeartIcon
import me.rerere.ui.theme.semanticColors
import org.koin.compose.koinInject
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import kotlin.uuid.Uuid

class ModelListState internal constructor(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
) {
    var modelId by mutableStateOf(modelId)
        private set

    var providers by mutableStateOf(providers)
        private set

    var type by mutableStateOf(type)
        private set

    var visible by mutableStateOf(false)
        private set

    val currentModel: Model?
        get() = modelId?.let { providers.findModelById(it) }

    val filteredProviders: List<ProviderSetting>
        get() = providers.fastFilter { provider ->
            provider.enabled && provider.models.fastAny { model -> model.type == type }
        }

    fun open() {
        visible = true
    }

    fun close() {
        visible = false
    }

    internal fun update(
        modelId: Uuid?,
        providers: List<ProviderSetting>,
        type: ModelType,
    ) {
        this.modelId = modelId
        this.providers = providers
        this.type = type
    }
}

@Composable
fun rememberModelListState(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
): ModelListState {
    return remember {
        ModelListState(
            modelId = modelId,
            providers = providers,
            type = type,
        )
    }.also {
        it.update(
            modelId = modelId,
            providers = providers,
            type = type,
        )
    }
}

@Composable
fun ModelSelector(
    modelId: Uuid?,
    providers: List<ProviderSetting>,
    type: ModelType,
    modifier: Modifier = Modifier,
    onlyIcon: Boolean = false,
    allowClear: Boolean = false,
    onSelect: (Model) -> Unit
) {
    val state = rememberModelListState(
        modelId = modelId,
        providers = providers,
        type = type,
    )

    ModelSelectorButton(
        state = state,
        modifier = modifier,
        onlyIcon = onlyIcon,
        allowClear = allowClear,
        onClear = { onSelect(Model()) },
    )

    ModelListSheet(
        state = state,
        onSelect = onSelect,
    )
}

@Composable
internal fun ModelSelectorButton(
    state: ModelListState,
    modifier: Modifier = Modifier,
    onlyIcon: Boolean = false,
    allowClear: Boolean = false,
    onClear: () -> Unit = {},
) {
    val model = state.currentModel

    if (!onlyIcon) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = {
                    state.open()
                },
                modifier = modifier
            ) {
                model?.modelId?.let {
                    AutoAIIcon(
                        it, Modifier
                            .padding(end = 4.dp)
                            .size(36.dp),
                        color = Color.Transparent
                    )
                }
                Text(
                    text = model?.displayName ?: stringResource(R.string.model_list_select_model),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall
                )
            }
            if (allowClear && model != null) {
                IconButton(
                    onClick = onClear,
                ) {
                    Icon(
                        imageVector = HugeIcons.Cancel01,
                        contentDescription = stringResource(R.string.clear)
                    )
                }
            }
        }
    } else {
        IconButton(
            onClick = {
                state.open()
            },
        ) {
            if (model != null) {
                AutoAIIcon(
                    modifier = Modifier.size(36.dp),
                    name = model.modelId,
                    color = Color.Transparent
                )
            } else {
                Icon(
                    imageVector = HugeIcons.Brain02,
                    contentDescription = stringResource(R.string.setting_model_page_chat_model),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

// 显示当前模型的胶囊按钮，样式和 Select 保持一致，点击后由调用方打开模型列表
// 给了 onClear 时，满足 showClear 后右侧显示清除按钮；placeholder 是没选模型时显示的文字
@Composable
internal fun ModelField(
    model: Model?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = stringResource(R.string.model_list_select_model),
    onClear: (() -> Unit)? = null,
    showClear: Boolean = model != null,
    isWarning: Boolean = false,
) {
    Surface(
        onClick = onClick,
        tonalElevation = 4.dp,
        shape = CircleShape,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (model != null) {
                AutoAIIcon(
                    name = model.modelId,
                    modifier = Modifier.size(24.dp),
                    color = Color.Transparent,
                )
            } else if (isWarning) {
                Icon(
                    imageVector = HugeIcons.Alert02,
                    contentDescription = null,
                    tint = MaterialTheme.semanticColors.warning.foreground,
                    modifier = Modifier.size(20.dp),
                )
            }
            Text(
                text = model?.displayName ?: placeholder,
                style = MaterialTheme.typography.bodyMedium,
                color = if (model == null && isWarning) {
                    MaterialTheme.semanticColors.warning.foreground
                } else {
                    Color.Unspecified
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (onClear != null && showClear) {
                Icon(
                    imageVector = HugeIcons.Cancel01,
                    contentDescription = stringResource(R.string.clear),
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable(onClick = onClear),
                )
            } else {
                Icon(
                    imageVector = HugeIcons.ArrowDown01,
                    contentDescription = null,
                )
            }
        }
    }
}

@Composable
fun ModelListSheet(
    state: ModelListState,
    onSelect: (Model) -> Unit,
) {
    if (!state.visible) return

    val coroutineScope = rememberCoroutineScope()
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )

    fun dismiss() {
        coroutineScope.launch {
            sheetState.hide()
            state.close()
        }
    }

    ModalBottomSheet(
        onDismissRequest = {
            state.close()
        },
        sheetState = sheetState,
        containerColor = BottomSheetDefaults.ContainerColor,
    ) {
        Column(
            modifier = Modifier
                .padding(8.dp)
                .fillMaxHeight(0.8f)
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ModelList(
                currentModel = state.modelId,
                providers = state.filteredProviders,
                modelType = state.type,
                onSelect = {
                    onSelect(it)
                    dismiss()
                },
                onDismiss = {
                    dismiss()
                }
            )
        }
    }
}

@Composable
internal fun ModelSearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = stringResource(R.string.model_list_search_placeholder),
) {
    val shape = RoundedCornerShape(50)
    Surface(
        shape = shape,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
    ) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(placeholder) },
            shape = shape,
            colors = TextFieldDefaults.colors(
                unfocusedIndicatorColor = Color.Transparent,
                focusedIndicatorColor = Color.Transparent,
                focusedContainerColor = Color.Transparent,
                unfocusedContainerColor = Color.Transparent,
            ),
            leadingIcon = { Icon(HugeIcons.Search01, null) },
            singleLine = true,
        )
    }
}

private data class ModelGroup(val provider: ProviderSetting?, val headerIndex: Int) {
    val key = provider?.let { "header:${it.id}" } ?: "header:favorite"
}

@Composable
private fun ColumnScope.ModelList(
    currentModel: Uuid? = null,
    providers: List<ProviderSetting>,
    modelType: ModelType,
    onSelect: (Model) -> Unit,
    onDismiss: () -> Unit
) {
    val coroutineScope = rememberCoroutineScope()
    val settingsStore = koinInject<SettingsStore>()
    val settings = settingsStore.settingsFlow
        .collectAsStateWithLifecycle()

    var searchKeywords by remember { mutableStateOf("") }
    val searching = searchKeywords.isNotBlank()
    // 拖动排序时先改这份本地顺序，松手再写回设置。设置是异步回到界面的，拖到边缘自动滚动时拖拽库每帧都会按
    // 旧布局再算一次移动，直接改设置会让顺序被反复改回去，看起来就是来回抽搐
    var draggingFavoriteOrder by remember { mutableStateOf<List<Uuid>?>(null) }
    // 搜索结果只在对应提供商下出现一次，收藏状态仍显示在模型行右侧。
    val favoriteIds = if (searching) emptyList() else draggingFavoriteOrder ?: settings.value.favoriteModels
    val favoriteModels = favoriteIds.mapNotNull { modelId ->
        val model = settings.value.providers.findModelById(modelId) ?: return@mapNotNull null
        if (model.type != modelType) return@mapNotNull null
        val provider = model.findProvider(providers = settings.value.providers, checkOverwrite = false) ?: return@mapNotNull null
        model to provider
    }

    // 折叠的供应商（持久化），搜索时全部展开
    var collapsedProvidersPref by rememberSharedPreferenceString("model_list_collapsed_providers", "")
    val collapsedProviders = remember(collapsedProvidersPref) {
        collapsedProvidersPref.orEmpty().split(",").filter { it.isNotBlank() }.toSet()
    }
    // 仅本次打开时展开选中模型所在组，不改写用户保存的折叠状态。收藏优先定位。
    var expandedOnOpen by remember {
        val provider = if (currentModel != null && favoriteModels.none { it.first.id == currentModel }) {
            providers.firstOrNull { provider -> provider.models.any { it.id == currentModel } }
        } else {
            null
        }
        mutableStateOf(provider?.id)
    }
    fun isCollapsed(provider: ProviderSetting): Boolean =
        searchKeywords.isBlank() && provider.id != expandedOnOpen && provider.id.toString() in collapsedProviders

    fun toggleCollapsed(provider: ProviderSetting) {
        val id = provider.id.toString()
        val collapsed = provider.id != expandedOnOpen && id in collapsedProviders
        if (provider.id == expandedOnOpen) expandedOnOpen = null
        collapsedProvidersPref = (if (collapsed) collapsedProviders - id else collapsedProviders + id)
            .joinToString(",")
    }

    val typeFilteredModelsByProvider = remember(providers, modelType) {
        providers.associate { provider ->
            provider.id to provider.models.fastFilter { it.type == modelType }
        }
    }

    val searchFilteredModelsByProvider = remember(typeFilteredModelsByProvider, searchKeywords) {
        typeFilteredModelsByProvider.mapValues { (_, models) -> models.filterByKeywords(searchKeywords) }
    }

    val visibleModelsByProvider = remember(
        providers, searchFilteredModelsByProvider, collapsedProviders, searchKeywords, expandedOnOpen
    ) {
        providers.associate { provider ->
            provider.id to if (isCollapsed(provider)) emptyList() else searchFilteredModelsByProvider[provider.id].orEmpty()
        }
    }

    val groups = remember(providers, favoriteModels.size, visibleModelsByProvider, searching) {
        buildList {
            var index = if (providers.isEmpty()) 1 else 0
            if (favoriteModels.isNotEmpty()) {
                add(ModelGroup(null, index))
                index += 1 + favoriteModels.size
            }
            providers.fastForEach { provider ->
                if (searching && visibleModelsByProvider[provider.id].isNullOrEmpty()) return@fastForEach
                add(ModelGroup(provider, index))
                index += 1 + visibleModelsByProvider[provider.id].orEmpty().size
            }
        }
    }

    val initialSelection = remember {
        if (currentModel == null) return@remember null
        groups.firstNotNullOfOrNull { group ->
            val index = if (group.provider == null) {
                favoriteModels.indexOfFirst { it.first.id == currentModel }
            } else {
                visibleModelsByProvider[group.provider.id].orEmpty().indexOfFirst { it.id == currentModel }
            }
            if (index < 0) null else group.headerIndex to (group.headerIndex + 1 + index)
        }
    }
    // 从上一行开始，长列表无需从组首滚动。吸顶时按实测高度对齐，避免标题下露出半行。
    val lazyListState = rememberLazyListState(
        initialFirstVisibleItemIndex = initialSelection?.second?.minus(1) ?: 0
    )
    LaunchedEffect(lazyListState) {
        val (headerIndex, modelIndex) = initialSelection ?: return@LaunchedEffect
        val layout = snapshotFlow { lazyListState.layoutInfo }.first { it.visibleItemsInfo.isNotEmpty() }
        val header = layout.visibleItemsInfo.firstOrNull { it.index == headerIndex } ?: return@LaunchedEffect
        val model = layout.visibleItemsInfo.firstOrNull { it.index == modelIndex }
        val inset = header.size + layout.mainAxisItemSpacing
        if (model == null || (header.offset == 0 && model.offset != inset) ||
            model.offset + model.size > layout.viewportEndOffset
        ) {
            lazyListState.scrollToItem(modelIndex, -inset)
        }
    }
    val reorderableState = rememberReorderableLazyListState(lazyListState) { from, to ->
        // 列表里只显示当前类型的收藏，下标和完整的收藏列表对不上，按 key 找到对应的模型再移动
        val ids = (draggingFavoriteOrder ?: settings.value.favoriteModels).toMutableList()
        val fromPos = ids.indexOfFirst { "favorite:$it" == from.key }
        val toPos = ids.indexOfFirst { "favorite:$it" == to.key }
        if (fromPos >= 0 && toPos >= 0) {
            ids.add(toPos, ids.removeAt(fromPos))
            draggingFavoriteOrder = ids
        }
    }
    val haptic = LocalHapticFeedback.current

    fun toggleFavorite(model: Model) {
        coroutineScope.launch {
            // 按最新设置判断，避免连点时重复追加。
            settingsStore.update { settings ->
                val ids = settings.favoriteModels
                settings.copy(favoriteModels = if (model.id in ids) ids.filter { it != model.id } else ids + model.id)
            }
        }
    }

    ModelSearchField(
        value = searchKeywords,
        onValueChange = {
            searchKeywords = it
            lazyListState.requestScrollToItem(0)
        },
    )

    LazyColumn(
        state = lazyListState,
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        contentPadding = PaddingValues(start = 8.dp, end = 8.dp, bottom = 8.dp),
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        if (providers.isEmpty() || groups.isEmpty()) {
            item {
                Text(
                    text = stringResource(
                        if (providers.isEmpty()) R.string.model_list_no_providers else R.string.search_page_no_results
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.semanticColors.muted,
                    modifier = Modifier.padding(8.dp)
                )
            }
        }

        if (favoriteModels.isNotEmpty()) {
            stickyHeader(key = groups.first().key) {
                Text(
                    text = stringResource(R.string.model_list_favorite),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BottomSheetDefaults.ContainerColor)
                        .padding(8.dp)
                )
            }

            itemsIndexed(
                items = favoriteModels,
                key = { _, item -> "favorite:${item.first.id}" }
            ) { index, (model, provider) ->
                ReorderableItem(
                    state = reorderableState,
                    key = "favorite:${model.id}"
                ) { isDragging ->
                    ModelItem(
                        model = model,
                        index = index,
                        count = favoriteModels.size,
                        onSelect = onSelect,
                        modifier = Modifier
                            .scale(if (isDragging) 0.95f else 1f)
                            .animateItem(),
                        providerSetting = provider,
                        selected = model.id == currentModel,
                        onDismiss = onDismiss,
                        favorite = true,
                        onToggleFavorite = { toggleFavorite(model) },
                        dragHandle = {
                            val handle = Modifier
                                // 手柄先收到按下事件，再阻止整行的点击和长按。
                                .pointerInput(Unit) {
                                    awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
                                }
                                .longPressDraggableHandle(
                                    onDragStarted = {
                                        haptic.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                                    },
                                    onDragStopped = {
                                        haptic.performHapticFeedback(HapticFeedbackType.GestureEnd)
                                        val order = draggingFavoriteOrder ?: return@longPressDraggableHandle
                                        coroutineScope.launch {
                                            settingsStore.update { it.copy(favoriteModels = order) }
                                            // 写盘时界面已经收到新设置，这时再撤掉本地顺序不会闪回旧顺序。
                                            // 写盘期间可能已经开始下一次拖动，那时的本地顺序要留给下一次松手保存
                                            if (draggingFavoriteOrder === order) draggingFavoriteOrder = null
                                        }
                                    }
                                )
                            Icon(
                                imageVector = HugeIcons.DragDropHorizontal,
                                contentDescription = stringResource(R.string.search_page_sort),
                                modifier = handle.padding(vertical = 12.dp, horizontal = 4.dp).size(24.dp),
                            )
                        }
                    )
                }
            }
        }

        groups.fastForEach { group ->
            val providerSetting = group.provider ?: return@fastForEach
            val collapsed = isCollapsed(providerSetting)
            stickyHeader(key = group.key) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(BottomSheetDefaults.ContainerColor)
                        .clip(MaterialTheme.shapes.small)
                        .then(if (searching) Modifier else Modifier.clickable { toggleCollapsed(providerSetting) })
                        .padding(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (!searching) {
                        Icon(
                            imageVector = if (collapsed) HugeIcons.ArrowRight01 else HugeIcons.ArrowDown01,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    }

                    Text(
                        text = providerSetting.name,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )

                    Spacer(modifier = Modifier.weight(1f))

                    ProviderQuotaText(
                        providerSetting = providerSetting,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            val models = visibleModelsByProvider[providerSetting.id].orEmpty()
            itemsIndexed(
                items = models,
                key = { _, model -> model.id }
            ) { index, model ->
                ModelItem(
                    model = model,
                    index = index,
                    count = models.size,
                    onSelect = onSelect,
                    modifier = Modifier.animateItem(),
                    providerSetting = providerSetting,
                    selected = currentModel == model.id,
                    onDismiss = onDismiss,
                    favorite = model.id in settings.value.favoriteModels,
                    onToggleFavorite = { toggleFavorite(model) },
                )
            }
        }
    }

    if (groups.size > 1) {
        ModelGroupButtons(groups, lazyListState)
    }
}

@Composable
private fun ModelGroupButtons(groups: List<ModelGroup>, listState: LazyListState) {
    val scope = rememberCoroutineScope()
    // 尾部短分组无法滚到首行。保留点击目标，直到用户再次手动滚动。
    var requested by remember(groups) { mutableStateOf<Int?>(null) }
    LaunchedEffect(listState, groups) {
        listState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) requested = null
        }
    }
    val current by remember(groups, listState) {
        derivedStateOf {
            requested?.takeIf { index ->
                listState.isScrollInProgress || listState.layoutInfo.visibleItemsInfo.any { it.key == groups[index].key }
            } ?: groups.indexOfLast { it.headerIndex <= listState.firstVisibleItemIndex }.coerceAtLeast(0)
        }
    }
    val buttons = rememberLazyListState(initialFirstVisibleItemIndex = current)
    // 高亮随列表同步，纵向滚动结束后才将被遮挡的按钮移入视口。
    LaunchedEffect(current, listState.isScrollInProgress, groups) {
        if (listState.isScrollInProgress || buttons.isScrollInProgress) return@LaunchedEffect
        val layout = buttons.layoutInfo
        val button = layout.visibleItemsInfo.firstOrNull { it.key == groups[current].key }
        if (button == null || button.offset < 0 || button.offset + button.size > layout.viewportEndOffset) {
            buttons.animateScrollToItem(current)
        }
    }
    LazyRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 8.dp),
        state = buttons
    ) {
        itemsIndexed(groups, key = { _, group -> group.key }) { index, group ->
            ToggleButton(
                checked = index == current,
                onCheckedChange = {
                    requested = index
                    scope.launch { listState.animateScrollToItem(group.headerIndex) }
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                ),
            ) {
                val provider = group.provider
                if (provider == null) {
                    Icon(HeartIcon, contentDescription = null, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
                } else {
                    AutoAIIcon(name = provider.name, modifier = Modifier.size(ToggleButtonDefaults.IconSize))
                }
                Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                Text(provider?.name ?: stringResource(R.string.model_list_favorite), maxLines = 1)
            }
        }
    }
}

@Composable
private fun ModelItem(
    model: Model,
    providerSetting: ProviderSetting,
    index: Int,
    count: Int,
    selected: Boolean,
    favorite: Boolean,
    onToggleFavorite: () -> Unit,
    onSelect: (Model) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    dragHandle: @Composable (() -> Unit)? = null,
) {
    val navController = LocalNavController.current
    ModelRow(
        model = model,
        index = index,
        count = count,
        modifier = modifier,
        selected = selected,
        onClick = { onSelect(model) },
        onLongClick = {
            onDismiss()
            navController.navigate(Screen.SettingProviderDetail(providerSetting.id.toString()))
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggleFavorite) {
                    if (favorite) {
                        Icon(
                            HeartIcon,
                            contentDescription = stringResource(R.string.chat_message_remove_favorite),
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary,
                        )
                    } else {
                        Icon(
                            HugeIcons.Favourite,
                            contentDescription = stringResource(R.string.chat_message_add_favorite),
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                dragHandle?.invoke()
            }
        },
    )
}

@Composable
internal fun ModelRow(
    model: Model,
    index: Int,
    count: Int,
    modifier: Modifier = Modifier,
    title: String = model.displayName,
    selected: Boolean? = null,
    onClick: (() -> Unit)? = null,
    onLongClick: (() -> Unit)? = null,
    extraCapabilities: @Composable () -> Unit = {},
    trailingContent: @Composable () -> Unit,
) {
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val padding = PaddingValues(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp)
    val colors = ListItemDefaults.segmentedColors(
        containerColor = MaterialTheme.colorScheme.surface,
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedSupportingContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        selectedTrailingContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    )
    val leading: @Composable () -> Unit = {
        Box {
            AutoAIIcon(name = model.modelId, modifier = Modifier.size(36.dp))
            if (selected == true) {
                Icon(
                    imageVector = HugeIcons.Tick02,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .size(16.dp)
                        .padding(2.dp),
                )
            }
        }
    }
    val supporting: @Composable () -> Unit = { ModelCapabilities(model, extraCapabilities) }
    val headline: @Composable () -> Unit = {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    when {
        onClick == null -> SegmentedListItem(
            shapes = shapes,
            modifier = modifier,
            contentPadding = padding,
            colors = colors,
            leadingContent = leading,
            supportingContent = supporting,
            trailingContent = trailingContent,
        ) { headline() }
        selected == null -> SegmentedListItem(
            onClick = onClick,
            onLongClick = onLongClick,
            shapes = shapes,
            modifier = modifier,
            contentPadding = padding,
            colors = colors,
            leadingContent = leading,
            supportingContent = supporting,
            trailingContent = trailingContent,
        ) { headline() }
        else -> SegmentedListItem(
            selected = selected,
            onClick = onClick,
            onLongClick = onLongClick,
            shapes = shapes,
            modifier = modifier,
            contentPadding = padding,
            colors = colors,
            leadingContent = leading,
            supportingContent = supporting,
            trailingContent = trailingContent,
        ) { headline() }
    }
}

@Composable
private fun ModelCapabilities(model: Model, extraCapabilities: @Composable () -> Unit) {
    val style = MaterialTheme.typography.labelSmall
    val icon = Modifier.size((style.fontSize.toDp() + 3.dp).coerceAtMost(18.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Tag(type = TagType.INFO, modifier = Modifier.align(Alignment.CenterVertically)) {
            Text(modelTypeLabel(model))
        }
        Tag(type = TagType.SUCCESS, modifier = Modifier.align(Alignment.CenterVertically)) {
            model.inputModalities.fastForEach { ModalityIcon(it, icon) }
            Icon(HugeIcons.ArrowRight01, contentDescription = null, modifier = icon)
            model.outputModalities.fastForEach { ModalityIcon(it, icon) }
        }
        if (model.abilities.isNotEmpty()) {
            Row(
                modifier = Modifier.align(Alignment.CenterVertically),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                model.abilities.fastForEach { ability ->
                    when (ability) {
                        ModelAbility.TOOL -> Tag(type = TagType.WARNING) {
                            Icon(
                                HugeIcons.Tools,
                                contentDescription = stringResource(R.string.setting_provider_page_tool),
                                modifier = icon,
                            )
                        }
                        ModelAbility.REASONING -> Tag(type = TagType.INFO) {
                            Icon(
                                painterResource(R.drawable.deepthink),
                                contentDescription = stringResource(R.string.setting_provider_page_reasoning),
                                modifier = icon,
                            )
                        }
                    }
                }
            }
        }
        extraCapabilities()
    }
}

@Composable
private fun ModalityIcon(modality: Modality, modifier: Modifier) {
    when (modality) {
        Modality.TEXT -> Icon(HugeIcons.Text, stringResource(R.string.setting_provider_page_text), modifier)
        Modality.IMAGE -> Icon(HugeIcons.Image03, stringResource(R.string.setting_provider_page_image), modifier)
    }
}

@Composable
private fun modelTypeLabel(model: Model) = stringResource(
    when (model.type) {
        ModelType.CHAT -> R.string.setting_provider_page_chat_model
        ModelType.EMBEDDING -> R.string.setting_provider_page_embedding_model
        ModelType.IMAGE -> R.string.setting_provider_page_image_model
    }
)
