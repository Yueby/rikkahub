package me.rerere.rikkahub.ui.pages.assistant.detail

import android.content.ContentResolver
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.data.ai.MemoryConsolidationScheduler
import me.rerere.rikkahub.data.ai.MemoryConsolidationStatus
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.MemoryFile
import me.rerere.rikkahub.data.model.Tag
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.MemoryWriteResult
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.enhancement.memory.ExportedMemoryEntry
import me.rerere.rikkahub.enhancement.memory.MemoryExportBundle
import me.rerere.rikkahub.enhancement.memory.MemoryImportPreview
import me.rerere.rikkahub.enhancement.memory.MemoryScope
import me.rerere.rikkahub.enhancement.memory.encodeMemoryBundle
import me.rerere.rikkahub.enhancement.memory.importMemories
import me.rerere.rikkahub.enhancement.memory.previewImport
import me.rerere.rikkahub.enhancement.memory.readMemoryBundle
import java.time.Instant
import kotlin.uuid.Uuid

private const val TAG = "AssistantDetailVM"

internal data class MemoryTransferTarget(val memoryId: String, val assistantName: String) {
    val isGlobal: Boolean get() = memoryId == MemoryRepository.GLOBAL_MEMORY_ID
}

internal data class PendingMemoryImport(
    val target: MemoryTransferTarget,
    val bundle: MemoryExportBundle,
    val preview: MemoryImportPreview,
)

class AssistantDetailVM(
    private val id: String,
    private val settingsStore: SettingsStore,
    private val memoryRepository: MemoryRepository,
    private val memoryConsolidationScheduler: MemoryConsolidationScheduler,
    private val filesManager: FilesManager,
    private val skillManager: SkillManager,
    private val workspaceRepository: WorkspaceRepository,
) : ViewModel() {
    private val assistantId = Uuid.parse(id)

    private val _skills = MutableStateFlow<List<SkillMetadata>>(emptyList())
    val skills = _skills.asStateFlow()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            _skills.value = skillManager.listSkills()
        }
    }

    val settings: StateFlow<Settings> =
        settingsStore.settingsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, Settings.dummy())

    val mcpServerConfigs = settingsStore
        .settingsFlow.map { settings ->
            settings.mcpServers
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val assistant: StateFlow<Assistant> = settingsStore
        .settingsFlow
        .map { settings ->
            settings.assistants.find { it.id == assistantId } ?: Assistant()
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = Assistant()
        )

    val memories = assistant
        .flatMapLatest { currentAssistant ->
            memoryRepository.getFilesFlow(memoryIdOf(currentAssistant))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val memoryConsolidation: StateFlow<MemoryConsolidationStatus> = assistant
        .flatMapLatest { currentAssistant ->
            memoryConsolidationScheduler.statusOf(memoryIdOf(currentAssistant))
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = MemoryConsolidationStatus()
        )

    val providers = settingsStore
        .settingsFlow
        .map { settings ->
            settings.providers
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val tags = settingsStore
        .settingsFlow
        .map { settings ->
            settings.assistantTags
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList()
        )

    val workspaces: StateFlow<List<WorkspaceEntity>> = workspaceRepository
        .listFlow()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = emptyList(),
        )

    fun updateTags(tagIds: List<Uuid>, tags: List<Tag>, previousIds: List<Uuid>, previousTags: List<Tag>) {
        // 只应用页面上的增删，保留同时发生的助手更新和标签重命名，不恢复已被删除的标签。
        val removed = previousIds.toSet() - tagIds.toSet()
        val added = tagIds - previousIds.toSet()
        val created = tags.filter { tag -> tag.id in added && previousTags.none { it.id == tag.id } }
        viewModelScope.launch {
            settingsStore.update { settings ->
                if (settings.assistants.none { it.id == assistantId }) return@update settings
                val allTags = settings.assistantTags.toMutableList()
                val additions = added.map { id ->
                    val newTag = created.find { it.id == id } ?: return@map id
                    val existing = allTags.find { it.id == id || it.name.equals(newTag.name, ignoreCase = true) }
                    if (existing == null) allTags.add(newTag)
                    existing?.id ?: id
                }
                val validIds = allTags.mapTo(mutableSetOf()) { it.id }
                val assistants = settings.assistants.map { current ->
                    val ids = if (current.id == assistantId) {
                        (current.tags - removed + additions).distinct()
                    } else {
                        current.tags
                    }
                    val validTags = ids.filter { it in validIds }
                    if (validTags == current.tags) current else current.copy(tags = validTags)
                }
                val usedIds = assistants.flatMapTo(mutableSetOf()) { it.tags }
                settings.copy(
                    assistants = assistants,
                    assistantTags = allTags.filter { it.id in usedIds },
                )
            }
        }
    }

    fun update(assistant: Assistant) {
        viewModelScope.launch {
            var replaced: Assistant? = null
            settingsStore.update { settings ->
                settings.copy(assistants = settings.assistants.map {
                    if (it.id == assistant.id) {
                        replaced = it
                        assistant
                    } else {
                        it
                    }
                })
            }
            replaced?.let { old ->
                checkAvatarDelete(old = old, new = assistant) // 删除旧头像
                checkBackgroundDelete(old = old, new = assistant) // 删除旧背景
            }
        }
    }

    // 助手还没加载出来时 assistant 是个占位对象，记忆库要按页面拿到的 assistantId 来定位
    private fun memoryIdOf(assistant: Assistant) = if (assistant.useGlobalMemory) {
        MemoryRepository.GLOBAL_MEMORY_ID
    } else {
        assistantId.toString()
    }

    /** 当前助手读写的记忆库 */
    val memoryId: String get() = memoryIdOf(assistant.value)

    internal fun memoryTransferTarget(assistant: Assistant): MemoryTransferTarget? =
        if (assistant.id == assistantId) MemoryTransferTarget(memoryIdOf(assistant), assistant.name) else null

    internal suspend fun exportMemories(resolver: ContentResolver, uri: Uri, source: MemoryTransferTarget) =
        withContext(Dispatchers.IO) {
            val files = memoryRepository.getFiles(source.memoryId)
            check(files.isNotEmpty())
            val bundle = MemoryExportBundle(
                exportedAt = Instant.now().toString(),
                sourceScope = if (source.isGlobal) MemoryScope.GLOBAL else MemoryScope.ASSISTANT,
                sourceAssistantName = source.assistantName,
                files = files.map { ExportedMemoryEntry(it.path, it.content, it.updatedAt) },
            )
            val bytes = encodeMemoryBundle(bundle)
            checkNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(bytes) }
        }

    internal suspend fun prepareMemoryImport(resolver: ContentResolver, uri: Uri, target: MemoryTransferTarget) =
        withContext(Dispatchers.IO) {
            val bundle = checkNotNull(resolver.openInputStream(uri)).use(::readMemoryBundle)
            PendingMemoryImport(target, bundle, previewImport(memoryRepository.getFiles(target.memoryId), bundle))
        }

    internal suspend fun applyMemoryImport(pending: PendingMemoryImport) = withContext(Dispatchers.IO) {
        if (!pending.target.isGlobal) {
            settingsStore.awaitLoaded()
        }
        importMemories(
            memoryRepository = memoryRepository,
            targetMemoryId = pending.target.memoryId,
            plan = pending.preview.plan,
            shouldCommit = {
                pending.target.isGlobal || settingsStore.settingsFlow.value.assistants.any {
                    it.id.toString() == pending.target.memoryId
                }
            },
        )
    }

    /** 整理所有待整理的对话，并把整个记忆库清理一遍 */
    fun organizeMemory() {
        memoryConsolidationScheduler.organize(memoryId)
    }

    fun deleteMemory(memory: MemoryFile, onFailure: (String) -> Unit) {
        viewModelScope.launch {
            val result = memoryRepository.deleteFile(memoryIdOf(assistant.value), memory.path)
            if (result is MemoryWriteResult.Rejected) onFailure(result.reason)
        }
    }

    suspend fun checkAvatarDelete(old: Assistant, new: Assistant) {
        if (old.avatar is Avatar.Image && old.avatar != new.avatar) {
            filesManager.deleteChatFiles(listOf(old.avatar.url.toUri()))
        }
    }

    suspend fun checkBackgroundDelete(old: Assistant, new: Assistant) {
        val oldBackground = old.background
        val newBackground = new.background

        if (oldBackground != null && oldBackground != newBackground) {
            try {
                val oldUri = oldBackground.toUri()
                if (oldUri.scheme == "content" || oldUri.scheme == "file") {
                    filesManager.deleteChatFiles(listOf(oldUri))
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Failed to delete background file: $oldBackground", e)
            }
        }
    }
}
