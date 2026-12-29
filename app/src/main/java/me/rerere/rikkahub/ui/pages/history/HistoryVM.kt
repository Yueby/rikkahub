package me.rerere.rikkahub.ui.pages.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import me.rerere.rikkahub.service.ChatService
import kotlin.uuid.Uuid

class HistoryVM(
    private val conversationRepo: ConversationRepository,
    private val settingsStore: SettingsStore,
    private val chatService: ChatService,
) : ViewModel() {
    val assistant = settingsStore.settingsFlow
        .map { it.getCurrentAssistant() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val conversations: Flow<PagingData<Conversation>> = assistant
        .map { it?.id }
        .distinctUntilChanged()
        .flatMapLatest { assistantId ->
            if (assistantId == null) {
                flowOf(PagingData.empty())
            } else {
                conversationRepo.getConversationsOfAssistantPaging(assistantId)
            }
        }
        .cachedIn(viewModelScope)

    internal suspend fun getExistingSelection(assistantId: Uuid, selectedIds: Set<Uuid>): Set<Uuid> =
        conversationRepo.getConversationIdsOfAssistant(assistantId).filterTo(HashSet()) { it in selectedIds }

    fun deleteConversations(assistantId: Uuid, conversationIds: Set<Uuid>) {
        if (conversationIds.isEmpty()) return
        viewModelScope.launch {
            if (settingsStore.settingsFlow.value.getCurrentAssistant().id != assistantId) return@launch
            val existing = getExistingSelection(assistantId, conversationIds)
            if (settingsStore.settingsFlow.value.getCurrentAssistant().id != assistantId) return@launch
            existing.forEach { chatService.deleteConversation(it) }
        }
    }

    fun deleteAllConversations(assistantId: Uuid) {
        viewModelScope.launch {
            if (settingsStore.settingsFlow.value.getCurrentAssistant().id != assistantId) return@launch
            chatService.deleteConversationsOfAssistant(assistantId)
        }
    }

    fun togglePinStatus(conversationId: Uuid) {
        viewModelScope.launch {
            chatService.toggleConversationPinned(conversationId)
        }
    }

    fun getPinnedConversations(): Flow<List<Conversation>> =
        conversationRepo.getPinnedConversations()
}

internal suspend fun findMissingHistorySelection(
    selectedIds: Set<Uuid>,
    loadedIds: Set<Uuid>,
    getExistingSelection: suspend (Set<Uuid>) -> Set<Uuid>,
): Set<Uuid> {
    val unloadedIds = selectedIds - loadedIds
    return if (unloadedIds.isEmpty()) emptySet() else unloadedIds - getExistingSelection(unloadedIds)
}
