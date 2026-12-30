package me.rerere.rikkahub.ui.context

import androidx.compose.runtime.compositionLocalOf
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.isWorkspaceLinkPath
import me.rerere.workspace.WorkspaceManager
import java.net.URLDecoder

/**
 * 当前内容所属的工作区 ID，用于解析 Markdown 引用的工作区图片。
 */
val LocalWorkspaceId = compositionLocalOf<String?> { null }

// 绑定工作区后先接管所有本地路径，越界或解析失败时也不能交给系统或 Coil 打开原地址。
internal fun isWorkspaceFileLink(url: String, hasWorkspace: Boolean): Boolean {
    if (url.startsWith("sandbox:", ignoreCase = true)) return true
    if (!hasWorkspace) return false
    return url.startsWith("file:", ignoreCase = true) || (url.startsWith("/") && !url.startsWith("//"))
}

internal suspend fun WorkspaceRepository.workspaceLinkPath(id: String, url: String): String? {
    val root = layout(id)?.workspaceDir ?: return null
    return parseWorkspaceFileLink(url, root)?.relativePath
}

internal data class WorkspaceFileLink(val relativePath: String?)

internal fun parseWorkspaceFileLink(
    url: String,
    workspaceRoot: String = WorkspaceManager.ROOTFS_WORKSPACE_DIR,
): WorkspaceFileLink? {
    val location = url.substringBefore('#').substringBefore('?')
    val normalizedRoot = workspaceRoot.trimEnd('/').ifEmpty { "/" }
    val prefix = if (normalizedRoot == "/") "/" else "$normalizedRoot/"
    val sandbox = location.startsWith("sandbox:", ignoreCase = true)
    val path = when {
        sandbox -> location.substringAfter(':').let {
            if (it.startsWith("///")) it.drop(2) else it
        }
        location.startsWith("file:///", ignoreCase = true) -> location.drop("file://".length)
        location.startsWith("/") && !location.startsWith("//") -> location
        else -> return null
    }
    val decoded = try {
        URLDecoder.decode(path.replace("+", "%2B"), Charsets.UTF_8.name())
    } catch (_: IllegalArgumentException) {
        return WorkspaceFileLink(null)
    }
    if (decoded == normalizedRoot) return WorkspaceFileLink(null)
    val relative = when {
        decoded.startsWith(prefix) -> decoded.removePrefix(prefix)
        // 兼容 sandbox:sub/file 和 sandbox:/generated/file，两者仍只在文件区内查找。
        sandbox -> decoded.removePrefix("/")
        else -> return null
    }
    return WorkspaceFileLink(relative.takeIf(::isWorkspaceLinkPath))
}
