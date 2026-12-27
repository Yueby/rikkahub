package me.rerere.rikkahub.ui.pages.setting

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconToggleButton
import androidx.compose.material3.FloatingToolbarDefaults.ScreenOffset
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.toast.ToastType
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import me.rerere.ai.provider.BuiltInTools
import me.rerere.ai.provider.Modality
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderManager
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.TextGenerationParams
import me.rerere.ai.provider.filterByKeywords
import me.rerere.ai.provider.supportsQuota
import me.rerere.ai.registry.ModelRegistry
import me.rerere.ai.ui.UIMessage
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.Connect
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.Package01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Share01
import me.rerere.hugeicons.stroke.Tick01
import me.rerere.hugeicons.stroke.Tools
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.account.preserveCredential
import me.rerere.rikkahub.ui.components.ai.ExtensionEmptyState
import me.rerere.rikkahub.ui.components.ai.ModelAbilityTag
import me.rerere.rikkahub.ui.components.ai.ModelModalityTag
import me.rerere.rikkahub.ui.components.ai.ModelSelector
import me.rerere.rikkahub.ui.components.ai.ModelTypeTag
import me.rerere.rikkahub.ui.components.ai.ProviderQuotaText
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.ConnectedMultiChoiceButtons
import me.rerere.rikkahub.ui.components.ui.EditorPage
import me.rerere.rikkahub.ui.components.ui.EditorSheet
import me.rerere.rikkahub.ui.components.ui.ItemAction
import me.rerere.rikkahub.ui.components.ui.ItemActionMenu
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.ShareSheet
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.longPressReorder
import me.rerere.rikkahub.ui.components.ui.rememberShareSheetState
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.pages.assistant.detail.CustomBodies
import me.rerere.rikkahub.ui.pages.assistant.detail.CustomBodyDrafts
import me.rerere.rikkahub.ui.pages.assistant.detail.CustomHeaders
import me.rerere.rikkahub.ui.pages.assistant.detail.SectionHeader
import me.rerere.rikkahub.ui.pages.setting.components.ProviderConfigure
import me.rerere.rikkahub.ui.pages.setting.components.ProviderConnectionTestDialog
import me.rerere.rikkahub.ui.pages.setting.components.SettingProviderQuotaQuery
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.UiState
import me.rerere.rikkahub.utils.formatNumber
import me.rerere.rikkahub.utils.plus
import me.rerere.ui.components.RikkaConfirmDialog
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

private enum class ProviderDetailTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int,
) : PagerTab {
    CONFIG(HugeIcons.Tools, R.string.setting_provider_page_configuration),
    MODELS(HugeIcons.Package01, R.string.setting_provider_page_models),
    ADVANCED(HugeIcons.Settings03, R.string.setting_provider_page_advanced_settings);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

private enum class ModelFormTab(
    val icon: ImageVector,
    @param:StringRes val labelRes: Int,
) {
    BASIC(HugeIcons.Package01, R.string.setting_provider_page_basic_settings),
    ADVANCED(HugeIcons.Settings03, R.string.setting_provider_page_advanced_settings),
    BUILT_IN_TOOLS(HugeIcons.Tools, R.string.setting_page_built_in_tools),
}

private const val MODEL_EDITOR_ROOT_PAGE = 0
private const val MODEL_EDITOR_OVERRIDE_PAGE = 1

@Composable
fun SettingProviderDetailPage(id: Uuid, vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val provider = settings.providers.find { it.id == id } ?: return
    val pager = rememberPagerState { ProviderDetailTab.entries.size }
    val toaster = LocalToaster.current
    val context = LocalContext.current

    val onEdit = { newProvider: ProviderSetting ->
        vm.updateSettings { latest ->
            latest.copy(
                providers = latest.providers.map {
                    if (newProvider.id == it.id) {
                        newProvider.preserveCredential(it)
                    } else {
                        it
                    }
                }
            )
        }
    }
    val onDelete = {
        vm.updateSettings { latest ->
            latest.copy(providers = latest.providers.filter { it.id != provider.id })
        }
        navController.popBackStack()
    }

    Scaffold(
        containerColor = CustomColors.topBarColors.containerColor,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    BackButton()
                },
                colors = CustomColors.topBarColors,
                title = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AutoAIIcon(provider.name, modifier = Modifier.size(22.dp))
                        Text(text = provider.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                actions = {
                    // 账号型提供商离开账号就没法用，不提供分享
                    if (provider !is ProviderSetting.Account) {
                        val shareSheetState = rememberShareSheetState()
                        ShareSheet(shareSheetState)
                        IconButton(
                            onClick = {
                                shareSheetState.show(provider)
                            }
                        ) {
                            Icon(HugeIcons.Share01, null)
                        }
                    }
                }
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(it)
                .consumeWindowInsets(it)
        ) {
            PagerTabs(
                pagerState = pager,
                tabs = ProviderDetailTab.entries,
                modifier = Modifier.padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (ProviderDetailTab.entries[page]) {
                    ProviderDetailTab.CONFIG -> {
                        SettingProviderConfigPage(
                            provider = provider,
                            onEdit = {
                                onEdit(it)
                                toaster.show(
                                    context.getString(R.string.setting_provider_page_save_success),
                                    type = ToastType.Success
                                )
                            },
                            onDelete = {
                                onDelete()
                            }
                        )
                    }

                    ProviderDetailTab.MODELS -> {
                        SettingProviderModelPage(
                            provider = provider,
                            onEdit = onEdit
                        )
                    }

                    ProviderDetailTab.ADVANCED -> {
                        SettingProviderAdvancedPage(
                            provider = provider,
                            onEdit = onEdit
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingProviderConfigPage(
    provider: ProviderSetting,
    onEdit: (ProviderSetting) -> Unit,
    onDelete: () -> Unit
) {
    var internalProvider by remember(provider) { mutableStateOf(provider) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showTestDialog by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(true) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .floatingToolbarVerticalNestedScroll(
                    expanded = expanded,
                    onExpand = { expanded = true },
                    onCollapse = { expanded = false },
                )
                .verticalScroll(rememberScrollState())
                // 底部留出悬浮工具栏的位置
                .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 128.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            ProviderConfigure(
                provider = internalProvider,
                onEdit = {
                    internalProvider = it
                }
            )

            // 账号类的额度查询写死在 Provider 里，没有这一项
            (internalProvider as? ProviderSetting.ApiKey)?.let { apiKeyProvider ->
                SettingProviderQuotaQuery(
                    provider = apiKeyProvider,
                    // 额度按已保存的配置查，没开就不留这一行
                    supportingContent = if (provider.supportsQuota) {
                        { ProviderQuotaText(providerSetting = provider) }
                    } else null,
                    onEdit = { internalProvider = apiKeyProvider.withQuotaQuery(it) }
                )
            }
        }

        // 键盘弹出时收起，不然会盖住正在输入的那一行
        AnimatedVisibility(
            visible = !WindowInsets.isImeVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -ScreenOffset),
            enter = fadeIn() + scaleIn(initialScale = 0.8f),
            exit = fadeOut() + scaleOut(targetScale = 0.8f),
        ) {
            HorizontalFloatingToolbar(
                expanded = expanded,
                colors = CustomColors.floatingToolbarColors,
                leadingContent = {
                    IconButton(onClick = { showTestDialog = true }) {
                        Icon(HugeIcons.Connect, null)
                    }

                    if (!internalProvider.builtIn) {
                        IconButton(
                            onClick = {
                                showDeleteDialog = true
                            },
                        ) {
                            Icon(HugeIcons.Delete01, stringResource(R.string.delete))
                        }
                    }
                },
            ) {
                Button(
                    onClick = {
                        val providerToSave: ProviderSetting = internalProvider
                        onEdit(providerToSave.copyProvider(name = providerToSave.name.trim()))
                    }
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            HugeIcons.FloppyDisk,
                            contentDescription = stringResource(R.string.setting_provider_page_save)
                        )
                        AnimatedVisibility(expanded) {
                            Row {
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.setting_provider_page_save))
                            }
                        }
                    }
                }
            }
        }
    }

    // 工具栏在键盘弹出时会被移出 composition，dialog 不能挂在它下面
    if (showTestDialog) {
        ProviderConnectionTestDialog(
            internalProvider = internalProvider,
            onDismissRequest = { showTestDialog = false },
        )
    }

    // Delete confirmation dialog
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
        Text(stringResource(R.string.setting_provider_page_delete_dialog_text))
    }
}

@Composable
private fun SettingProviderModelPage(
    provider: ProviderSetting,
    onEdit: (ProviderSetting) -> Unit
) {
    ModelList(
        providerSetting = provider,
        onUpdateProvider = onEdit
    )
}

@Composable
private fun SettingProviderAdvancedPage(
    provider: ProviderSetting,
    onEdit: (ProviderSetting) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CustomHeaders(
            headers = provider.customHeaders,
            onUpdate = { headers ->
                onEdit(provider.copyProvider(customHeaders = headers))
            }
        )
    }
}

@Composable
private fun ModelList(
    providerSetting: ProviderSetting,
    onUpdateProvider: (ProviderSetting) -> Unit
) {
    val providerManager = koinInject<ProviderManager>()
    // 增删、排序已添加的模型不影响远端列表，去掉 models 再作为 key，避免每次编辑都重新请求
    val listKey = remember(providerSetting) { providerSetting.copyProvider(models = emptyList()) }
    var refreshCount by remember { mutableIntStateOf(0) }
    val remoteModels by key(listKey) {
        produceState(RemoteModels(), refreshCount) {
            value = value.copy(loading = true, error = null)
            value = try {
                val models = providerManager.getProviderByType(listKey)
                    .listModels(listKey)
                    .sortedBy { it.modelId }
                RemoteModels(models = models)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                e.printStackTrace()
                // 失败时保留上次拿到的列表
                value.copy(loading = false, error = e)
            }
        }
    }
    val catalog = remoteModels
    val missingModels = remember(providerSetting.models, catalog) {
        if (catalog.loading || catalog.error != null) {
            emptyList()
        } else {
            findMissingProviderModels(providerSetting.models, catalog.models.map { it.modelId })
        }
    }
    val missingModelIds = remember(missingModels) { missingModels.mapTo(mutableSetOf()) { it.id } }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val lazyListState = rememberLazyListState()
    val reorderableLazyListState = rememberReorderableLazyListState(lazyListState) { from, to ->
        val fromIndex = providerSetting.models.indexOfFirst { it.id == from.key }
        val toIndex = providerSetting.models.indexOfFirst { it.id == to.key }
        if (fromIndex >= 0 && toIndex >= 0) {
            onUpdateProvider(providerSetting.moveMove(fromIndex, toIndex))
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        if (providerSetting.models.isEmpty()) {
            ExtensionEmptyState(
                message = stringResource(R.string.setting_provider_page_no_models),
                description = stringResource(R.string.setting_provider_page_add_models_hint),
                icon = HugeIcons.Package01,
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .floatingToolbarVerticalNestedScroll(
                        expanded = expanded,
                        onExpand = { expanded = true },
                        onCollapse = { expanded = false },
                    ),
                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 128.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
                state = lazyListState
            ) {
                items(providerSetting.models, key = { it.id }) { item ->
                    ReorderableItem(
                        state = reorderableLazyListState,
                        key = item.id
                    ) { isDragging ->
                        ModelCard(
                            model = item,
                            missingFromCatalog = item.id in missingModelIds,
                            onDelete = {
                                onUpdateProvider(providerSetting.delModel(item))
                            },
                            onEdit = { editedModel ->
                                onUpdateProvider(providerSetting.editModel(editedModel))
                            },
                            parentProvider = providerSetting,
                            modifier = longPressReorder(isDragging),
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
        ) {
            AddModelButton(
                remoteModels = remoteModels,
                onRefresh = { refreshCount++ },
                selectedModels = providerSetting.models,
                onAddModel = {
                    onUpdateProvider(providerSetting.addModel(it))
                },
                onRemoveModel = {
                    onUpdateProvider(providerSetting.delModel(it))
                },
                expanded = expanded,
                parentProvider = providerSetting,
                onUpdateProvider = onUpdateProvider
            )
        }
    }
}

internal fun findMissingProviderModels(addedModels: List<Model>, remoteModelIds: Collection<String>): List<Model> {
    val catalogIds = remoteModelIds.filterTo(mutableSetOf(), String::isNotBlank)
    if (catalogIds.isEmpty()) return emptyList()
    return addedModels.filter { it.modelId.isNotBlank() && it.modelId !in catalogIds }
}

@Composable
private fun ModelEditorSheet(
    initialModel: Model,
    isEdit: Boolean,
    parentProvider: ProviderSetting,
    onDismiss: () -> Unit,
    onConfirm: (Model) -> Unit,
) {
    // 父草稿、当前分页、上下文自定义输入及滚动位置全部 hoist 在面板上层，避免切子页退出动画时丢输入或重置
    var modelDraft by remember(initialModel.id) { mutableStateOf(initialModel) }
    val bodyDrafts = remember(initialModel.id) { CustomBodyDrafts() }
    var activePage by remember(initialModel.id) { mutableIntStateOf(MODEL_EDITOR_ROOT_PAGE) }
    var selectedTab by remember(initialModel.id) { mutableStateOf(ModelFormTab.BASIC) }
    var overrideDraft by remember(initialModel.id) { mutableStateOf<ProviderSetting?>(null) }
    var overrideSessionKey by remember(initialModel.id) { mutableIntStateOf(0) }
    val initialOverride = remember(initialModel.id, overrideSessionKey) { overrideDraft }
    var isCustomContextLength by remember(initialModel.id) {
        mutableStateOf(initialModel.contextLength !in ContextLengthPresets)
    }
    var customContextLengthText by remember(initialModel.id) {
        mutableStateOf(initialModel.contextLength.toString())
    }
    val tabBarScrollState = rememberScrollState()
    val tabScrollStates = remember(initialModel.id) {
        ModelFormTab.entries.associateWith { ScrollState(0) }
    }
    val overrideScrollState = remember(initialModel.id, overrideSessionKey) {
        ScrollState(0)
    }

    val canConfirm = !bodyDrafts.hasErrors && modelDraft.displayName.isNotBlank() &&
        (isEdit || modelDraft.modelId.isNotBlank())

    val openOverride: (ProviderSetting) -> Unit = { initial ->
        if (activePage == MODEL_EDITOR_ROOT_PAGE) {
            overrideDraft = initial
            overrideSessionKey++
            activePage = MODEL_EDITOR_OVERRIDE_PAGE
        }
    }
    // 返回/取消子页只切回根页，保留 overrideDraft 供 AnimatedContent 退出动画渲染，不改父草稿
    val closeOverride: () -> Unit = {
        if (activePage == MODEL_EDITOR_OVERRIDE_PAGE) {
            activePage = MODEL_EDITOR_ROOT_PAGE
        }
    }
    val confirmOverride: () -> Unit = {
        if (activePage == MODEL_EDITOR_OVERRIDE_PAGE) {
            overrideDraft?.let { current ->
                modelDraft = modelDraft.copy(
                    providerOverwrite = current.copyProvider(
                        name = current.name.trim(),
                        models = emptyList(), // 这里必须设置为空，不然会导致循环依赖JSON
                    )
                )
            }
            activePage = MODEL_EDITOR_ROOT_PAGE
        }
    }

    EditorSheet(
        page = activePage,
        onDismiss = onDismiss,
        onBack = if (activePage == MODEL_EDITOR_OVERRIDE_PAGE) closeOverride else null,
        hasUnsavedChanges = if (activePage == MODEL_EDITOR_OVERRIDE_PAGE) {
            overrideDraft != initialOverride
        } else {
            bodyDrafts.hasErrors || modelDraft != initialModel ||
                customContextLengthText != initialModel.contextLength.toString()
        },
    ) { targetPage ->
        when (targetPage) {
            MODEL_EDITOR_ROOT_PAGE -> {
                EditorPage(
                    title = stringResource(
                        if (isEdit) R.string.setting_provider_page_edit_model
                        else R.string.setting_provider_page_add_model
                    ),
                    subtitle = if (isEdit) {
                        modelDraft.modelId.takeIf { it.isNotBlank() }
                    } else {
                        parentProvider.name.takeIf { it.isNotBlank() }
                    },
                    onCancel = {
                        if (activePage == MODEL_EDITOR_ROOT_PAGE) {
                            onDismiss()
                        }
                    },
                    onConfirm = {
                        if (activePage == MODEL_EDITOR_ROOT_PAGE && canConfirm) {
                            onConfirm(modelDraft.copy(displayName = modelDraft.displayName.trim()))
                        }
                    },
                    confirmEnabled = canConfirm,
                    confirmText = stringResource(
                        if (isEdit) R.string.confirm else R.string.setting_provider_page_add
                    ),
                    scrollState = tabScrollStates.getValue(selectedTab),
                ) {
                    ModelSettingsForm(
                        model = modelDraft,
                        bodyDrafts = bodyDrafts,
                        onModelChange = { updated ->
                            if (activePage == MODEL_EDITOR_ROOT_PAGE) {
                                modelDraft = updated
                            }
                        },
                        isEdit = isEdit,
                        parentProvider = parentProvider,
                        selectedTab = selectedTab,
                        onSelectTab = { tab ->
                            if (activePage == MODEL_EDITOR_ROOT_PAGE) {
                                selectedTab = tab
                            }
                        },
                        tabBarScrollState = tabBarScrollState,
                        isCustomContextLength = isCustomContextLength,
                        customContextLengthText = customContextLengthText,
                        onCustomContextLengthChange = { custom ->
                            if (activePage == MODEL_EDITOR_ROOT_PAGE) {
                                isCustomContextLength = custom
                            }
                        },
                        onCustomContextLengthTextChange = { text ->
                            if (activePage == MODEL_EDITOR_ROOT_PAGE) {
                                customContextLengthText = text
                            }
                        },
                        onOpenProviderOverride = openOverride,
                    )
                }
            }

            MODEL_EDITOR_OVERRIDE_PAGE -> {
                EditorPage(
                    title = stringResource(R.string.setting_provider_page_configure_provider_override),
                    subtitle = modelDraft.displayName.ifBlank { modelDraft.modelId }.takeIf { it.isNotBlank() },
                    isChild = true,
                    onCancel = closeOverride,
                    onConfirm = confirmOverride,
                    confirmEnabled = overrideDraft != null,
                    confirmText = stringResource(R.string.confirm),
                    scrollState = overrideScrollState,
                ) {
                    key(overrideSessionKey) {
                        overrideDraft?.let { provider ->
                            ProviderConfigure(
                                provider = provider,
                                allowTypeSwitch = true,
                                onEdit = { updated ->
                                    if (activePage == MODEL_EDITOR_OVERRIDE_PAGE) {
                                        overrideDraft = updated
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelFormTabBar(
    selectedTab: ModelFormTab,
    onSelectTab: (ModelFormTab) -> Unit,
    scrollState: ScrollState,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(scrollState)
            .selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ModelFormTab.entries.fastForEach { tab ->
            val selected = tab == selectedTab
            ToggleButton(
                checked = selected,
                onCheckedChange = {
                    if (!selected) onSelectTab(tab)
                },
                modifier = Modifier.semantics { role = Role.Tab },
                colors = ToggleButtonDefaults.colors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                ),
            ) {
                AnimatedVisibility(
                    visible = selected,
                    enter = expandHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(),
                    exit = shrinkHorizontally(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(),
                ) {
                    Row {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = null,
                            modifier = Modifier.size(ToggleButtonDefaults.IconSize),
                        )
                        Spacer(Modifier.width(ToggleButtonDefaults.IconSpacing))
                    }
                }
                Text(
                    text = stringResource(tab.labelRes),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun ModelSettingsForm(
    model: Model,
    bodyDrafts: CustomBodyDrafts,
    onModelChange: (Model) -> Unit,
    isEdit: Boolean,
    parentProvider: ProviderSetting?,
    selectedTab: ModelFormTab,
    onSelectTab: (ModelFormTab) -> Unit,
    tabBarScrollState: ScrollState,
    isCustomContextLength: Boolean,
    customContextLengthText: String,
    onCustomContextLengthChange: (Boolean) -> Unit,
    onCustomContextLengthTextChange: (String) -> Unit,
    onOpenProviderOverride: (ProviderSetting) -> Unit,
) {
    fun setModelId(id: String) {
        val inputModality = ModelRegistry.MODEL_INPUT_MODALITIES.getData(id)
        val outputModality = ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(id)
        val abilities = ModelRegistry.MODEL_ABILITIES.getData(id)
        onModelChange(
            model.copy(
                modelId = id,
                displayName = id,
                inputModalities = inputModality,
                outputModalities = outputModality,
                abilities = abilities
            )
        )
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ModelFormTabBar(
            selectedTab = selectedTab,
            onSelectTab = onSelectTab,
            scrollState = tabBarScrollState,
        )

        when (selectedTab) {
            ModelFormTab.BASIC -> {
                // 基本设置
                CardGroup {
                    formItem {
                        OutlinedTextField(
                            shape = MaterialTheme.shapes.medium,
                            value = model.modelId,
                            onValueChange = {
                                if (!isEdit) {
                                    setModelId(it.trim())
                                }
                            },
                            label = { Text(stringResource(R.string.setting_provider_page_model_id)) },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                if (!isEdit) {
                                    Text(stringResource(R.string.setting_provider_page_model_id_placeholder))
                                }
                            },
                            enabled = !isEdit,
                        )
                    }

                    formItem {
                        OutlinedTextField(
                            shape = MaterialTheme.shapes.medium,
                            value = model.displayName,
                            onValueChange = {
                                onModelChange(model.copy(displayName = it))
                            },
                            label = {
                                Text(
                                    stringResource(
                                        if (isEdit) R.string.setting_provider_page_model_name
                                        else R.string.setting_provider_page_model_display_name
                                    )
                                )
                            },
                            modifier = Modifier.fillMaxWidth(),
                            placeholder = {
                                if (!isEdit) {
                                    Text(stringResource(R.string.setting_provider_page_model_display_name_placeholder))
                                }
                            },
                        )
                    }
                }

                CardGroup {
                    formItem(
                        headlineContent = { Text(stringResource(R.string.setting_provider_page_model_type)) },
                    ) {
                        ModelTypeSelector(
                            selectedType = model.type,
                            onTypeSelected = {
                                onModelChange(model.copy(type = it))
                            },
                        )
                    }

                    if (model.type == ModelType.CHAT) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_provider_page_input_modality)) },
                        ) {
                            ModalityMultiChoiceButtons(
                                selected = model.inputModalities,
                                onUpdate = {
                                    onModelChange(model.copy(inputModalities = it))
                                },
                            )
                        }

                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_provider_page_output_modality)) },
                        ) {
                            ModalityMultiChoiceButtons(
                                selected = model.outputModalities,
                                onUpdate = {
                                    onModelChange(model.copy(outputModalities = it))
                                },
                            )
                        }

                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_provider_page_abilities)) },
                        ) {
                            ModelAbilityButtons(
                                abilities = model.abilities,
                                onUpdateAbilities = {
                                    onModelChange(model.copy(abilities = it))
                                },
                            )
                        }
                    }
                }

                if (model.type == ModelType.CHAT) {
                    CardGroup {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.setting_provider_page_context_length)) },
                        ) {
                            ModelContextLengthSelector(
                                contextLength = model.contextLength,
                                isCustom = isCustomContextLength,
                                customText = customContextLengthText,
                                onCustomChange = onCustomContextLengthChange,
                                onCustomTextChange = onCustomContextLengthTextChange,
                                onUpdateContextLength = {
                                    onModelChange(model.copy(contextLength = it))
                                },
                            )
                        }
                    }
                }
            }

            ModelFormTab.ADVANCED -> {
                // 覆盖配置是提供商的独立副本，账号凭据不能复制出去，账号型提供商不支持覆盖
                if (parentProvider !is ProviderSetting.Account) {
                    ProviderOverrideSettings(
                        providerOverride = model.providerOverwrite,
                        onConfigureProviderOverride = onOpenProviderOverride,
                        onRemoveProviderOverride = {
                            onModelChange(model.copy(providerOverwrite = null))
                        },
                        parentProvider = parentProvider,
                    )
                }

                CustomHeaders(
                    headers = model.customHeaders,
                    onUpdate = { headers ->
                        onModelChange(model.copy(customHeaders = headers))
                    },
                )

                CustomBodies(
                    customBodies = model.customBodies,
                    drafts = bodyDrafts,
                    onUpdate = { bodies ->
                        onModelChange(model.copy(customBodies = bodies))
                    },
                )
            }

            ModelFormTab.BUILT_IN_TOOLS -> {
                BuiltInToolsSettings(
                    tools = model.tools,
                    onUpdateTools = { tools ->
                        onModelChange(model.copy(tools = tools))
                    },
                )
            }
        }
    }
}

/** 提供商远端的可用模型列表，[error] 不为空时 [models] 是上次成功拿到的结果 */
private data class RemoteModels(
    val models: List<Model> = emptyList(),
    val loading: Boolean = false,
    val error: Throwable? = null,
)

@Composable
private fun AddModelButton(
    remoteModels: RemoteModels,
    onRefresh: () -> Unit,
    selectedModels: List<Model>,
    expanded: Boolean,
    onAddModel: (Model) -> Unit,
    onRemoveModel: (Model) -> Unit,
    parentProvider: ProviderSetting,
    onUpdateProvider: (ProviderSetting) -> Unit
) {
    var addingModel by remember { mutableStateOf<Model?>(null) }

    Row(
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ModelPicker(
            remoteModels = remoteModels,
            onRefresh = onRefresh,
            selectedModels = selectedModels,
            onModelSelected = { model ->
                val inputModalities = ModelRegistry.MODEL_INPUT_MODALITIES.getData(model.modelId)
                val outputModalities = ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(model.modelId)
                val abilities = ModelRegistry.MODEL_ABILITIES.getData(model.modelId)
                onAddModel(
                    model.copy(
                        inputModalities = inputModalities,
                        outputModalities = outputModalities,
                        abilities = abilities
                    )
                )
            },
            onModelDeselected = { model ->
                onRemoveModel(model)
            },
            onAllModelSelected = {
                onUpdateProvider(
                    parentProvider.copyProvider(
                        models = parentProvider.models + it.filter { model ->
                            parentProvider.models.none { existing -> existing.modelId == model.modelId }
                        }.map { model ->
                            model.copy(
                                inputModalities = ModelRegistry.MODEL_INPUT_MODALITIES.getData(model.modelId),
                                outputModalities = ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(model.modelId),
                                abilities = ModelRegistry.MODEL_ABILITIES.getData(model.modelId)
                            )
                        }
                    )
                )
            },
            onAllModelDeselected = { filteredModels ->
                onUpdateProvider(
                    parentProvider.copyProvider(
                        models = parentProvider.models.filter { model ->
                            filteredModels.none { filtered -> filtered.modelId == model.modelId }
                        }
                    )
                )
            }
        )

        Button(
            onClick = {
                addingModel = Model()
            }
        ) {
            Row(
                modifier = Modifier,
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    HugeIcons.Add01,
                    contentDescription = stringResource(R.string.setting_provider_page_add_model)
                )
                AnimatedVisibility(expanded) {
                    Row {
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(stringResource(R.string.setting_provider_page_add_new_model))
                    }
                }
            }
        }
    }

    addingModel?.let { initialModel ->
        ModelEditorSheet(
            initialModel = initialModel,
            isEdit = false,
            parentProvider = parentProvider,
            onDismiss = { addingModel = null },
            onConfirm = { newModel ->
                onAddModel(newModel)
                addingModel = null
            },
        )
    }
}

@Composable
private fun ModelPicker(
    remoteModels: RemoteModels,
    onRefresh: () -> Unit,
    selectedModels: List<Model>,
    onModelSelected: (Model) -> Unit,
    onModelDeselected: (Model) -> Unit,
    onAllModelSelected: (List<Model>) -> Unit,
    onAllModelDeselected: (List<Model>) -> Unit
) {
    var showModal by remember { mutableStateOf(false) }
    if (showModal) {
        ModalBottomSheet(
            onDismissRequest = { showModal = false },
            sheetState = rememberBottomSheetState(initialValue = SheetValue.Hidden, enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)),
        ) {
            var filterText by remember { mutableStateOf("") }
            val filteredModels = remoteModels.models.filterByKeywords(filterText)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.9f)
                    .padding(8.dp)
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 标题栏和添加所有按钮
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = stringResource(R.string.setting_provider_page_avaliable_models),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f),
                    )

                    IconButton(
                        onClick = onRefresh,
                        enabled = !remoteModels.loading,
                    ) {
                        Icon(HugeIcons.Refresh01, contentDescription = stringResource(R.string.refresh))
                    }

                    val unselectedCount = filteredModels.count { model ->
                        selectedModels.none { it.modelId == model.modelId }
                    }

                    TextButton(
                        onClick = {
                            if (unselectedCount > 0) {
                                onAllModelSelected(filteredModels)
                            } else {
                                onAllModelDeselected(filteredModels)
                            }
                        },
                    ) {
                        Text(
                            if (unselectedCount > 0) stringResource(
                                R.string.setting_provider_page_select_all,
                                unselectedCount
                            ) else stringResource(R.string.setting_provider_page_deselect_models)
                        )
                    }
                }

                if (remoteModels.loading) {
                    LinearWavyProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    )
                }

                remoteModels.error?.let { error ->
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp),
                    ) {
                        Text(
                            text = error.message ?: error.javaClass.simpleName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
                    contentPadding = PaddingValues(8.dp),
                ) {
                    itemsIndexed(filteredModels) { index, it ->
                        Surface(
                            shape = cardGroupItemShape(index, filteredModels.size),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(
                                    12.dp
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 12.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
                            ) {
                                AutoAIIcon(
                                    it.modelId,
                                    Modifier.size(32.dp)
                                )
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(
                                        4.dp
                                    ),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Text(
                                        text = it.modelId,
                                        style = MaterialTheme.typography.titleSmall,
                                    )

                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        val modelMeta = remember(it) {
                                            it.copy(
                                                inputModalities = ModelRegistry.MODEL_INPUT_MODALITIES.getData(it.modelId),
                                                outputModalities = ModelRegistry.MODEL_OUTPUT_MODALITIES.getData(it.modelId),
                                                abilities = ModelRegistry.MODEL_ABILITIES.getData(it.modelId),
                                            )
                                        }
                                        ModelModalityTag(
                                            model = modelMeta,
                                        )
                                        ModelAbilityTag(
                                            model = modelMeta,
                                        )
                                    }
                                }
                                val added = selectedModels.any { model -> model.modelId == it.modelId }
                                FilledTonalIconToggleButton(
                                    checked = added,
                                    onCheckedChange = { checked ->
                                        if (checked) {
                                            onModelSelected(it)
                                        } else {
                                            // 从selectedModels中计算出要删除的model，因为删除需要id匹配，而不是ModelId
                                            onModelDeselected(selectedModels.firstOrNull { model -> model.modelId == it.modelId }
                                                ?: it)
                                        }
                                    }
                                ) {
                                    Icon(if (added) HugeIcons.Tick01 else HugeIcons.Add01, null)
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = filterText,
                    onValueChange = {
                        filterText = it
                    },
                    label = { Text(stringResource(R.string.setting_provider_page_filter_placeholder)) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(stringResource(R.string.setting_provider_page_filter_example))
                    },
                )
            }
        }
    }
    BadgedBox(
        badge = {
            if (remoteModels.models.isNotEmpty()) {
                Badge {
                    Text(remoteModels.models.size.toString())
                }
            }
        }
    ) {
        IconButton(
            onClick = {
                showModal = true
            }
        ) {
            Icon(HugeIcons.Package01, null)
        }
    }
}

@Composable
private fun ModelTypeSelector(
    selectedType: ModelType,
    onTypeSelected: (ModelType) -> Unit
) {
    ConnectedChoiceButtons(
        options = ModelType.entries,
        selected = selectedType,
        onSelect = onTypeSelected,
    ) { type, selected ->
        ConnectedChoiceLabel(
            text = stringResource(
                when (type) {
                    ModelType.CHAT -> R.string.setting_provider_page_chat_model
                    ModelType.EMBEDDING -> R.string.setting_provider_page_embedding_model
                    ModelType.IMAGE -> R.string.setting_provider_page_image_model
                }
            ),
            selected = selected,
        )
    }
}

@Composable
private fun ModalityMultiChoiceButtons(
    selected: List<Modality>,
    onUpdate: (List<Modality>) -> Unit,
) {
    ConnectedMultiChoiceButtons(
        options = Modality.entries,
        selected = selected,
        onToggle = { modality, checked ->
            onUpdate(if (checked) selected + modality else selected - modality)
        },
    ) { modality, isSelected ->
        ConnectedChoiceLabel(
            text = stringResource(
                when (modality) {
                    Modality.TEXT -> R.string.setting_provider_page_text
                    Modality.IMAGE -> R.string.setting_provider_page_image
                }
            ),
            selected = isSelected,
            icon = HugeIcons.Tick01,
        )
    }
}

@Composable
fun ModalAbilitySelector(
    abilities: List<ModelAbility>,
    onUpdateAbilities: (List<ModelAbility>) -> Unit
) {
    Text(
        stringResource(R.string.setting_provider_page_abilities),
        style = MaterialTheme.typography.titleSmall
    )
    ModelAbilityButtons(
        abilities = abilities,
        onUpdateAbilities = onUpdateAbilities,
    )
}

@Composable
private fun ModelAbilityButtons(
    abilities: List<ModelAbility>,
    onUpdateAbilities: (List<ModelAbility>) -> Unit,
) {
    ConnectedMultiChoiceButtons(
        options = ModelAbility.entries,
        selected = abilities,
        onToggle = { ability, checked ->
            onUpdateAbilities(if (checked) abilities + ability else abilities - ability)
        },
    ) { ability, selected ->
        ConnectedChoiceLabel(
            text = stringResource(
                when (ability) {
                    ModelAbility.TOOL -> R.string.setting_provider_page_tool
                    ModelAbility.REASONING -> R.string.setting_provider_page_reasoning
                }
            ),
            selected = selected,
            icon = HugeIcons.Tick01,
        )
    }
}

// 常见的上下文窗口大小，其余的走自定义输入
private val ContextLengthPresets = listOf(128_000, 200_000, 1_000_000)

@Composable
private fun ModelContextLengthSelector(
    contextLength: Int,
    isCustom: Boolean,
    customText: String,
    onCustomChange: (Boolean) -> Unit,
    onCustomTextChange: (String) -> Unit,
    onUpdateContextLength: (Int) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // null 表示自定义
        ConnectedChoiceButtons(
            options = ContextLengthPresets + null,
            selected = if (isCustom) null else contextLength,
            onSelect = { preset ->
                onCustomChange(preset == null)
                if (preset != null) {
                    onCustomTextChange(preset.toString())
                    onUpdateContextLength(preset)
                }
            },
        ) { preset, selected ->
            ConnectedChoiceLabel(
                text = preset?.formatNumber() ?: stringResource(R.string.setting_provider_page_context_length_custom),
                selected = selected,
            )
        }
        AnimatedVisibility(visible = isCustom) {
            OutlinedTextField(
                shape = MaterialTheme.shapes.medium,
                value = customText,
                onValueChange = { value ->
                    val filtered = value.filter { it.isDigit() }
                    onCustomTextChange(filtered)
                    // 输入过程中允许为空，只有合法的正整数才写回模型
                    filtered.toIntOrNull()?.takeIf { it > 0 }?.let(onUpdateContextLength)
                },
                modifier = Modifier.fillMaxWidth(),
                suffix = { Text("tokens") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                singleLine = true,
                isError = (customText.toIntOrNull() ?: 0) <= 0,
            )
        }
    }
}

@Composable
private fun ModelCard(
    model: Model,
    missingFromCatalog: Boolean,
    modifier: Modifier = Modifier,
    onDelete: () -> Unit,
    onEdit: (Model) -> Unit,
    parentProvider: ProviderSetting
) {
    var editingModel by remember { mutableStateOf<Model?>(null) }
    var showDeleteDialog by remember { mutableStateOf(false) }

    editingModel?.let { initialModel ->
        ModelEditorSheet(
            initialModel = initialModel,
            isEdit = true,
            parentProvider = parentProvider,
            onDismiss = { editingModel = null },
            onConfirm = { edited ->
                onEdit(edited)
                editingModel = null
            },
        )
    }

    Card(
        onClick = { editingModel = model.copy() },
        modifier = modifier,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = CustomColors.listItemColors.containerColor
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 4.dp, bottom = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                shape = MaterialTheme.shapes.small,
            ) {
                AutoAIIcon(
                    name = model.modelId,
                    modifier = Modifier.size(36.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = model.displayName,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (model.providerOverwrite != null) {
                        Tag(type = TagType.INFO) {
                            Text(
                                model.providerOverwrite?.javaClass?.simpleName ?: model.providerOverwrite?.name
                                ?: "ProviderOverwrite"
                            )
                        }
                    }
                    ModelTypeTag(model = model)
                    ModelModalityTag(model = model)
                    ModelAbilityTag(model = model)
                    if (missingFromCatalog) {
                        Tag(type = TagType.WARNING) {
                            Text(stringResource(R.string.setting_provider_page_model_unlisted))
                        }
                    }
                }
            }

            ItemActionMenu(
                actions = listOf(
                    ItemAction(
                        text = stringResource(R.string.delete),
                        icon = HugeIcons.Delete01,
                        destructive = true,
                        onClick = { showDeleteDialog = true },
                    ),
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
        Text(stringResource(R.string.common_delete_confirm_message, model.displayName))
    }
}

@Composable
private fun BuiltInToolsSettings(
    tools: Set<BuiltInTools>,
    onUpdateTools: (Set<BuiltInTools>) -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.setting_page_built_in_tools),
            description = stringResource(R.string.setting_page_built_in_tools_desc),
        )

        val availableTools = listOf(
            BuiltInTools.Search to Pair(
                stringResource(R.string.setting_page_built_in_tools_search),
                stringResource(R.string.setting_page_built_in_tools_search_desc)
            ),
            BuiltInTools.UrlContext to Pair(
                stringResource(R.string.setting_page_built_in_tools_url_context),
                stringResource(R.string.setting_page_built_in_tools_url_context_desc)
            ),
            BuiltInTools.ImageGeneration to Pair(
                stringResource(R.string.setting_page_built_in_tools_image_generation),
                stringResource(R.string.setting_page_built_in_tools_image_generation_desc)
            )
        )

        CardGroup {
            availableTools.fastForEach { (tool, info) ->
                val (title, description) = info
                val checked = tool in tools
                switchItem(
                    checked = checked,
                    onCheckedChange = { enabled ->
                        onUpdateTools(if (enabled) tools + tool else tools - tool)
                    },
                    supportingContent = { Text(description) },
                    headlineContent = { Text(title) },
                )
            }
        }
    }
}

@Composable
private fun ProviderOverrideSettings(
    providerOverride: ProviderSetting?,
    onConfigureProviderOverride: (ProviderSetting) -> Unit,
    onRemoveProviderOverride: () -> Unit,
    parentProvider: ProviderSetting?
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.setting_provider_page_provider_override),
            description = stringResource(R.string.setting_provider_page_provider_override_desc),
        )

        if (providerOverride != null) {
            CardGroup {
                item(
                    onClick = {
                        onConfigureProviderOverride(
                            providerOverride.copyProvider(
                                models = emptyList(), // 这里必须设置为空，不然会导致循环依赖JSON
                            )
                        )
                    },
                    leadingContent = {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            AutoAIIcon(
                                name = providerOverride.name,
                                modifier = Modifier.size(36.dp),
                            )
                        }
                    },
                    headlineContent = {
                        Text(
                            text = providerOverride.name.ifBlank { providerOverride::class.simpleName.orEmpty() },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    supportingContent = providerOverride::class.simpleName?.let { typeName ->
                        {
                            Text(
                                text = typeName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    trailingContent = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(onClick = onRemoveProviderOverride) {
                                Icon(
                                    imageVector = HugeIcons.Cancel01,
                                    contentDescription = stringResource(
                                        R.string.setting_provider_page_remove_provider_override
                                    ),
                                )
                            }
                            Icon(
                                imageVector = HugeIcons.ArrowRight01,
                                contentDescription = stringResource(
                                    R.string.setting_provider_page_configure_provider_override
                                ),
                            )
                        }
                    },
                )
            }
        } else {
            CardGroup {
                item(
                    onClick = parentProvider?.let { parent ->
                        {
                            onConfigureProviderOverride(
                                parent.copyProvider(
                                    id = Uuid.random(),
                                    builtIn = false,
                                    models = emptyList(), // 这里必须设置为空，不然会导致循环依赖JSON
                                    description = {},
                                )
                            )
                        }
                    },
                    leadingContent = {
                        CardGroupIcon(HugeIcons.Add01)
                    },
                    headlineContent = {
                        Text(stringResource(R.string.setting_provider_page_add_provider_override))
                    },
                    trailingContent = {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                        )
                    },
                )
            }
        }
    }
}
