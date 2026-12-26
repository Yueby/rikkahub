package me.rerere.rikkahub.ui.pages.chat

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.adaptive.currentWindowDpSize
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.CheckList
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.GitFork
import me.rerere.hugeicons.stroke.LeftToRightListBullet
import me.rerere.hugeicons.stroke.Menu03
import me.rerere.hugeicons.stroke.MessageAdd01
import me.rerere.hugeicons.stroke.MoreVertical
import me.rerere.hugeicons.stroke.Share04
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChatScrollMode
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.datastore.findProvider
import me.rerere.rikkahub.data.datastore.getSelectedASRProvider
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.enhancement.cards.CardHostActions
import me.rerere.rikkahub.enhancement.cards.CardSendConfirmDialog
import me.rerere.rikkahub.enhancement.cards.LocalCardHostActions
import me.rerere.rikkahub.enhancement.cards.PendingCardSend
import me.rerere.rikkahub.enhancement.cards.recentCardChatMessages
import me.rerere.rikkahub.enhancement.extensions.ExtensionCapability
import me.rerere.rikkahub.enhancement.extensions.ExtensionCommandCompletionProvider
import me.rerere.rikkahub.enhancement.extensions.ExtensionCommandOutcome
import me.rerere.rikkahub.enhancement.extensions.ExtensionCommandResultDialog
import me.rerere.rikkahub.enhancement.extensions.ExtensionCommandRunner
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.reliability.PromptDebugSheet
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.ChatError
import me.rerere.rikkahub.service.SessionActivity
import me.rerere.rikkahub.ui.components.ai.BackgroundTasksSheet
import me.rerere.rikkahub.ui.components.ai.ChatAttachmentPickerActions
import me.rerere.rikkahub.ui.components.ai.ChatInput
import me.rerere.rikkahub.ui.components.ai.ChatTopBarCapsule
import me.rerere.rikkahub.ui.components.ai.FilesPicker
import me.rerere.rikkahub.ui.components.ai.SearchMode
import me.rerere.rikkahub.ui.components.ai.completion.WorkspaceCompletionProvider
import me.rerere.rikkahub.ui.components.ai.rememberChatAttachmentPickerActions
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.ChatInputState
import me.rerere.rikkahub.data.ai.transformers.normalizedQuote
import me.rerere.rikkahub.ui.hooks.EditStateContent
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.home.isHomeTwoPane
import me.rerere.rikkahub.utils.base64Decode
import me.rerere.rikkahub.utils.navigateToChatPage
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf
import kotlin.uuid.Uuid

@Composable
fun ChatPage(id: Uuid, text: String?, files: List<Uri>, nodeId: Uuid? = null, assistantId: Uuid? = null) {
    val vm: ChatVM = koinViewModel(
        parameters = {
            parametersOf(id.toString(), assistantId?.toString())
        }
    )
    val navController = LocalNavController.current
    val scope = rememberCoroutineScope()

    val setting by vm.settings.collectAsStateWithLifecycle()
    val conversation by vm.conversation.collectAsStateWithLifecycle()
    val loadingJob by vm.conversationJob.collectAsStateWithLifecycle()
    val processingStatus by vm.processingStatus.collectAsStateWithLifecycle()
    val replyMessageId by vm.replyMessageId.collectAsStateWithLifecycle()
    val currentChatModel by vm.currentChatModel.collectAsStateWithLifecycle()
    val assistant by vm.assistant.collectAsStateWithLifecycle()
    val errors by vm.errors.collectAsStateWithLifecycle()

    // 新会话发出第一条消息前，跟随抽屉当前选中的文件夹（#2133）
    val drawerVm: ChatDrawerVM = koinViewModel(viewModelStoreOwner = LocalContext.current as ComponentActivity)
    val selectedFolderId by drawerVm.selectedFolderId.collectAsStateWithLifecycle()
    // IM 模式没有抽屉，新会话不归入任何文件夹
    val imMode = navController.isImMode
    LaunchedEffect(selectedFolderId, imMode) {
        vm.updateDraftFolder(if (imMode) null else selectedFolderId)
    }

    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    val softwareKeyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    // Handle back press when drawer is open
    // IM 模式不显示抽屉：从打开的抽屉进设置再开启 IM 模式时，恢复出的抽屉状态仍是打开的，不能拦截返回
    BackHandler(enabled = !imMode && drawerState.isOpen) {
        scope.launch {
            drawerState.close()
        }
    }

    // Clear input focus so popup transitions cannot reopen the keyboard.
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            focusManager.clearFocus(force = true)
            softwareKeyboardController?.hide()
        }
    }

    val windowAdaptiveInfo = currentWindowDpSize()
    val isBigScreen =
        windowAdaptiveInfo.width > windowAdaptiveInfo.height && windowAdaptiveInfo.width >= 1100.dp

    // 进入大屏（永久抽屉）模式时重置抽屉状态为关闭，
    // 避免从横屏旋转回竖屏后，模态抽屉残留为打开状态且无法关闭（#1304）
    LaunchedEffect(isBigScreen) {
        if (isBigScreen && drawerState.isOpen) {
            drawerState.close()
        }
    }

    val startVoiceMode = rememberVoiceModeStarter(vm, setting)

    val inputState = vm.inputState

    // 处理传入的 files 和 text 参数，和草稿的先后由 VM 决定
    LaunchedEffect(files, text) {
        vm.applyIncomingContent(files, text?.base64Decode())
    }

    val chatListState = rememberLazyListState()
    LaunchedEffect(nodeId, conversation.messageNodes.size) {
        if (!vm.chatListInitialized && conversation.messageNodes.isNotEmpty()) {
            if (nodeId != null) {
                val index = conversation.messageNodes.indexOfFirst { it.id == nodeId }
                if (index >= 0) {
                    chatListState.scrollToItem(index)
                }
            } else {
                chatListState.requestScrollToItem(conversation.currentMessages.size + 5)
            }
            vm.chatListInitialized = true
        }
    }

    when {
        // IM 模式下聊天页是从 Home 推进来的二级页面，不带抽屉；宽屏时它在首页右侧，不需要返回按钮
        imMode -> {
            ChatPageContent(
                onStartVoiceMode = startVoiceMode,
                inputState = inputState,
                loadingJob = loadingJob,
                processingStatus = processingStatus,
                replyMessageId = replyMessageId,
                setting = setting,
                conversation = conversation,
                drawerState = drawerState,
                navController = navController,
                vm = vm,
                chatListState = chatListState,
                assistant = assistant,
                currentChatModel = currentChatModel,
                bigScreen = isHomeTwoPane(),
                imMode = true,
                errors = errors,
                onDismissError = { vm.dismissError(it) },
                onClearAllErrors = { vm.clearAllErrors() },
            )
        }

        isBigScreen -> {
            PermanentNavigationDrawer(
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    replyMessageId = replyMessageId,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = true,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
        }

        else -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    ChatDrawerContent(
                        navController = navController,
                        current = conversation,
                        vm = vm,
                        settings = setting
                    )
                }
            ) {
                ChatPageContent(
                    onStartVoiceMode = startVoiceMode,
                    inputState = inputState,
                    loadingJob = loadingJob,
                    processingStatus = processingStatus,
                    replyMessageId = replyMessageId,
                    setting = setting,
                    conversation = conversation,
                    drawerState = drawerState,
                    navController = navController,
                    vm = vm,
                    chatListState = chatListState,
                    assistant = assistant,
                    currentChatModel = currentChatModel,
                    bigScreen = false,
                    errors = errors,
                    onDismissError = { vm.dismissError(it) },
                    onClearAllErrors = { vm.clearAllErrors() },
                )
            }
            BackHandler(drawerState.isOpen) {
                scope.launch { drawerState.close() }
            }
        }
    }
}

@Composable
private fun ChatPageContent(
    onStartVoiceMode: () -> Unit,
    inputState: ChatInputState,
    loadingJob: Job?,
    processingStatus: String? = null,
    replyMessageId: Uuid?,
    setting: Settings,
    bigScreen: Boolean,
    imMode: Boolean = false,
    conversation: Conversation,
    drawerState: DrawerState,
    navController: Navigator,
    vm: ChatVM,
    chatListState: LazyListState,
    assistant: Assistant,
    currentChatModel: Model?,
    errors: List<ChatError>,
    onDismissError: (Uuid) -> Unit,
    onClearAllErrors: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val workspaceRepository: WorkspaceRepository = koinInject()
    val sessionActivity by vm.sessionActivity.collectAsStateWithLifecycle()

    var previewMode by rememberSaveable { mutableStateOf(false) }
    val selectionState = rememberChatSelectionState()
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var pendingMessageDeletion by remember(conversation.id) { mutableStateOf(emptyList<MessageNode>()) }
    var deletingSelectedMessages by remember(conversation.id) { mutableStateOf(false) }
    var showPromptDebugSheet by remember { mutableStateOf(false) }
    var showBranchTree by remember(conversation.id) { mutableStateOf(false) }
    val hazeState = rememberHazeState()
    var showFilesSheet by remember { mutableStateOf(false) }
    val attachmentPickerActions = rememberChatAttachmentPickerActions(
        inputState = inputState,
        setting = setting,
        onAttachmentAdded = { showFilesSheet = false },
    )
    val allowAudioVideoAttachments =
        currentChatModel?.findProvider(setting.providers) is ProviderSetting.Google

    val context = LocalContext.current
    val extensionRepository = remember(context) { ExtensionRepository.forContext(context) }
    val installedExtensions by extensionRepository.extensionsFlow.collectAsStateWithLifecycle()
    LaunchedEffect(extensionRepository) {
        try {
            extensionRepository.listInstalled()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Command execution reports repository failures when the user submits a command.
        }
    }
    val enabledExtensionIds by rememberUpdatedState(assistant.enabledExtensionIds)
    val latestChatModel by rememberUpdatedState(currentChatModel)
    val completionProviders = remember(
        assistant.workspaceId, conversation.workspaceCwd, workspaceRepository,
        extensionRepository, assistant.enabledExtensionIds, installedExtensions,
    ) {
        buildList {
            assistant.workspaceId?.let { workspaceId ->
                add(
                    WorkspaceCompletionProvider(
                        workspaceId = workspaceId.toString(),
                        repository = workspaceRepository,
                        currentCwd = conversation.workspaceCwd,
                    )
                )
            }
            if (enabledExtensionIds.isNotEmpty()) {
                add(ExtensionCommandCompletionProvider(extensionRepository) { enabledExtensionIds })
            }
        }
    }
    var commandResult by remember(conversation.id) { mutableStateOf<ExtensionCommandOutcome?>(null) }
    var commandJob by remember(conversation.id) { mutableStateOf<Job?>(null) }

    // 列表滚到标题栏下面时才显示胶囊背景，空页面或在顶部时按钮直接浮在背景上
    // 概览页有自己的列表，切过去后跟着它判断
    val previewListState = rememberLazyListState()
    val chatScrollAnchor = remember(setting.displaySetting.chatScrollMode) {
        ChatScrollAnchorState(followReply = setting.displaySetting.chatScrollMode == ChatScrollMode.FOLLOW_REPLY)
    }
    var pendingCardSend by remember(conversation.id, setting.displaySetting.enableHtmlCardInteraction) {
        mutableStateOf<PendingCardSend?>(null)
    }
    fun composeCardText(text: String, replace: Boolean): String? {
        val current = inputState.textContent.text
        val appendedLength = if (replace || current.isBlank()) {
            0
        } else {
            current.length + if (current.endsWith('\n')) 0 else 1
        }
        val error = when {
            inputState.isEditing() -> context.getString(R.string.ex_core_finish_editing)
            appendedLength > 16_000 - text.length -> context.getString(R.string.ex_core_input_limit)
            else -> null
        }
        if (error != null) {
            toaster.show(error, type = ToastType.Error)
            return error
        }
        if (replace) inputState.setMessageText(text) else inputState.appendText(text)
        toaster.show(context.getString(R.string.ex_core_inserted_into_input))
        return null
    }
    val cardHostActions = remember(
        conversation.id, setting.displaySetting.enableHtmlCardInteraction, vm, inputState, toaster,
        extensionRepository, assistant.id,
    ) {
        CardHostActions(
            conversationId = conversation.id.toString(),
            isGenerating = { vm.conversationJob.value != null },
            onCompose = { text, replace ->
                composeCardText(text, replace)?.let { throw IllegalArgumentException(it) }
            },
            onRequestSend = { text, cardTitle ->
                if (vm.conversationJob.value != null) {
                    toaster.show(context.getString(R.string.ex_core_reply_in_progress), type = ToastType.Error)
                    throw IllegalArgumentException(context.getString(R.string.ex_core_reply_in_progress))
                } else {
                    require(pendingCardSend == null) { context.getString(R.string.ex_core_pending_card_message) }
                    pendingCardSend = PendingCardSend(text, cardTitle)
                }
            },
            onToast = { toaster.show(it) },
            onCallExtension = { extensionId, action, payload ->
                require(extensionId in enabledExtensionIds) { "Extension is not enabled for this chat" }
                val extension = requireNotNull(
                    extensionRepository.selected(setOf(extensionId), ExtensionCapability.CARD_ACTIONS).singleOrNull()
                ) { "Extension actions are unavailable" }
                require(extensionId in enabledExtensionIds) { "Extension is not enabled for this chat" }
                val result = extensionRepository.runtime.runCardAction(
                    ext = extension,
                    action = action,
                    payload = payload,
                    conversationId = conversation.id.toString(),
                    assistantId = assistant.id.toString(),
                )
                require(result.ok) { result.error ?: "Extension action failed" }
                result.output?.let { output ->
                    try {
                        Json.parseToJsonElement(output)
                    } catch (_: IllegalArgumentException) {
                        JsonPrimitive(output)
                    }
                } ?: JsonNull
            },
            getRecentMessages = { limit ->
                recentCardChatMessages(vm.conversation.value.messageNodes, limit)
            },
        )
    }
    val listScrolledUnderTopBar by remember(chatListState, previewListState) {
        derivedStateOf {
            if (previewMode) previewListState.canScrollBackward else chatListState.canScrollBackward
        }
    }

    ExtensionCommandResultDialog(
        outcome = commandResult,
        onFillInput = inputState::setMessageText,
        onDismiss = { commandResult = null },
    )
    TTSAutoPlay(vm = vm, setting = setting, conversation = conversation)

    BackHandler(previewMode) {
        previewMode = false
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        modifier = Modifier.fillMaxSize()
    ) {
        AssistantBackground(setting = setting, modifier = Modifier.hazeSource(hazeState))
        Scaffold(
            topBar = {
                TopBar(
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    conversation = conversation,
                    bigScreen = bigScreen,
                    drawerState = drawerState,
                    onBack = if (imMode && !bigScreen) navController::popBackStack else null,
                    hazeState = hazeState,
                    showCapsuleBackground = listScrolledUnderTopBar,
                    onNewChat = {
                        navigateToChatPage(navController)
                    },
                    onShowOverview = {
                        selectionState.selecting = false
                        previewMode = true
                    },
                    onSelectMessages = {
                        previewMode = false
                        selectionState.start(emptyList())
                    },
                    onExport = {
                        // 跟消息上的分享一样进入多选，默认全选，用户可以再挑
                        previewMode = false
                        selectionState.start(conversation.messageNodes.map { it.id })
                    },
                    onShowPromptDebug = if (setting.enhancementSetting.enablePromptCacheDiagnostics) {
                        { showPromptDebugSheet = true }
                    } else null,
                    onShowBranchTree = { showBranchTree = true },
                    onDelete = {
                        showDeleteConfirm = true
                    },
                    onUpdateTitle = {
                        vm.updateTitle(it)
                    }
                )
            },
            bottomBar = {
                val messageQueue by vm.messageQueue.collectAsStateWithLifecycle()
                val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
                val backgroundTasks by vm.backgroundTasks.collectAsStateWithLifecycle()
                var showBackgroundTasks by remember { mutableStateOf(false) }
                if (showBackgroundTasks) {
                    BackgroundTasksSheet(
                        tasks = backgroundTasks,
                        onStop = vm::stopBackgroundTask,
                        onDismiss = { showBackgroundTasks = false },
                    )
                }
                fun submitInput(answer: Boolean) {
                    if (commandJob?.isActive == true) return
                    val parts = inputState.getContents()
                    if (parts.isEmpty()) return
                    val editingMessage = inputState.editingMessage.takeIf { inputState.isEditing() }
                    fun clearSubmittedInput() {
                        if (inputState.editingMessage == editingMessage && inputState.getContents() == parts) {
                            inputState.clearInput()
                        }
                    }
                    fun sendMessage() {
                        if (answer && latestChatModel == null) {
                            toaster.show(context.getString(R.string.ex_core_select_model), type = ToastType.Error)
                            return
                        }
                        if (editingMessage != null) {
                            vm.handleMessageEdit(parts = parts, messageId = editingMessage)
                        } else {
                            chatScrollAnchor.anchorNextUserMessage(vm.conversation.value.messageNodes)
                            vm.handleMessageSend(parts, answer = answer)
                        }
                        clearSubmittedInput()
                    }
                    if (editingMessage != null) {
                        sendMessage()
                        return
                    }
                    val text = inputState.textContent.text.toString()
                    val target = ExtensionCommandRunner.parseSlashInput(text)?.first
                    val textOnly = parts.singleOrNull() is UIMessagePart.Text
                    val qualified = target != null && ':' in target
                    if (qualified && !textOnly) {
                        commandResult = ExtensionCommandOutcome.Unavailable("/$target", context.getString(R.string.ex_core_command_text_only))
                    } else if (target != null && (qualified || answer && textOnly)) {
                        commandJob = scope.launch {
                            val outcome = ExtensionCommandRunner.tryExecute(
                                repo = extensionRepository,
                                enabledIds = enabledExtensionIds,
                                rawText = text,
                                conversationId = conversation.id.toString(),
                                assistantId = assistant.id.toString(),
                            )
                            if (vm.conversation.value.id != conversation.id) return@launch
                            when (outcome) {
                                ExtensionCommandOutcome.NotMatched -> sendMessage()
                                else -> {
                                    if (outcome is ExtensionCommandOutcome.Executed && !outcome.isError) clearSubmittedInput()
                                    commandResult = outcome
                                }
                            }
                        }
                    } else {
                        sendMessage()
                    }
                }
                ChatInput(
                    onStartVoiceMode = onStartVoiceMode,
                    voiceState = voiceState,
                    onStopVoiceMode = vm.voiceSession::stop,
                    state = inputState,
                    messageQueue = messageQueue,
                    onRemoveQueuedMessage = vm::removeQueuedMessage,
                    onBeginEditQueuedMessage = vm::beginEditQueuedMessage,
                    onFinishEditQueuedMessage = vm::finishEditQueuedMessage,
                    onResumeMessageQueue = vm::resumeMessageQueue,
                    runningBackgroundTasks = backgroundTasks.count { it.status == BackgroundShellStatus.RUNNING },
                    onShowBackgroundTasks = { showBackgroundTasks = true },
                    loading = loadingJob != null,
                    settings = setting,
                    assistant = assistant,
                    chatModel = currentChatModel,
                    hazeState = hazeState,
                    completionProviders = completionProviders,
                    onCancelClick = {
                        vm.stopGeneration()
                    },
                    onSendClick = { submitInput(answer = true) },
                    onLongSendClick = { submitInput(answer = false) },
                    onUpdateChatModel = vm::setChatModel,
                    onUpdateAssistant = vm::updateAssistant,
                    onMoreClick = {
                        showFilesSheet = true
                    },
                )
            },
            containerColor = Color.Transparent,
        ) { innerPadding ->
            CompositionLocalProvider(LocalCardHostActions provides cardHostActions) {
                ChatList(
                    innerPadding = innerPadding,
                    conversation = conversation,
                    state = chatListState,
                    previewListState = previewListState,
                    selectionState = selectionState,
                    scrollAnchor = chatScrollAnchor,
                    loading = loadingJob != null,
                    compressing = sessionActivity == SessionActivity.Compressing,
                    processingStatus = processingStatus,
                    replyMessageId = replyMessageId,
                    previewMode = previewMode,
                    onPreviewModeChange = { previewMode = it },
                    settings = setting,
                    hazeState = hazeState,
                    errors = errors,
                    onDismissError = onDismissError,
                    onClearAllErrors = onClearAllErrors,
                    onRegenerate = {
                        chatScrollAnchor.anchorTurnOf(conversation.messageNodes, it.id)
                        vm.regenerateAtMessage(it)
                    },
                    onEdit = {
                        inputState.editingMessage = it.id
                        inputState.setContents(it.parts)
                    },
                    onQuoteText = if (inputState.isEditing()) null else { text ->
                        inputState.quotedText = text.normalizedQuote()
                    },
                    onForkMessage = {
                        scope.launch {
                            val fork = vm.forkMessage(message = it)
                            navigateToChatPage(navController, chatId = fork.id)
                        }
                    },
                    onDelete = {
                        if (loadingJob != null) {
                            vm.showDeleteBlockedWhileGeneratingError()
                        } else {
                            vm.deleteMessage(it)
                        }
                    },
                    onDeleteSelected = {
                        pendingMessageDeletion = conversation.messageNodes.filter { it.id in selectionState.selectedItems }
                    },
                    onUpdateMessage = { newNode ->
                        vm.selectMessageNode(newNode.id, newNode.selectIndex)
                    },
                    onClickSuggestion = { suggestion ->
                        inputState.exitEditing()
                        inputState.setMessageText(suggestion)
                    },
                    onTranslate = { message, locale ->
                        vm.translateMessage(message, locale)
                    },
                    onClearTranslation = { message ->
                        vm.clearTranslationField(message.id)
                    },
                    onJumpToMessage = { index ->
                        previewMode = false
                        scope.launch {
                            chatListState.requestScrollToItem(index)
                        }
                    },
                    onToolApproval = { toolCallId, approved, reason ->
                        vm.handleToolApproval(toolCallId, approved, reason)
                    },
                    onToolAnswer = { toolCallId, answer ->
                        vm.handleToolAnswer(toolCallId, answer)
                    },
                    onToggleFavorite = { node ->
                        vm.toggleMessageFavorite(node)
                    },
                    onConversationSystemPromptChange = { newPrompt ->
                        vm.updateConversationSystemPrompt(newPrompt)
                    },
                )
            }
        }

        val sendToConfirm = pendingCardSend
        CardSendConfirmDialog(
            pending = sendToConfirm,
            onConfirmSend = { text ->
                if (pendingCardSend !== sendToConfirm || sendToConfirm == null) return@CardSendConfirmDialog
                pendingCardSend = null
                when {
                    currentChatModel == null -> toaster.show(context.getString(R.string.ex_core_select_model), type = ToastType.Error)
                    loadingJob != null || vm.conversationJob.value != null ->
                        toaster.show(context.getString(R.string.ex_core_reply_in_progress), type = ToastType.Error)
                    else -> {
                        chatScrollAnchor.anchorNextUserMessage(conversation.messageNodes)
                        vm.handleMessageSend(listOf(UIMessagePart.Text(text)))
                    }
                }
            },
            onFillInput = { text ->
                if (pendingCardSend !== sendToConfirm || sendToConfirm == null) return@CardSendConfirmDialog
                if (composeCardText(text, replace = true) == null) pendingCardSend = null
            },
            onDismiss = { if (pendingCardSend === sendToConfirm) pendingCardSend = null },
        )

        RikkaConfirmDialog(
            show = showDeleteConfirm,
            title = stringResource(R.string.confirm_delete),
            confirmText = stringResource(R.string.delete),
            dismissText = stringResource(R.string.cancel),
            onConfirm = {
                showDeleteConfirm = false
                scope.launch {
                    vm.deleteConversation(conversation).join()
                    // IM 模式删完回到会话列表，经典模式开一个新会话
                    if (imMode) navController.popBackStack() else navigateToChatPage(navController)
                }
            },
            onDismiss = { showDeleteConfirm = false },
            text = { Text(stringResource(R.string.chat_page_delete_conversation_confirm)) },
        )

        if (pendingMessageDeletion.isNotEmpty()) {
            DeleteSelectedMessagesDialog(
                count = pendingMessageDeletion.size,
                hasBranches = pendingMessageDeletion.any { it.messages.size > 1 },
                loading = loadingJob != null,
                deleting = deletingSelectedMessages,
                onConfirm = { deleteWholeNode ->
                    deletingSelectedMessages = true
                    val editingId = inputState.editingMessage
                    val deletesEditingMessage = editingId != null && pendingMessageDeletion.any { node ->
                        if (deleteWholeNode) {
                            node.messages.any { it.id == editingId }
                        } else {
                            node.currentMessage.id == editingId
                        }
                    }
                    val messageIds = pendingMessageDeletion.mapTo(HashSet()) { it.currentMessage.id }
                    vm.deleteMessages(messageIds, deleteWholeNode) { deleted ->
                        deletingSelectedMessages = false
                        pendingMessageDeletion = emptyList()
                        if (deleted) {
                            if (deletesEditingMessage) inputState.exitEditing()
                            selectionState.cancel()
                        }
                    }
                },
                onDismiss = { pendingMessageDeletion = emptyList() },
            )
        }

        if (showFilesSheet) {
            ChatFilesPickerSheet(
                inputState = inputState,
                setting = setting,
                conversation = conversation,
                assistant = assistant,
                chatModel = currentChatModel,
                vm = vm,
                attachmentPickerActions = attachmentPickerActions,
                onStartVoiceMode = onStartVoiceMode,
                onDismiss = { showFilesSheet = false },
            )
        }

        if (showBranchTree) {
            ChatBranchTreeSheet(
                nodes = conversation.messageNodes,
                resolveModelName = { setting.findModelById(it)?.displayName },
                onSelect = vm::selectMessageNode,
                onDismiss = { showBranchTree = false },
            )
        }

        if (showPromptDebugSheet) {
            PromptDebugSheet(
                conversationId = conversation.id.toString(),
                onDismiss = { showPromptDebugSheet = false },
            )
        }
    }
}

@Composable
private fun ChatFilesPickerSheet(
    inputState: ChatInputState,
    setting: Settings,
    conversation: Conversation,
    assistant: Assistant,
    chatModel: Model?,
    vm: ChatVM,
    attachmentPickerActions: ChatAttachmentPickerActions,
    onStartVoiceMode: () -> Unit,
    onDismiss: () -> Unit,
) {
    val voiceState by vm.voiceSession.state.collectAsStateWithLifecycle()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var showCompressDialog by remember { mutableStateOf(false) }

    fun dismissAll() {
        showCompressDialog = false
        onDismiss()
    }

    val filesSheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded)
    )
    ModalBottomSheet(
        sheetState = filesSheetState,
        onDismissRequest = { dismissAll() },
    ) {
        FilesPicker(
            conversation = conversation,
            state = inputState,
            assistant = assistant,
            chatModel = chatModel,
            mcpManager = vm.mcpManager,
            onCompressContext = vm::handleCompressContext,
            onUpdateAssistant = vm::updateAssistant,
            onUpdateWorkspaceCwd = vm::updateWorkspaceCwd,
            onUpdateSearchMode = { mode ->
                vm.updateSearch(
                    enableWebSearch = mode == SearchMode.LOCAL,
                    builtInSearch = mode == SearchMode.BUILT_IN,
                )
            },
            onUpdateSearchService = { index ->
                vm.updateSettings { it.copy(searchServiceSelected = index) }
            },
            showCompressDialog = showCompressDialog,
            onShowCompressDialogChange = { showCompressDialog = it },
            onDismiss = { dismissAll() },
            onTakePic = attachmentPickerActions.onTakePicture,
            onPickImage = attachmentPickerActions.onPickImage,
            onPickVideo = attachmentPickerActions.onPickVideo,
            onPickAudio = attachmentPickerActions.onPickAudio,
            onPickFile = attachmentPickerActions.onPickFile,
            onSketch = attachmentPickerActions.onSketch,
            onStartVoiceMode = if (
                setting.getSelectedASRProvider()?.supportsServerVadVoiceMode == true &&
                voiceState.phase == VoicePhase.Off
            ) {
                {
                    dismissAll()
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                    onStartVoiceMode()
                }
            } else null,
        )
    }
}

@Composable
private fun TopBar(
    settings: Settings,
    assistant: Assistant,
    chatModel: Model?,
    conversation: Conversation,
    drawerState: DrawerState,
    bigScreen: Boolean,
    onBack: (() -> Unit)?,
    hazeState: HazeState,
    showCapsuleBackground: Boolean,
    onNewChat: () -> Unit,
    onShowOverview: () -> Unit,
    onSelectMessages: () -> Unit,
    onExport: () -> Unit,
    onShowPromptDebug: (() -> Unit)? = null,
    onShowBranchTree: () -> Unit,
    onDelete: () -> Unit,
    onUpdateTitle: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val titleState = useEditState<String> {
        onUpdateTitle(it)
    }

    TopAppBar(
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            if (onBack != null) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = settings.displaySetting,
                    showBackground = showCapsuleBackground,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    IconButton(onClick = onBack) {
                        Icon(HugeIcons.ArrowLeft01, stringResource(R.string.back))
                    }
                }
            } else if (!bigScreen) {
                ChatTopBarCapsule(
                    hazeState = hazeState,
                    displaySetting = settings.displaySetting,
                    showBackground = showCapsuleBackground,
                    modifier = Modifier.padding(start = 8.dp, end = 4.dp),
                ) {
                    IconButton(
                        onClick = {
                            scope.launch { drawerState.open() }
                        }
                    ) {
                        Icon(HugeIcons.Menu03, stringResource(R.string.chat_page_open_conversation_list))
                    }
                }
            }
        },
        title = {
            val editTitleWarning = stringResource(R.string.chat_page_edit_title_warning)
            Surface(
                onClick = {
                    if (conversation.messageNodes.isNotEmpty()) {
                        titleState.open(conversation.title)
                    } else {
                        toaster.show(editTitleWarning, type = ToastType.Warning)
                    }
                },
                color = Color.Transparent,
            ) {
                Column {
                    val provider = chatModel?.findProvider(providers = settings.providers, checkOverwrite = false)
                    Text(
                        text = conversation.title.ifBlank { stringResource(R.string.chat_page_new_chat) },
                        maxLines = 1,
                        style = MaterialTheme.typography.bodyMedium,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (chatModel != null && provider != null) {
                        Text(
                            text = "${assistant.name.ifBlank { stringResource(R.string.assistant_page_default_assistant) }} / ${chatModel.displayName} (${provider.name})",
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 1,
                            color = LocalContentColor.current.copy(0.65f),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 8.sp,
                            )
                        )
                    }
                }
            }
        },
        actions = {
            ChatTopBarCapsule(
                hazeState = hazeState,
                displaySetting = settings.displaySetting,
                showBackground = showCapsuleBackground,
                modifier = Modifier.padding(start = 4.dp, end = 8.dp),
            ) {
                IconButton(
                    onClick = {
                        onNewChat()
                    }
                ) {
                    Icon(HugeIcons.MessageAdd01, stringResource(R.string.chat_page_new_conversation))
                }
                ChatPageMenu(
                    enabled = conversation.messageNodes.isNotEmpty(),
                    onShowOverview = onShowOverview,
                    onSelectMessages = onSelectMessages,
                    onExport = onExport,
                    onShowPromptDebug = onShowPromptDebug,
                    branchCount = conversation.messageNodes.count { it.messages.size > 1 },
                    onShowBranchTree = onShowBranchTree,
                    onDelete = onDelete,
                )
            }
        },
    )
    titleState.EditStateContent { title, onUpdate ->
        AlertDialog(
            onDismissRequest = {
                titleState.dismiss()
            },
            title = {
                Text(stringResource(R.string.chat_page_edit_title))
            },
            text = {
                OutlinedTextField(
                    value = title,
                    onValueChange = onUpdate,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        titleState.confirm()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_save))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        titleState.dismiss()
                    }
                ) {
                    Text(stringResource(R.string.chat_page_cancel))
                }
            }
        )
    }
}

// 顶栏右侧的会话菜单；空对话没有内容可概览、导出或删除，菜单项全部置灰
@Composable
private fun ChatPageMenu(
    enabled: Boolean,
    onShowOverview: () -> Unit,
    onSelectMessages: () -> Unit,
    onExport: () -> Unit,
    onShowPromptDebug: (() -> Unit)? = null,
    branchCount: Int,
    onShowBranchTree: () -> Unit,
    onDelete: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }

    @Composable
    fun MenuItem(
        text: String,
        icon: ImageVector,
        index: Int,
        count: Int,
        destructive: Boolean = false,
        itemEnabled: Boolean = enabled,
        onClick: () -> Unit,
    ) {
        DropdownMenuItem(
            text = { Text(text) },
            onClick = {
                expanded = false
                onClick()
            },
            shape = MenuDefaults.itemShape(index = index, count = count).shape,
            leadingIcon = { Icon(icon, contentDescription = null) },
            enabled = itemEnabled,
            colors = if (destructive) {
                val errorColor = MaterialTheme.colorScheme.error
                MenuDefaults.itemColors(textColor = errorColor, leadingIconColor = errorColor)
            } else {
                MenuDefaults.itemColors()
            },
        )
    }

    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(HugeIcons.MoreVertical, stringResource(R.string.more_options))
        }
        DropdownMenuPopup(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            val primaryCount = if (onShowPromptDebug != null) 5 else 4
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.chat_page_conversation_map),
                    icon = HugeIcons.LeftToRightListBullet,
                    index = 0,
                    count = primaryCount,
                    onClick = onShowOverview,
                )
                MenuItem(
                    text = stringResource(R.string.chat_page_select_messages),
                    icon = HugeIcons.CheckList,
                    index = 1,
                    count = primaryCount,
                    onClick = onSelectMessages,
                )
                MenuItem(
                    text = stringResource(R.string.export_title),
                    icon = HugeIcons.Share04,
                    index = 2,
                    count = primaryCount,
                    onClick = onExport,
                )
                if (onShowPromptDebug != null) {
                    MenuItem(
                        text = stringResource(R.string.ex_core_cache_diagnostics),
                        icon = HugeIcons.DashboardSpeed02,
                        index = 3,
                        count = primaryCount,
                        itemEnabled = true,
                        onClick = onShowPromptDebug,
                    )
                }
                MenuItem(
                    text = if (branchCount > 0) {
                        stringResource(R.string.chat_page_branch_tree_count, branchCount)
                    } else {
                        stringResource(R.string.chat_page_branch_tree_title)
                    },
                    icon = HugeIcons.GitFork,
                    index = primaryCount - 1,
                    count = primaryCount,
                    itemEnabled = true,
                    onClick = onShowBranchTree,
                )
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                MenuItem(
                    text = stringResource(R.string.delete),
                    icon = HugeIcons.Delete01,
                    index = 0,
                    count = 1,
                    destructive = true,
                    onClick = onDelete,
                )
            }
        }
    }
}
