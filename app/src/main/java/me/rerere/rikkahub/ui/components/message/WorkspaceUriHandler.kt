package me.rerere.rikkahub.ui.components.message

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.util.Log
import android.webkit.MimeTypeMap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.export.createExportShareIntent
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.isWorkspaceFileLink
import me.rerere.rikkahub.ui.context.workspaceLinkPath
import me.rerere.ui.toast.ToastHandle
import me.rerere.ui.toast.ToastType
import me.rerere.ui.toast.ToasterState
import org.koin.compose.koinInject
import java.io.File
import kotlin.time.Duration.Companion.milliseconds

private const val TAG = "WorkspaceUriHandler"

// 本地文件基本瞬间导出完，超过这个时间才提示正在打开，免得闪一下
private val PROGRESS_DELAY = 300.milliseconds

/**
 * 消息内容使用的 [UriHandler]：指向工作区文件的链接导出到缓存目录后交给系统应用打开，其余链接走原来的处理。
 *
 * Markdown 组件会吞掉 openUri 抛出的异常，所以打不开时要在这里提示原因，否则点击看起来没有反应。
 */
@Composable
internal fun rememberWorkspaceUriHandler(
    workspaceId: String?,
    toaster: ToasterState = LocalToaster.current,
): UriHandler {
    val context = LocalContext.current
    val resources = LocalResources.current
    val fallback = LocalUriHandler.current
    val scope = rememberCoroutineScope()
    val workspaceRepository: WorkspaceRepository = koinInject()
    return remember(context, resources, toaster, fallback, scope, workspaceRepository, workspaceId) {
        object : UriHandler {
            private var opening: Job? = null

            override fun openUri(uri: String) {
                when {
                    !isWorkspaceFileLink(uri, hasWorkspace = workspaceId != null) -> try {
                        fallback.openUri(uri)
                    } catch (e: Exception) {
                        showError(uri, e)
                    }

                    workspaceId == null -> toaster.show(
                        message = resources.getString(R.string.chat_message_link_no_workspace),
                        type = ToastType.Error,
                    )

                    // 远程工作区可能要等几秒，期间重复点击不再导出一遍
                    opening?.isActive != true -> opening = scope.launch { openWorkspaceFile(workspaceId, uri) }
                }
            }

            private suspend fun openWorkspaceFile(workspaceId: String, uri: String) {
                var progress: ToastHandle? = null
                val progressJob = scope.launch {
                    delay(PROGRESS_DELAY)
                    progress = toaster.showProgress(resources.getString(R.string.chat_message_link_opening))
                }
                try {
                    val path = requireNotNull(workspaceRepository.workspaceLinkPath(workspaceId, uri)) {
                        resources.getString(R.string.workspace_detail_open_source_failed)
                    }
                    val file = workspaceRepository.exportLinkedFileToCache(workspaceId, path, context.cacheDir)
                    context.openWorkspaceExport(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    showError(uri, e)
                } finally {
                    progressJob.cancel()
                    progress?.dismiss()
                }
            }

            private fun showError(target: String, error: Exception) {
                Log.w(TAG, "openUri: failed to open $target", error)
                toaster.show(
                    message = resources.getString(
                        R.string.chat_message_link_open_failed,
                        error.message?.let { "$target ($it)" } ?: target,
                    ),
                    type = ToastType.Error,
                )
            }
        }
    }
}

private fun Context.openWorkspaceExport(file: File) {
    val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
        ?: "application/octet-stream"
    val view = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (this@openWorkspaceExport !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    try {
        startActivity(view)
    } catch (_: ActivityNotFoundException) {
        val share = createExportShareIntent(this, file, mime)
        startActivity(Intent.createChooser(share, null).apply {
            if (this@openWorkspaceExport !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}
