package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import android.net.Uri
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

@Serializable
private data class EditorSnapshot(
    val extensionId: String,
    val installedAt: Long,
    val basic: BasicInfoDraft,
    val basicBaseline: BasicInfoDraft,
    val source: String,
    val sourceBaseline: String,
)

internal class ScriptExtensionEdits(extension: InstalledExtension) {
    val installedAt = extension.installedAt
    val basic = mutableStateOf(BasicInfoDraft.fromManifest(extension.manifest))
    val basicBaseline = mutableStateOf(basic.value)
    val source = mutableStateOf(extension.scriptSource)
    val sourceBaseline = mutableStateOf(source.value)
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
        if (edits?.installedAt == extension.installedAt) return
        val restored = withContext(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(7)
            directory.listFiles()?.forEach {
                if (!it.name.startsWith(prefix) && it.lastModified() < cutoff) it.delete()
            }
            if (draft.isFile) {
                runCatching { Json.decodeFromString<EditorSnapshot>(draft.readText()) }.getOrNull()
            } else {
                null
            }
        }
        edits = ScriptExtensionEdits(extension).apply {
            if (restored?.extensionId == extensionId && restored.installedAt == installedAt) {
                basic.value = restored.basic
                basicBaseline.value = restored.basicBaseline
                source.value = restored.source
                sourceBaseline.value = restored.sourceBaseline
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
            extensionId,
            current.installedAt,
            current.basic.value,
            current.basicBaseline.value,
            current.source.value,
            current.sourceBaseline.value,
        )
        lock.withLock {
            withContext(Dispatchers.IO) {
                if (snapshot.basic == snapshot.basicBaseline && snapshot.source == snapshot.sourceBaseline) {
                    check(!draft.exists() || draft.delete())
                } else {
                    draft.writeAtomically(Json.encodeToString(snapshot).encodeToByteArray())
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
