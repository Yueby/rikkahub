package me.rerere.rikkahub.web.routes

import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.sse.heartbeat
import io.ktor.server.sse.sse
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import me.rerere.ai.provider.ModelType
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.findModelById
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.data.repository.FolderRepository
import me.rerere.rikkahub.service.ChatService
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.rikkahub.web.BadRequestException
import me.rerere.rikkahub.web.NotFoundException
import me.rerere.rikkahub.web.dto.ConversationDto
import me.rerere.rikkahub.web.dto.ConversationNodeUpdateEvent
import me.rerere.rikkahub.web.dto.ConversationPartDeltaEvent
import me.rerere.rikkahub.web.dto.ConversationSnapshotEvent
import me.rerere.rikkahub.web.dto.EditMessageRequest
import me.rerere.rikkahub.web.dto.ErrorEvent
import me.rerere.rikkahub.web.dto.ForkConversationRequest
import me.rerere.rikkahub.web.dto.ForkConversationResponse
import me.rerere.rikkahub.web.dto.MessageNodeDto
import me.rerere.rikkahub.web.dto.MessageSearchResultDto
import me.rerere.rikkahub.web.dto.MoveConversationRequest
import me.rerere.rikkahub.web.dto.MoveConversationToFolderRequest
import me.rerere.rikkahub.web.dto.PagedResult
import me.rerere.rikkahub.web.dto.RegenerateRequest
import me.rerere.rikkahub.web.dto.SelectMessageNodeRequest
import me.rerere.rikkahub.web.dto.SendMessageRequest
import me.rerere.rikkahub.web.dto.ToolApprovalRequest
import me.rerere.rikkahub.web.dto.UpdateConversationConfigRequest
import me.rerere.rikkahub.web.dto.UpdateConversationInjectionsRequest
import me.rerere.rikkahub.web.dto.UpdateConversationTitleRequest
import me.rerere.rikkahub.web.dto.toDto
import me.rerere.rikkahub.web.dto.toListDto
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

fun Route.conversationRoutes(
    chatService: ChatService,
    conversationRepo: ConversationRepository,
    folderRepo: FolderRepository,
    settingsStore: SettingsStore
) {
    route("/conversations") {
        // GET /api/conversations - List conversations of current assistant
        get {
            val settings = settingsStore.awaitLoaded()
            val generationJobs = chatService.getConversationJobs().first()
            val conversations = conversationRepo
                .getConversationsOfAssistant(settings.assistantId)
                .first()
                .map { conversation ->
                    conversation.toListDto(isGenerating = generationJobs[conversation.id] != null)
                }
            call.respond(conversations)
        }

        // GET /api/conversations/paged?offset=0&limit=20&query=foo&folderId=none|<uuid>
        // folderId: absent = all conversations, "none" = unfiled only, <uuid> = that folder
        get("/paged") {
            val settings = settingsStore.awaitLoaded()
            val offset = call.request.queryParameters["offset"]?.toIntOrNull() ?: 0
            val limit = call.request.queryParameters["limit"]?.toIntOrNull() ?: 20
            val query = call.request.queryParameters["query"]?.trim().orEmpty()
            val folderParam = call.request.queryParameters["folderId"]?.trim()

            if (offset < 0) {
                throw BadRequestException("offset must be >= 0")
            }
            if (limit !in 1..100) {
                throw BadRequestException("limit must be in 1..100")
            }

            val page = when {
                // Search ignores folder filter (searches across all conversations of the assistant)
                query.isNotBlank() -> conversationRepo.searchConversationsOfAssistantPage(
                    assistantId = settings.assistantId,
                    titleKeyword = query,
                    offset = offset,
                    limit = limit
                )

                folderParam == null -> conversationRepo.getConversationsOfAssistantPage(
                    assistantId = settings.assistantId,
                    offset = offset,
                    limit = limit
                )

                folderParam.isEmpty() || folderParam == "none" ->
                    conversationRepo.getUnfiledConversationsOfAssistantPage(
                        assistantId = settings.assistantId,
                        offset = offset,
                        limit = limit
                    )

                else -> conversationRepo.getConversationsOfFolderPage(
                    folderId = folderParam.toUuid("folderId"),
                    offset = offset,
                    limit = limit
                )
            }
            val generationJobs = chatService.getConversationJobs().first()

            call.respond(
                PagedResult(
                    items = page.items.map { conversation ->
                        conversation.toListDto(isGenerating = generationJobs[conversation.id] != null)
                    },
                    nextOffset = page.nextOffset
                )
            )
        }

        // GET /api/conversations/search?query=foo - Full-text search messages
        get("/search") {
            val query = call.request.queryParameters["query"]?.trim().orEmpty()
            if (query.isBlank()) {
                call.respond(emptyList<MessageSearchResultDto>())
                return@get
            }
            val results = conversationRepo.searchMessages(query)
            call.respond(results.map { result ->
                MessageSearchResultDto(
                    nodeId = result.nodeId,
                    messageId = result.messageId,
                    conversationId = result.conversationId,
                    title = result.title,
                    updateAt = result.updateAt.toEpochMilli(),
                    snippet = result.snippet,
                )
            })
        }

        // GET /api/conversations/{id} - Get single conversation
        get("/{id}") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val conversation = chatService.getConversation(uuid)
                ?: throw NotFoundException("Conversation not found")

            val isGenerating = chatService.getGenerationJobStateFlow(uuid).first() != null
            call.respond(conversation.toDto(isGenerating))
        }

        // DELETE /api/conversations/{id} - Delete conversation
        delete("/{id}") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            conversationRepo.requireConversation(uuid)

            chatService.deleteConversation(uuid)
            call.respond(HttpStatusCode.NoContent)
        }

        // POST /api/conversations/{id}/pin - Toggle pinned status
        post("/{id}/pin") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            chatService.toggleConversationPinned(uuid)
            call.respond(HttpStatusCode.OK, mapOf("status" to "updated"))
        }

        // POST /api/conversations/{id}/regenerate-title - Regenerate conversation title
        post("/{id}/regenerate-title") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            conversationRepo.requireConversation(uuid)

            chatService.generateTitle(uuid, force = true)
            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // POST /api/conversations/{id}/title - Update conversation title
        post("/{id}/title") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<UpdateConversationTitleRequest>()
            val title = request.title.trim()

            if (title.isEmpty()) {
                throw BadRequestException("Title must not be blank")
            }

            conversationRepo.requireConversation(uuid)

            chatService.updateTitle(uuid, title)
            call.respond(HttpStatusCode.OK, mapOf("status" to "updated"))
        }

        // POST /api/conversations/{id}/injections - Update conversation-scoped prompt injections
        post("/{id}/injections") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<UpdateConversationInjectionsRequest>()
            conversationRepo.requireConversation(uuid)

            val (modeInjectionIds, lorebookIds) = validateConversationInjectionIds(
                settings = settingsStore.awaitLoaded(),
                modeInjectionIds = request.modeInjectionIds,
                lorebookIds = request.lorebookIds,
            )
            // 已开始的会话自己持有注入绑定
            chatService.updateChatAssistant(uuid) {
                it.copy(modeInjectionIds = modeInjectionIds, lorebookIds = lorebookIds)
            }

            val isGenerating = chatService.getGenerationJobStateFlow(uuid).first() != null
            call.respond(HttpStatusCode.OK, chatService.getConversationFlow(uuid).first().toDto(isGenerating))
        }

        // POST /api/conversations/{id}/config - Update the chat configuration held by the conversation
        post("/{id}/config") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<UpdateConversationConfigRequest>()
            conversationRepo.requireConversation(uuid)

            val settings = settingsStore.awaitLoaded()
            val chatModelId = request.chatModelId?.toUuid("chatModelId")?.also { modelId ->
                val model = settings.findModelById(modelId)
                    ?: throw NotFoundException("Model not found")
                if (model.type != ModelType.CHAT) {
                    throw BadRequestException("chatModelId must be a chat model")
                }
            }
            val mcpServers = request.mcpServerIds?.map { it.toUuid("mcpServerIds") }?.toSet()?.also { ids ->
                if (!settings.mcpServers.map { it.id }.containsAll(ids)) {
                    throw BadRequestException("mcpServerIds contains unknown server id")
                }
            }

            if (chatModelId != null || request.reasoningLevel != null || mcpServers != null) {
                chatService.updateChatAssistant(uuid) { assistant ->
                    assistant.copy(
                        chatModelId = chatModelId ?: assistant.chatModelId,
                        reasoningLevel = request.reasoningLevel ?: assistant.reasoningLevel,
                        mcpServers = mcpServers ?: assistant.mcpServers,
                    )
                }
            }
            if (request.enableWebSearch != null || request.builtInSearch != null) {
                chatService.updateChatSearch(uuid, request.enableWebSearch, request.builtInSearch)
            }

            val isGenerating = chatService.getGenerationJobStateFlow(uuid).first() != null
            call.respond(HttpStatusCode.OK, chatService.getConversationFlow(uuid).first().toDto(isGenerating))
        }

        // POST /api/conversations/{id}/move - Move conversation to another assistant
        post("/{id}/move") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<MoveConversationRequest>()
            val targetAssistantId = request.assistantId.toUuid("assistant id")

            val settings = settingsStore.awaitLoaded()
            if (settings.assistants.none { it.id == targetAssistantId }) {
                throw BadRequestException("Assistant not found")
            }

            chatService.moveConversationToAssistant(uuid, targetAssistantId)
            call.respond(HttpStatusCode.OK, mapOf("status" to "updated"))
        }

        // POST /api/conversations/{id}/folder - Move conversation to a folder (null = unfiled)
        post("/{id}/folder") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<MoveConversationToFolderRequest>()

            val conversation = conversationRepo.getConversationById(uuid)
                ?: throw NotFoundException("Conversation not found")

            val targetFolderId = request.folderId?.takeIf { it.isNotBlank() }?.toUuid("folder id")
            if (targetFolderId != null) {
                val folder = folderRepo.getFolderById(targetFolderId)
                    ?: throw NotFoundException("Folder not found")
                if (folder.assistantId != conversation.assistantId) {
                    throw BadRequestException("Folder belongs to another assistant")
                }
            }

            chatService.moveConversationToFolder(uuid, targetFolderId)
            call.respond(HttpStatusCode.OK, mapOf("status" to "updated"))
        }

        // POST /api/conversations/{id}/messages - Send a message
        post("/{id}/messages") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<SendMessageRequest>()
            val folderId = request.folderId?.takeIf { it.isNotBlank() }?.toUuid("folder id")

            chatService.initializeConversation(uuid)
            if (folderId != null) chatService.updateDraftConversationFolder(uuid, folderId)
            chatService.sendMessage(uuid, request.parts, answer = true)

            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // POST /api/conversations/{id}/messages/{messageId}/edit - Edit a message as a new branch version
        post("/{id}/messages/{messageId}/edit") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val messageId = call.parameters["messageId"].toUuid("message id")
            val request = call.receive<EditMessageRequest>()

            chatService.initializeConversation(uuid)
            chatService.editMessage(uuid, messageId, request.parts)

            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // POST /api/conversations/{id}/fork - Create a forked conversation up to message
        post("/{id}/fork") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<ForkConversationRequest>()
            val messageId = request.messageId.toUuid("message id")

            chatService.initializeConversation(uuid)
            val fork = chatService.forkConversationAtMessage(uuid, messageId)

            call.respond(HttpStatusCode.Created, ForkConversationResponse(conversationId = fork.id.toString()))
        }

        // DELETE /api/conversations/{id}/messages/{messageId} - Delete a message
        delete("/{id}/messages/{messageId}") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val messageId = call.parameters["messageId"].toUuid("message id")

            chatService.initializeConversation(uuid)
            chatService.deleteMessage(uuid, messageId)

            call.respond(HttpStatusCode.OK, mapOf("status" to "deleted"))
        }

        // POST /api/conversations/{id}/nodes/{nodeId}/select - Switch branch selection for a message node
        post("/{id}/nodes/{nodeId}/select") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val nodeId = call.parameters["nodeId"].toUuid("node id")
            val request = call.receive<SelectMessageNodeRequest>()

            chatService.initializeConversation(uuid)
            chatService.selectMessageNode(uuid, nodeId, request.selectIndex)

            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // POST /api/conversations/{id}/regenerate - Regenerate message
        post("/{id}/regenerate") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<RegenerateRequest>()
            val messageId = request.messageId.toUuid("message id")

            val conversation = chatService.getConversation(uuid)
                ?: throw NotFoundException("Conversation not found")
            if (conversation.getMessageNodeByMessageId(messageId) == null) {
                throw NotFoundException("Message not found")
            }

            chatService.regenerateAtMessage(uuid, messageId)
            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // POST /api/conversations/{id}/stop - Stop generation
        post("/{id}/stop") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            chatService.stopGeneration(uuid)
            call.respond(HttpStatusCode.OK, mapOf("status" to "stopped"))
        }

        // POST /api/conversations/{id}/tool-approval - Handle tool approval
        post("/{id}/tool-approval") {
            val uuid = call.parameters["id"].toUuid("conversation id")
            val request = call.receive<ToolApprovalRequest>()
            chatService.handleToolApproval(uuid, request.toolCallId, request.approved, request.reason, request.answer)
            call.respond(HttpStatusCode.Accepted, mapOf("status" to "accepted"))
        }

        // SSE /api/conversations/{id}/stream - Stream conversation updates
        sse("/{id}/stream") {
            val id = call.parameters["id"] ?: return@sse
            val uuid = runCatching { Uuid.parse(id) }.getOrNull() ?: return@sse

            chatService.addConversationReference(uuid)
            try {
                chatService.initializeConversation(uuid)
                heartbeat {
                    period = 1.seconds
                }

                val knownErrorIds = chatService.errors.value.map { it.id }.toMutableSet()

                val errorEvents = chatService.errors.map { errors ->
                    errors
                        .asSequence()
                        .filter { it.conversationId == uuid && knownErrorIds.add(it.id) }
                        .map { chatError ->
                            chatError.error.message?.takeIf { it.isNotBlank() }
                                ?: chatError.error.toString()
                        }
                        .toList()
                }

                encodeConversationStreamEvents(
                    conversationFlow = chatService.getConversationFlow(uuid),
                    isGeneratingFlow = chatService.getGenerationJobStateFlow(uuid).map { it != null },
                    errorsFlow = errorEvents,
                ).collect { sseEvent ->
                    send(data = sseEvent.data, event = sseEvent.event)
                }
            } finally {
                chatService.removeConversationReference(uuid)
            }
        }
    }
}

private const val STREAM_PART_DELTA_SAMPLE_WINDOW_MS = 50L

internal data class EncodedSseEvent(
    val event: String,
    val data: String,
)

private data class ConversationStreamState(
    val conversation: Conversation,
    val isGenerating: Boolean,
)

internal fun encodeConversationStreamEvents(
    conversationFlow: Flow<Conversation>,
    isGeneratingFlow: Flow<Boolean>,
    errorsFlow: Flow<List<String>>,
    sampleWindowMs: Long = STREAM_PART_DELTA_SAMPLE_WINDOW_MS,
    nowMs: () -> Long = System::currentTimeMillis,
    conversationToDto: (Conversation, Boolean) -> ConversationDto = { conv, generating -> conv.toDto(generating) },
    nodeToDto: (MessageNode) -> MessageNodeDto = { it.toDto() },
): Flow<EncodedSseEvent> = channelFlow {
    val stateChannel = Channel<ConversationStreamState>(Channel.CONFLATED)
    val errorChannel = Channel<List<String>>(Channel.UNLIMITED)

    launch {
        try {
            combine(
                conversationFlow,
                isGeneratingFlow.distinctUntilChanged(),
                ::ConversationStreamState,
            ).collect { state ->
                stateChannel.send(state)
            }
        } finally {
            stateChannel.close()
        }
    }

    launch {
        try {
            errorsFlow.collect { messages ->
                if (messages.isNotEmpty()) {
                    errorChannel.send(messages)
                }
            }
        } finally {
            errorChannel.close()
        }
    }

    var sequence = 0L
    var lastEmitted: ConversationStreamState? = null
    var lastEmitTimeMs = Long.MIN_VALUE
    var pendingState: ConversationStreamState? = null
    var stateClosed = false
    var errorClosed = false

    suspend fun emitState(
        state: ConversationStreamState,
        precomputedDiff: ConversationDiff? = null,
    ) {
        val previous = lastEmitted
        val diff = precomputedDiff ?: previous?.conversation?.diffTo(state.conversation) ?: ConversationDiff.Snapshot
        sequence += 1
        val event = when (diff) {
            is ConversationDiff.PartDelta -> EncodedSseEvent(
                event = "part_delta",
                data = JsonInstant.encodeToString(
                    ConversationPartDeltaEvent(
                        seq = sequence,
                        conversationId = state.conversation.id.toString(),
                        nodeId = diff.nodeId,
                        nodeIndex = diff.nodeIndex,
                        messageId = diff.messageId,
                        partIndex = diff.partIndex,
                        partType = diff.partType,
                        delta = diff.delta,
                        updateAt = state.conversation.updateAt.toEpochMilli(),
                        isGenerating = state.isGenerating,
                        serverTime = nowMs(),
                    )
                ),
            )

            is ConversationDiff.NodeUpdate -> EncodedSseEvent(
                event = "node_update",
                data = JsonInstant.encodeToString(
                    ConversationNodeUpdateEvent(
                        seq = sequence,
                        conversationId = state.conversation.id.toString(),
                        nodeId = diff.node.id.toString(),
                        nodeIndex = diff.nodeIndex,
                        node = nodeToDto(diff.node),
                        updateAt = state.conversation.updateAt.toEpochMilli(),
                        isGenerating = state.isGenerating,
                        serverTime = nowMs(),
                    )
                ),
            )

            ConversationDiff.Snapshot -> EncodedSseEvent(
                event = "snapshot",
                data = JsonInstant.encodeToString(
                    ConversationSnapshotEvent(
                        seq = sequence,
                        conversation = conversationToDto(state.conversation, state.isGenerating),
                        serverTime = nowMs(),
                    )
                ),
            )
        }
        send(event)
        lastEmitted = state
        lastEmitTimeMs = nowMs()
        pendingState = null
    }

    suspend fun flushPending() {
        val pending = pendingState ?: return
        emitState(pending)
    }

    suspend fun handleState(state: ConversationStreamState) {
        val previous = lastEmitted
        if (previous == null) {
            emitState(state, ConversationDiff.Snapshot)
            return
        }
        if (previous.conversation === state.conversation && previous.isGenerating == state.isGenerating) {
            pendingState = null
            return
        }

        val diff = previous.conversation.diffTo(state.conversation)
        val isActivePartDelta =
            diff is ConversationDiff.PartDelta && state.isGenerating && previous.isGenerating
        if (!isActivePartDelta || sampleWindowMs <= 0L) {
            emitState(state, diff)
            return
        }

        val elapsed = nowMs() - lastEmitTimeMs
        if (elapsed >= sampleWindowMs) {
            emitState(state, diff)
        } else {
            pendingState = state
        }
    }

    while (!stateClosed || !errorClosed || pendingState != null) {
        if (stateClosed && pendingState != null) {
            flushPending()
            continue
        }

        select<Unit> {
            if (!errorClosed) {
                errorChannel.onReceiveCatching { result ->
                    val messages = result.getOrNull()
                    if (messages == null) {
                        errorClosed = true
                    } else {
                        flushPending()
                        messages.forEach { message ->
                            send(
                                EncodedSseEvent(
                                    event = "error",
                                    data = JsonInstant.encodeToString(ErrorEvent(message = message)),
                                )
                            )
                        }
                    }
                }
            }

            if (!stateClosed) {
                stateChannel.onReceiveCatching { result ->
                    val state = result.getOrNull()
                    if (state == null) {
                        stateClosed = true
                        flushPending()
                    } else {
                        handleState(state)
                    }
                }
            }

            if (pendingState != null) {
                val remaining = (sampleWindowMs - (nowMs() - lastEmitTimeMs)).coerceAtLeast(0L)
                onTimeout(remaining) {
                    flushPending()
                }
            }
        }
    }
}

private data class ConversationInjectionIds(
    val modeInjectionIds: Set<Uuid>,
    val lorebookIds: Set<Uuid>,
)

private fun validateConversationInjectionIds(
    settings: me.rerere.rikkahub.data.datastore.Settings,
    modeInjectionIds: List<String>,
    lorebookIds: List<String>,
): ConversationInjectionIds {
    val validModeInjectionIds = settings.modeInjections.map { it.id }.toSet()
    val requestedModeInjectionIds = modeInjectionIds.map { it.toUuid("modeInjectionIds") }.toSet()
    if (!validModeInjectionIds.containsAll(requestedModeInjectionIds)) {
        throw BadRequestException("modeInjectionIds contains unknown injection id")
    }

    val validLorebookIds = settings.lorebooks.map { it.id }.toSet()
    val requestedLorebookIds = lorebookIds.map { it.toUuid("lorebookIds") }.toSet()
    if (!validLorebookIds.containsAll(requestedLorebookIds)) {
        throw BadRequestException("lorebookIds contains unknown lorebook id")
    }

    return ConversationInjectionIds(
        modeInjectionIds = requestedModeInjectionIds,
        lorebookIds = requestedLorebookIds,
    )
}

private suspend fun ConversationRepository.requireConversation(id: Uuid) {
    if (!existsConversationById(id)) throw NotFoundException("Conversation not found")
}
