package me.rerere.rikkahub.ui.components.message

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import me.rerere.ai.ui.UIMessagePart
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.FileAudio
import me.rerere.hugeicons.stroke.FileVideo
import me.rerere.hugeicons.stroke.FileZip
import me.rerere.hugeicons.stroke.Image01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.isWorkspaceLinkPath
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.theme.CustomColors
import org.koin.compose.koinInject
import java.io.File
import java.util.Locale

internal data class WorkspacePresentedFile(
    val workspaceId: String,
    val relativePath: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val description: String?,
    val sourceKey: String? = null,
) {
    companion object {
        private val mimePattern = Regex("[A-Za-z0-9!#\$&^_.+-]+/[A-Za-z0-9!#\$&^_.+-]+")

        fun fromToolOutput(output: List<UIMessagePart>): WorkspacePresentedFile? {
            val text = (output.singleOrNull() as? UIMessagePart.Text)?.text ?: return null
            val json = runCatching { Json.parseToJsonElement(text) }.getOrNull() as? JsonObject ?: return null
            fun string(key: String) = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val workspaceId = string("workspaceId")?.takeIf { it.isNotBlank() } ?: return null
            val relativePath = string("relativePath")?.takeIf(::isWorkspaceLinkPath) ?: return null
            val path = string("path") ?: return null
            if (!path.startsWith('/') || !path.endsWith("/$relativePath")) return null
            val name = string("name")?.takeIf { it == relativePath.substringAfterLast('/') } ?: return null
            val size = (json["size"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull
                ?.takeIf { it >= 0 } ?: return null
            val mimeType = string("mimeType")?.takeIf(mimePattern::matches) ?: return null
            val sourceKey = string("sourceKey")?.takeIf { it.isNotBlank() }
            return WorkspacePresentedFile(workspaceId, relativePath, name, size, mimeType, string("description"), sourceKey)
        }
    }
}

internal fun formatWorkspaceFileSize(bytes: Long, locale: Locale = Locale.getDefault()): String = when {
    bytes < 1024 -> String.format(locale, "%d B", bytes)
    bytes < 1024 * 1024 -> String.format(locale, "%.1f KB", bytes / 1024.0)
    else -> String.format(locale, "%.1f MB", bytes / (1024.0 * 1024))
}

internal data class WorkspaceFileSaveRequest(
    val file: WorkspacePresentedFile,
    val onFinished: () -> Unit,
)

internal class WorkspaceFileSaveState {
    private var pendingSaveFile: WorkspaceFileSaveRequest? = null

    fun start(request: WorkspaceFileSaveRequest): Boolean {
        if (pendingSaveFile != null) return false
        pendingSaveFile = request
        return true
    }

    fun consume(): WorkspaceFileSaveRequest? = pendingSaveFile.also { pendingSaveFile = null }
}

@Composable
internal fun rememberWorkspaceFileSaver(): (WorkspacePresentedFile, () -> Unit) -> Unit {
    val context = LocalContext.current
    val repository: WorkspaceRepository = koinInject()
    val state = remember { WorkspaceFileSaveState() }
    val contract = remember { ActivityResultContracts.StartActivityForResult() }
    val saveLauncher = rememberLauncherForActivityResult(contract) { result ->
        val request = state.consume()
        if (request != null) {
            val destination = result.data?.data?.takeIf { result.resultCode == Activity.RESULT_OK }
            if (destination == null) {
                request.onFinished()
            } else {
                val appContext = context.applicationContext
                repository.saveWorkspaceFileToUri(
                    appContext = appContext,
                    id = request.file.workspaceId,
                    relativePath = request.file.relativePath,
                    expectedSourceKey = request.file.sourceKey,
                    destination = destination,
                ) { saved ->
                    request.onFinished()
                    Toast.makeText(
                        appContext,
                        if (saved) R.string.chat_message_workspace_file_saved else R.string.chat_message_workspace_file_save_failed,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }
    return { file, onFinished ->
        if (state.start(WorkspaceFileSaveRequest(file, onFinished))) {
            try {
                val intent = ActivityResultContracts.CreateDocument(file.mimeType).createIntent(context, file.name)
                saveLauncher.launch(intent)
            } catch (_: ActivityNotFoundException) {
                state.consume()
                onFinished()
                Toast.makeText(context, R.string.chat_message_workspace_file_save_failed, Toast.LENGTH_SHORT).show()
            }
        } else {
            onFinished()
        }
    }
}

@Composable
internal fun WorkspaceFileCard(
    tool: UIMessagePart.Tool,
    onSave: (WorkspacePresentedFile, () -> Unit) -> Unit,
) {
    val file = remember(tool.output) { WorkspacePresentedFile.fromToolOutput(tool.output) } ?: return
    val context = LocalContext.current
    val repository: WorkspaceRepository = koinInject()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    fun export(errorMessage: Int, action: suspend (File) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                val exported = withContext(Dispatchers.IO) {
                    repository.exportFileToIsolatedCache(
                        id = file.workspaceId,
                        relativePath = file.relativePath,
                        cacheDir = context.cacheDir,
                        expectedSourceKey = file.sourceKey,
                    )
                }
                action(exported)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Toast.makeText(context, errorMessage, Toast.LENGTH_SHORT).show()
            } finally {
                busy = false
            }
        }
    }

    val open = {
        export(R.string.chat_message_workspace_file_unavailable) { exported ->
            context.openWorkspaceExport(exported, file.mimeType, share = false)
        }
    }
    Card(
        onClick = open,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = CustomColors.listItemColors.containerColor),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CardGroupIcon(
                    icon = when {
                        file.mimeType.startsWith("image/") -> HugeIcons.Image01
                        file.mimeType.startsWith("audio/") -> HugeIcons.FileAudio
                        file.mimeType.startsWith("video/") -> HugeIcons.FileVideo
                        file.mimeType == "application/zip" -> HugeIcons.FileZip
                        else -> HugeIcons.File02
                    },
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = file.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val type = file.name.substringAfterLast('.', "").uppercase()
                        .takeIf { it.isNotEmpty() && it.length <= 10 } ?: file.mimeType
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = formatWorkspaceFileSize(file.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = type,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            file.description?.takeIf { it.isNotBlank() }?.let {
                Text(text = it, style = MaterialTheme.typography.bodyMedium)
            }
            if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                FilledTonalButton(onClick = open, enabled = !busy) {
                    Text(stringResource(R.string.chat_message_workspace_file_open))
                }
                TextButton(
                    onClick = {
                        busy = true
                        onSave(file) { busy = false }
                    },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.chat_message_workspace_file_save))
                }
                TextButton(
                    onClick = {
                        export(R.string.chat_message_workspace_file_unavailable) { exported ->
                            context.openWorkspaceExport(exported, file.mimeType, share = true)
                        }
                    },
                    enabled = !busy,
                ) {
                    Text(stringResource(R.string.common_share))
                }
            }
        }
    }
}

private fun Context.openWorkspaceExport(file: File, mimeType: String, share: Boolean) {
    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    if (!share) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mimeType)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            })
            return
        } catch (_: ActivityNotFoundException) {
            // Offer the system share sheet when there is no installed viewer.
        }
    }
    val send = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newRawUri(file.name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    startActivity(Intent.createChooser(send, null))
}
