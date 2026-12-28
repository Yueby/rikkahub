package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.R
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

private val editorSnapshotJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private data class EditorSnapshot(
    val extensionId: String,
    val installedAt: Long,
    val installationId: String? = null,
    val basic: BasicInfoDraft,
    val basicBaseline: BasicInfoDraft,
    val source: String = "",
    val sourceBaseline: String = "",
    val workspace: ProjectWorkspaceDraft? = null,
    val workspaceBaseline: ProjectWorkspaceDraft? = null,
    val baselineRevision: String? = null,
    val selectedFilePath: String? = null,
    val currentDirectory: String? = null,
)

private class DelegatedMutableState<T>(
    private val getter: () -> T,
    private val setter: (T) -> Unit,
) : MutableState<T> {
    override var value: T
        get() = getter()
        set(value) = setter(value)

    override fun component1(): T = value
    override fun component2(): (T) -> Unit = setter
}

internal class ScriptExtensionEdits(extension: InstalledExtension) {
    val installedAt = extension.installedAt
    val installationId = extension.installationId
    val basic = mutableStateOf(BasicInfoDraft.fromManifest(extension.manifest))
    val basicBaseline = mutableStateOf(basic.value)
    val workspace = mutableStateOf(ProjectWorkspaceDraft.fromExtension(extension))
    val workspaceBaseline = mutableStateOf(workspace.value)
    val baselineRevision = mutableStateOf<String?>(extension.revision)
    val selectedFilePath = mutableStateOf(extension.manifest.entry)
    val currentDirectory = mutableStateOf(extension.manifest.entry.substringBeforeLast('/', ""))

    // Legacy single-file accessors stay synchronized with the active workspace entry file.
    val source: MutableState<String> = DelegatedMutableState(
        getter = {
            val current = workspace.value
            current.files[current.entry].orEmpty()
        },
        setter = { updated ->
            val current = workspace.value
            workspace.value = current.copy(files = current.files + (current.entry to updated))
        },
    )

    val sourceBaseline: MutableState<String> = DelegatedMutableState(
        getter = {
            val current = workspaceBaseline.value
            current.files[current.entry].orEmpty()
        },
        setter = { updated ->
            val current = workspaceBaseline.value
            workspaceBaseline.value = current.copy(files = current.files + (current.entry to updated))
        },
    )

    val hasUnsavedBasicInfo: Boolean
        get() = basic.value != basicBaseline.value

    val hasUnsavedWorkspace: Boolean
        get() = workspace.value != workspaceBaseline.value

    fun matchesInstallation(extension: InstalledExtension): Boolean =
        installedAt == extension.installedAt && installationId == extension.installationId

    fun syncWorkspaceWithSaved(saved: InstalledExtension) {
        val next = ProjectWorkspaceDraft.fromExtension(saved)
        workspace.value = next
        workspaceBaseline.value = next
        baselineRevision.value = saved.revision
        if (selectedFilePath.value !in next.files) {
            selectedFilePath.value = next.entry
        }
        val dir = currentDirectory.value
        if (dir.isNotEmpty() && dir !in next.allDirectories) {
            currentDirectory.value = selectedFilePath.value.substringBeforeLast('/', "")
        }
    }
}

// Only the random session ID enters saved state. Files live outside shared storage and backups.
internal class ScriptExtensionEditor(
    noBackupDir: File,
    private val extensionId: String,
    sessionId: String,
) : ViewModel() {
    private val directory = File(noBackupDir, "script-editor")
    private val prefix = UUID.fromString(sessionId).toString()
    private val draft = File(directory, "$prefix.json")
    private val lock = Mutex()
    var edits by mutableStateOf<ScriptExtensionEdits?>(null)
        private set
    var writing by mutableStateOf(false)
        private set
    var saveResult by mutableStateOf<Result<String>?>(null)

    suspend fun load(extension: InstalledExtension) {
        require(extension.manifest.id == extensionId)
        if (edits?.matchesInstallation(extension) == true) return
        val restored = withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
            directory.listFiles()?.forEach {
                if (!it.name.startsWith(prefix) && it.lastModified() < cutoff) it.delete()
            }
            if (draft.isFile) {
                runCatching { editorSnapshotJson.decodeFromString<EditorSnapshot>(draft.readText()) }.getOrNull()
            } else {
                null
            }
        }
        edits = ScriptExtensionEdits(extension).apply {
            val installationMatches = restored != null &&
                restored.extensionId == extensionId &&
                restored.installedAt == installedAt &&
                (restored.installationId == null || restored.installationId == installationId)
            if (installationMatches) {
                basic.value = restored.basic
                basicBaseline.value = restored.basicBaseline
                if (restored.workspace != null && restored.workspaceBaseline != null) {
                    baselineRevision.value = restored.baselineRevision
                        ?: extension.revision.takeIf { restored.workspaceBaseline == workspaceBaseline.value }
                    workspace.value = restored.workspace
                    workspaceBaseline.value = restored.workspaceBaseline
                    val restoredSelected = restored.selectedFilePath
                    selectedFilePath.value =
                        if (restoredSelected != null && restoredSelected in restored.workspace.files) {
                            restoredSelected
                        } else {
                            restored.workspace.entry
                        }
                    val restoredDir = restored.currentDirectory
                    currentDirectory.value =
                        if (restoredDir != null &&
                            (restoredDir.isEmpty() || restoredDir in restored.workspace.allDirectories)) {
                            restoredDir
                        } else {
                            selectedFilePath.value.substringBeforeLast('/', "")
                        }
                } else if (restored.source != restored.sourceBaseline) {
                    baselineRevision.value =
                        extension.revision.takeIf { restored.sourceBaseline == extension.scriptSource }
                    source.value = restored.source
                    sourceBaseline.value = restored.sourceBaseline
                }
            }
        }
    }

    fun onPause() {
        viewModelScope.launch {
            try {
                checkpoint()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Best effort on backgrounding. Export must successfully checkpoint before launching.
            }
        }
    }

    suspend fun checkpoint() {
        val current = edits ?: return
        val snapshot = EditorSnapshot(
            extensionId = extensionId,
            installedAt = current.installedAt,
            installationId = current.installationId,
            basic = current.basic.value,
            basicBaseline = current.basicBaseline.value,
            source = current.source.value,
            sourceBaseline = current.sourceBaseline.value,
            workspace = current.workspace.value,
            workspaceBaseline = current.workspaceBaseline.value,
            baselineRevision = current.baselineRevision.value,
            selectedFilePath = current.selectedFilePath.value,
            currentDirectory = current.currentDirectory.value,
        )
        lock.withLock {
            withContext(Dispatchers.IO) {
                if (snapshot.basic == snapshot.basicBaseline && snapshot.workspace == snapshot.workspaceBaseline) {
                    check(!draft.exists() || draft.delete())
                } else {
                    draft.writeAtomically(editorSnapshotJson.encodeToString(snapshot).encodeToByteArray())
                }
            }
        }
    }

    fun exportFile(format: ExtensionExportFormat): File {
        require(extensionIdPattern.matches(extensionId))
        return File(directory, "$prefix-$extensionId.${format.name}")
    }

    suspend fun prepareSave(extension: InstalledExtension, format: ExtensionExportFormat): String {
        require(extension.manifest.id == extensionId)
        checkpoint()
        return lock.withLock {
            withContext(Dispatchers.IO) {
                val bytes = exportExtensionBytes(extension, format)
                exportFile(format).writeAtomically(bytes)
                extensionExportFileName(extension, format)
            }
        }
    }

    fun finishSave(context: Context, format: ExtensionExportFormat, uri: Uri?) {
        if (writing) return
        writing = true
        val app = context.applicationContext
        viewModelScope.launch {
            try {
                saveResult = withContext(Dispatchers.IO) {
                    val file = exportFile(format)
                    try {
                        if (uri == null) return@withContext null
                        val bytes = file.readBytes()
                        val resolver = app.contentResolver
                        val output = runCatching { resolver.openOutputStream(uri, "wt") }.getOrNull()
                            ?: resolver.openOutputStream(uri)
                            ?: throw IOException(app.getString(R.string.ex_ext_export_open_failed))
                        output.use { it.write(bytes) }
                        Result.success("$extensionId.${format.name.lowercase()}")
                    } finally {
                        file.delete()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                saveResult = Result.failure(e)
            } finally {
                writing = false
            }
        }
    }
}
