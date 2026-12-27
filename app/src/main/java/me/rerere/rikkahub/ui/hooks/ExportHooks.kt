package me.rerere.rikkahub.ui.hooks

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.export.ExportSerializer
import me.rerere.rikkahub.data.export.JsonExport
import me.rerere.rikkahub.data.export.copyExportToUri
import me.rerere.rikkahub.data.export.createExportShareIntent
import me.rerere.rikkahub.data.export.prepareJsonExport
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.utils.getActivity
import me.rerere.ui.toast.ToastType

private const val JSON_MIME_TYPE = "application/json"

@Stable
class ExporterState<T> internal constructor(
    private val busy: () -> Boolean,
    private val export: (data: T, share: Boolean) -> Unit,
) {
    val isBusy: Boolean
        get() = busy()

    fun exportToFile(data: T) = export(data, false)

    fun exportAndShare(data: T) = export(data, true)
}

@Composable
fun <T> rememberExporter(serializer: ExportSerializer<T>): ExporterState<T> {
    val context = LocalContext.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<JsonExport?>(null) }
    var working by remember { mutableStateOf(false) }

    fun isBusy() = working || pending != null

    fun runExport(share: Boolean, block: suspend () -> Unit) {
        working = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val reason = error.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.ex_ext_unknown_error)
                val message = if (share) R.string.ex_ext_share_failed else R.string.ex_ext_export_failed
                toaster.show(context.getString(message, reason), type = ToastType.Error)
            } finally {
                working = false
            }
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(JSON_MIME_TYPE),
    ) { uri ->
        val snapshot = pending ?: return@rememberLauncherForActivityResult
        pending = null
        runExport(share = false) {
            try {
                if (uri != null) {
                    val name = copyExportToUri(context, snapshot.file, uri) ?: snapshot.displayName
                    toaster.show(
                        context.getString(R.string.ex_ext_export_saved, name),
                        type = ToastType.Success,
                    )
                }
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { snapshot.file.delete() }
            }
        }
    }

    fun requestExport(data: T, share: Boolean) {
        if (isBusy()) return
        runExport(share) {
            var temporary: JsonExport? = null
            try {
                val snapshot = withContext(Dispatchers.IO) {
                    prepareJsonExport(context.cacheDir, serializer, data).also { temporary = it }
                }
                if (share) {
                    val send = withContext(Dispatchers.IO) {
                        createExportShareIntent(context, snapshot.file, JSON_MIME_TYPE, snapshot.displayName)
                    }
                    val chooser = Intent.createChooser(send, null)
                    if (context.getActivity() == null) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(chooser)
                } else {
                    pending = snapshot
                    createDocumentLauncher.launch(snapshot.displayName)
                }
                // The picker callback or the next cache sweep now owns the snapshot.
                temporary = null
            } finally {
                temporary?.let { snapshot ->
                    pending = null
                    withContext(NonCancellable + Dispatchers.IO) { snapshot.file.delete() }
                }
            }
        }
    }

    return remember(serializer, context, toaster, scope) {
        ExporterState(::isBusy, ::requestExport)
    }
}

@Stable
class ImporterState<T>(
    private val serializer: ExportSerializer<T>,
    private val context: Context,
    private val scope: CoroutineScope,
    private val openDocumentLauncher: ManagedActivityResultLauncher<Array<String>, Uri?>,
    private val onResult: (Result<T>) -> Unit,
) {
    fun importFromFile() {
        openDocumentLauncher.launch(arrayOf("*/*"))
    }

    internal fun handleUri(uri: Uri) {
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val fileName = serializer.getUriFileName(context, uri)
                if (fileName != null && !fileName.endsWith(".json", ignoreCase = true)) {
                    return@withContext Result.failure<T>(IllegalArgumentException("Not a JSON file"))
                }
                serializer.import(context, uri)
            }
            onResult(result)
        }
    }
}

@Composable
fun <T> rememberImporter(
    serializer: ExportSerializer<T>,
    onResult: (Result<T>) -> Unit,
): ImporterState<T> {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var pendingState by remember { mutableStateOf<ImporterState<T>?>(null) }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let { pendingState?.handleUri(it) }
    }

    val state = remember(serializer) {
        ImporterState(
            serializer = serializer,
            context = context,
            scope = scope,
            openDocumentLauncher = openDocumentLauncher,
            onResult = onResult,
        ).also { pendingState = it }
    }

    return state
}
