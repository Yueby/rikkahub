package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import com.github.difflib.DiffUtils
import com.github.difflib.patch.DeltaType
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.R
import me.rerere.ui.richtext.chunkDiffLineForWrap

@Serializable
internal data class ProjectWorkspaceDraft(
    val entry: String,
    val moduleMode: ExtensionModuleMode = ExtensionModuleMode.CLASSIC,
    val files: Map<String, String>,
    val directories: Set<String> = emptySet(),
) {
    val allDirectories: Set<String>
        get() = projectDirectories(files.keys, directories)

    val isStructuredProject: Boolean
        get() = files.size > 1 || directories.isNotEmpty() || '/' in entry || moduleMode == ExtensionModuleMode.ESM

    fun readFile(path: String): String? = files[path]

    fun entriesIn(directory: String, baseline: ProjectWorkspaceDraft? = null): List<ProjectDirectoryEntry> {
        val prefix = if (directory.isEmpty()) "" else "$directory/"
        val directDirs = linkedSetOf<String>()
        val directFiles = mutableListOf<String>()

        for (dir in allDirectories) {
            if (!dir.startsWith(prefix)) continue
            val rest = dir.removePrefix(prefix)
            if (rest.isEmpty()) continue
            val segment = rest.substringBefore('/')
            directDirs.add(prefix + segment)
        }
        for (file in files.keys) {
            if (!file.startsWith(prefix)) continue
            val rest = file.removePrefix(prefix)
            if ('/' in rest) {
                directDirs.add(prefix + rest.substringBefore('/'))
            } else {
                directFiles.add(file)
            }
        }

        val baselineFiles = baseline?.files
        val baselineDirs = baseline?.allDirectories
        val folderItems = directDirs.sorted().map { path ->
            val nestedFileCount = files.keys.count { it.startsWith("$path/") }
            val nestedDirCount = allDirectories.count { it.startsWith("$path/") }
            val containsEntry = entry == path || entry.startsWith("$path/")
            val hasModifiedChild = baselineFiles != null && (
                files.any { (filePath, content) ->
                    filePath.startsWith("$path/") && baselineFiles[filePath] != content
                } || baselineFiles.keys.any { oldPath ->
                    oldPath.startsWith("$path/") && oldPath !in files
                } || (baselineDirs != null && path !in baselineDirs)
                )
            ProjectDirectoryEntry(
                path = path,
                name = path.substringAfterLast('/'),
                isDirectory = true,
                isEntry = false,
                containsEntry = containsEntry,
                nestedFileCount = nestedFileCount,
                nestedDirCount = nestedDirCount,
                isAdded = baselineDirs != null && path !in baselineDirs,
                isModified = hasModifiedChild,
            )
        }
        val fileItems = directFiles.sorted().map { path ->
            val content = files.getValue(path)
            val isAdded = baselineFiles != null && path !in baselineFiles
            val isModified = baselineFiles != null && !isAdded && baselineFiles[path] != content
            ProjectDirectoryEntry(
                path = path,
                name = path.substringAfterLast('/'),
                isDirectory = false,
                isEntry = path == entry,
                containsEntry = path == entry,
                nestedFileCount = 0,
                nestedDirCount = 0,
                isAdded = isAdded,
                isModified = isModified,
            )
        }
        return folderItems + fileItems
    }

    fun writeFile(path: String, content: String): ProjectWorkspaceDraft {
        require(path in files) { "文件不存在：$path" }
        return copy(files = files + (path to content))
    }

    fun createFile(rawPath: String, content: String = ""): ProjectWorkspaceDraft {
        val path = normalizeUserPath(rawPath)
        requireVacant(path)
        require(content.encodeToByteArray(throwOnInvalidSequence = true).size <= MAX_ENTRY_BYTES) {
            "单个文件不能超过 ${MAX_ENTRY_BYTES / 1024} KB"
        }
        require(files.size + directories.size + 2 <= MAX_ENTRIES) {
            "项目最多包含 $MAX_ENTRIES 个条目（含清单、目录和依赖）"
        }
        return copy(files = files + (path to content))
    }

    fun createDirectory(rawPath: String): ProjectWorkspaceDraft {
        val path = normalizeUserPath(rawPath)
        requireVacant(path)
        require(files.size + directories.size + 2 <= MAX_ENTRIES) {
            "项目最多包含 $MAX_ENTRIES 个条目（含清单、目录和依赖）"
        }
        return copy(directories = directories + path)
    }

    fun setEntry(path: String): ProjectWorkspaceDraft {
        require(path in files) { "入口文件不存在：$path" }
        require(path.endsWith(".js", ignoreCase = true)) { "入口文件必须以 .js 结尾" }
        return copy(entry = path)
    }

    fun move(from: String, rawTo: String): ProjectWorkspaceDraft {
        val to = normalizeUserPath(rawTo)
        require(from in files || from in allDirectories) { "源路径不存在：$from" }
        require(to != from) { "目标路径未发生变化" }
        requireVacant(to)
        require(!to.startsWith("$from/")) { "不能将目录移动到其子目录中" }

        fun moved(path: String): String =
            if (path == from || path.startsWith("$from/")) to + path.removePrefix(from) else path

        val nextEntry = moved(entry)
        require(nextEntry.endsWith(".js", ignoreCase = true)) { "入口文件必须以 .js 结尾" }

        val nextFiles = LinkedHashMap<String, String>(files.size)
        for ((path, content) in files) {
            nextFiles[moved(path)] = content
        }
        val nextDirs = directories.mapTo(linkedSetOf(), ::moved)
        val parent = from.substringBeforeLast('/', "")
        val nextAllDirs = projectDirectories(nextFiles.keys, nextDirs)
        if (parent.isNotEmpty() && parent !in nextAllDirs) {
            nextDirs.add(parent)
        }
        return copy(
            entry = nextEntry,
            files = nextFiles,
            directories = nextDirs,
        )
    }

    fun delete(path: String): ProjectWorkspaceDraft {
        require(path in files || path in allDirectories) { "目标路径不存在：$path" }
        require(entry != path && !entry.startsWith("$path/")) {
            "请先切换入口文件，再删除当前入口或包含入口的目录"
        }
        val nextFiles = files.filterKeys { it != path && !it.startsWith("$path/") }
        val nextDirs = directories.filterNotTo(linkedSetOf()) { it == path || it.startsWith("$path/") }
        val parent = path.substringBeforeLast('/', "")
        val nextAllDirs = projectDirectories(nextFiles.keys, nextDirs)
        if (parent.isNotEmpty() && parent !in nextAllDirs) {
            nextDirs.add(parent)
        }
        return copy(
            files = nextFiles,
            directories = nextDirs,
        )
    }

    fun setModuleMode(
        mode: ExtensionModuleMode,
        kind: ExtensionKind,
        hasDependencies: Boolean,
    ): ProjectWorkspaceDraft {
        if (kind == ExtensionKind.LIBRARY && mode != ExtensionModuleMode.ESM) {
            throw IllegalArgumentException("公共库必须使用 ESM 模块模式")
        }
        if (hasDependencies && mode != ExtensionModuleMode.ESM) {
            throw IllegalArgumentException("当前项目已锁定公共库依赖，请先移除所有依赖后再切回 Classic 模式")
        }
        return copy(moduleMode = mode)
    }

    fun changeSummary(baseline: ProjectWorkspaceDraft): ProjectChangeSummary {
        val addedFiles = files.keys.count { it !in baseline.files }
        val deletedFiles = baseline.files.keys.count { it !in files }
        val modifiedFiles = files.count { (path, content) ->
            path in baseline.files && baseline.files[path] != content
        }
        val addedDirs = allDirectories.count { it !in baseline.allDirectories }
        val deletedDirs = baseline.allDirectories.count { it !in allDirectories }
        val pathsChanged = addedFiles > 0 || deletedFiles > 0
        return ProjectChangeSummary(
            addedFiles = addedFiles,
            modifiedFiles = modifiedFiles,
            deletedFiles = deletedFiles,
            addedDirectories = addedDirs,
            deletedDirectories = deletedDirs,
            entryChanged = entry != baseline.entry,
            moduleModeChanged = moduleMode != baseline.moduleMode,
            pathsChanged = pathsChanged,
        )
    }

    fun applyTo(editor: ExtensionProjectEditor, baseline: ProjectWorkspaceDraft) {
        val oldFiles = baseline.files
        val oldAllDirs = baseline.allDirectories
        val newAllDirs = allDirectories

        // Pass A: resolve file <-> directory type flips first so subsequent creates never collide.
        for (oldFile in oldFiles.keys) {
            if (oldFile !in files && oldFile in newAllDirs && editor.readFile(oldFile) != null) {
                editor.delete(oldFile)
            }
        }
        for (oldDir in (oldAllDirs - newAllDirs).sortedBy { it.count { ch -> ch == '/' } }) {
            if (oldDir in files && editor.pathsAt(oldDir).any { it.isDirectory && it.path == oldDir }) {
                editor.delete(oldDir)
            }
        }

        // Pass B: write modified files and create new files before deleting removed ones,
        // so renaming within a folder does not spuriously mark the parent as an explicit empty dir.
        for ((path, content) in files) {
            if (editor.readFile(path) != null) {
                if (editor.readFile(path) != content) {
                    editor.writeFile(path, content)
                }
            } else {
                editor.createFile(path, content)
            }
        }

        // Pass C: remove deleted files.
        for (oldFile in oldFiles.keys) {
            if (oldFile !in files && editor.readFile(oldFile) != null) {
                editor.delete(oldFile)
            }
        }

        // Pass D: synchronize explicit directories.
        for (staleDir in (oldAllDirs - newAllDirs).sortedByDescending { it.count { ch -> ch == '/' } }) {
            if (staleDir !in files && editor.pathsAt(staleDir).any { it.isDirectory && it.path == staleDir }) {
                editor.delete(staleDir)
            }
        }
        for (dir in directories.sortedBy { it.count { ch -> ch == '/' } }) {
            if (editor.pathsAt(dir).isEmpty()) {
                editor.createDirectory(dir)
            }
        }

        // Pass E: update entry and module mode.
        if (editor.manifest.entry != entry) {
            editor.setEntry(entry)
        }
        if (editor.manifest.moduleMode != moduleMode) {
            editor.manifest = editor.manifest.copy(moduleMode = moduleMode)
        }
    }

    private fun requireVacant(path: String) {
        validateProjectPathFriendly(path)
        require(path !in files && path !in allDirectories) { "路径已存在：$path" }
        require(files.keys.none { path.startsWith("$it/") }) { "上级路径已是文件，无法创建：$path" }
    }

    companion object {
        fun fromExtension(extension: InstalledExtension): ProjectWorkspaceDraft {
            val files = linkedMapOf<String, String>()
            for (node in extension.fileTree()) {
                if (!node.isDirectory) {
                    files[node.path] = requireNotNull(extension.readFile(node.path))
                }
            }
            return ProjectWorkspaceDraft(
                entry = extension.manifest.entry,
                moduleMode = extension.manifest.moduleMode,
                files = files,
                directories = extension.directories,
            )
        }

        fun normalizeUserPath(raw: String): String =
            raw.trim().removePrefix("./").trim('/')

        fun validateProjectPathFriendly(path: String) {
            if (path.isBlank()) throw IllegalArgumentException("请输入路径名称")
            val topSegment = path.substringBefore('/').lowercase()
            if (topSegment in setOf("manifest.json", "package.json", ".rikka", "@lib")) {
                throw IllegalArgumentException("「$topSegment」为系统保留名称，不能作为路径开头")
            }
            if ('\\' in path || ':' in path || path.any(Char::isISOControl)) {
                throw IllegalArgumentException("路径不能包含反斜杠、冒号或控制字符")
            }
            val segments = path.split('/')
            if (segments.any { it.isBlank() || it == "." || it == ".." }) {
                throw IllegalArgumentException("路径格式无效（不能包含空段、. 或 ..）")
            }
            if (path.length > MAX_PROJECT_PATH_LENGTH ||
                path.encodeToByteArray(throwOnInvalidSequence = true).size > MAX_PROJECT_PATH_LENGTH
            ) {
                throw IllegalArgumentException("路径过长")
            }
            validateProjectPath(path)
        }
    }
}

internal data class ProjectDirectoryEntry(
    val path: String,
    val name: String,
    val isDirectory: Boolean,
    val isEntry: Boolean,
    val containsEntry: Boolean,
    val nestedFileCount: Int,
    val nestedDirCount: Int,
    val isAdded: Boolean,
    val isModified: Boolean,
)

internal data class ProjectChangeSummary(
    val addedFiles: Int,
    val modifiedFiles: Int,
    val deletedFiles: Int,
    val addedDirectories: Int,
    val deletedDirectories: Int,
    val entryChanged: Boolean,
    val moduleModeChanged: Boolean,
    val pathsChanged: Boolean,
) {
    val hasChanges: Boolean
        get() = addedFiles > 0 || modifiedFiles > 0 || deletedFiles > 0 ||
            addedDirectories > 0 || deletedDirectories > 0 || entryChanged || moduleModeChanged

    fun describe(): String {
        val parts = buildList {
            if (addedFiles > 0) add("新增 $addedFiles 个文件")
            if (modifiedFiles > 0) add("修改 $modifiedFiles 个文件")
            if (deletedFiles > 0) add("删除 $deletedFiles 个文件")
            if (addedDirectories > 0) add("新增 $addedDirectories 个目录")
            if (deletedDirectories > 0) add("删除 $deletedDirectories 个目录")
            if (entryChanged) add("已切换入口")
            if (moduleModeChanged) add("已切换模块模式")
        }
        return parts.joinToString(" · ")
    }
}

internal fun joinProjectPath(directory: String, relative: String): String {
    val cleaned = ProjectWorkspaceDraft.normalizeUserPath(relative)
    return if (directory.isEmpty() || cleaned.isEmpty()) cleaned else "$directory/$cleaned"
}

internal fun resolveMovedPath(current: String, target: String, from: String): String =
    if (current == from || current.startsWith("$from/")) {
        target + current.removePrefix(from)
    } else {
        current
    }

internal fun shortDigest(digest: String): String =
    if (digest.length <= 12) digest else digest.take(12)

internal enum class LockedLibraryStatus {
    UP_TO_DATE,
    UPDATE_AVAILABLE,
    SOURCE_MISSING,
}

internal data class LockedLibraryItemState(
    val id: String,
    val locked: LockedLibrary,
    val installedSource: InstalledExtension?,
    val status: LockedLibraryStatus,
) {
    val sameVersionDigestChanged: Boolean
        get() = status == LockedLibraryStatus.UPDATE_AVAILABLE &&
            installedSource?.manifest?.version == locked.version
}

internal fun resolveLockedLibraryStates(
    host: InstalledExtension,
    allInstalled: List<InstalledExtension>,
): List<LockedLibraryItemState> {
    val librariesById = allInstalled
        .filter { it.manifest.kind == ExtensionKind.LIBRARY }
        .associateBy { it.manifest.id }
    return host.lockedLibraries.entries
        .sortedBy { it.key }
        .map { (id, locked) ->
            val source = librariesById[id]
            val status = when {
                source == null -> LockedLibraryStatus.SOURCE_MISSING
                source.contentDigest != locked.digest -> LockedLibraryStatus.UPDATE_AVAILABLE
                else -> LockedLibraryStatus.UP_TO_DATE
            }
            LockedLibraryItemState(
                id = id,
                locked = locked,
                installedSource = source,
                status = status,
            )
        }
}

internal const val DEFAULT_DIFF_PREVIEW_LINES = 32
internal const val SOURCE_VIEWER_PAGE_LINES = 200
internal const val SOURCE_VIEWER_WRAPPED_LINE_MAX_CHARS = 800
private const val FULL_DIFF_MAX_COMBINED_LINES = 1_600
internal val sha256DigestRegex = Regex("^[0-9a-f]{64}$")

internal data class VerifiedSnapshot(
    val id: String,
    val name: String,
    val version: String,
    val entry: String,
    val digest: String,
    val files: Map<String, String>,
    val directories: Set<String>,
) {
    val sortedPaths: List<String>
        get() = buildList {
            if (entry in files) add(entry)
            addAll(files.keys.filter { it != entry }.sorted())
        }
}

internal enum class SnapshotVerificationFailureReason {
    INVALID_DIGEST,
    NOT_FOUND,
    DIGEST_MISMATCH,
    VERSION_MISMATCH,
    CORRUPTED_SNAPSHOT,
}

internal sealed interface SnapshotVerificationResult {
    data class Verified(val snapshot: VerifiedSnapshot) : SnapshotVerificationResult

    data class Unverified(
        val reason: SnapshotVerificationFailureReason,
        val expectedDigest: String?,
        val expectedVersion: String?,
        val currentVersion: String? = null,
        val currentDigest: String? = null,
    ) : SnapshotVerificationResult
}

internal fun verifyLockedLibrarySnapshot(
    locked: LockedLibrary,
    expectedDigest: String = locked.digest,
    expectedVersion: String? = null,
): SnapshotVerificationResult {
    if (!sha256DigestRegex.matches(expectedDigest)) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
        )
    }
    if (locked.manifest.kind != ExtensionKind.LIBRARY) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
        )
    }
    val actualDigest = projectDigest(locked.manifest, locked.source, locked.files, locked.directories)
    if (actualDigest != locked.digest) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
            currentVersion = locked.manifest.version,
            currentDigest = actualDigest,
        )
    }
    if (actualDigest != expectedDigest) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.DIGEST_MISMATCH,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
            currentVersion = locked.manifest.version,
            currentDigest = actualDigest,
        )
    }
    if (expectedVersion != null && locked.manifest.version != expectedVersion) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.VERSION_MISMATCH,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
            currentVersion = locked.manifest.version,
            currentDigest = actualDigest,
        )
    }
    return SnapshotVerificationResult.Verified(
        VerifiedSnapshot(
            id = locked.id,
            name = locked.manifest.name,
            version = locked.manifest.version,
            entry = locked.manifest.entry,
            digest = actualDigest,
            files = snapshotFileMap(locked.manifest.entry, locked.source, locked.files),
            directories = locked.directories,
        ),
    )
}

internal fun verifyInstalledLibrarySnapshot(
    library: InstalledExtension,
    expectedDigest: String = library.contentDigest,
    expectedVersion: String? = null,
): SnapshotVerificationResult {
    if (!sha256DigestRegex.matches(expectedDigest)) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
        )
    }
    if (library.manifest.kind != ExtensionKind.LIBRARY) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
        )
    }
    val actualDigest = projectDigest(library.manifest, library.scriptSource, library.files, library.directories)
    if (actualDigest != expectedDigest) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.DIGEST_MISMATCH,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
            currentVersion = library.manifest.version,
            currentDigest = actualDigest,
        )
    }
    if (expectedVersion != null && library.manifest.version != expectedVersion) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.VERSION_MISMATCH,
            expectedDigest = expectedDigest,
            expectedVersion = expectedVersion,
            currentVersion = library.manifest.version,
            currentDigest = actualDigest,
        )
    }
    return SnapshotVerificationResult.Verified(
        VerifiedSnapshot(
            id = library.manifest.id,
            name = library.manifest.name,
            version = library.manifest.version,
            entry = library.manifest.entry,
            digest = actualDigest,
            files = snapshotFileMap(library.manifest.entry, library.scriptSource, library.files),
            directories = library.directories,
        ),
    )
}

internal fun verifyExtensionPackageSnapshot(
    extension: InstalledExtension,
    expectedDigest: String = extension.contentDigest,
): SnapshotVerificationResult {
    if (!sha256DigestRegex.matches(expectedDigest)) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            expectedDigest = expectedDigest,
            expectedVersion = extension.manifest.version,
        )
    }
    val actualDigest = projectDigest(
        extension.manifest,
        extension.scriptSource,
        extension.files,
        extension.directories,
        extension.lockedLibraries,
    )
    if (actualDigest != expectedDigest) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.DIGEST_MISMATCH,
            expectedDigest = expectedDigest,
            expectedVersion = extension.manifest.version,
            currentVersion = extension.manifest.version,
            currentDigest = actualDigest,
        )
    }
    return SnapshotVerificationResult.Verified(
        VerifiedSnapshot(
            id = extension.manifest.id,
            name = extension.manifest.name,
            version = extension.manifest.version,
            entry = extension.manifest.entry,
            digest = actualDigest,
            files = snapshotFileMap(extension.manifest.entry, extension.scriptSource, extension.files),
            directories = extension.directories,
        ),
    )
}

/**
 * 严格按所审 SHA-256 摘要查找并校验公共库源码快照。
 * 仅返回重新计算摘要后与 [expectedDigest] 完全一致的副本，绝不回退展示本地其他版本。
 */
internal fun resolveVerifiedLibrarySnapshot(
    libraryId: String,
    expectedDigest: String?,
    expectedVersion: String?,
    installedLibraries: List<InstalledExtension>,
    hostLockedLibraries: Map<String, LockedLibrary> = emptyMap(),
): SnapshotVerificationResult {
    val cleanDigest = expectedDigest?.trim()
    if (cleanDigest.isNullOrEmpty() || !sha256DigestRegex.matches(cleanDigest)) {
        return SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            expectedDigest = cleanDigest,
            expectedVersion = expectedVersion,
        )
    }

    val lockedCandidate = hostLockedLibraries[libraryId]
    val lockedResult = lockedCandidate?.let {
        verifyLockedLibrarySnapshot(it, expectedDigest = cleanDigest, expectedVersion = expectedVersion)
    }
    if (lockedResult is SnapshotVerificationResult.Verified) {
        return lockedResult
    }

    val installedCandidate = installedLibraries.firstOrNull {
        it.manifest.id == libraryId && it.manifest.kind == ExtensionKind.LIBRARY
    }
    val installedResult = installedCandidate?.let {
        verifyInstalledLibrarySnapshot(it, expectedDigest = cleanDigest, expectedVersion = expectedVersion)
    }
    if (installedResult is SnapshotVerificationResult.Verified) {
        return installedResult
    }

    return installedResult
        ?: lockedResult?.takeIf {
            it is SnapshotVerificationResult.Unverified &&
                it.reason == SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT
        }
        ?: SnapshotVerificationResult.Unverified(
            reason = SnapshotVerificationFailureReason.NOT_FOUND,
            expectedDigest = cleanDigest,
            expectedVersion = expectedVersion,
        )
}

internal fun formatSnapshotVerificationFailureMessage(
    failure: SnapshotVerificationResult.Unverified,
): String = when (failure.reason) {
    SnapshotVerificationFailureReason.INVALID_DIGEST ->
        "缺少或包含无效的 64 位 SHA-256 摘要，无法验证公共库源码快照。"

    SnapshotVerificationFailureReason.NOT_FOUND -> {
        val digestNote = failure.expectedDigest?.takeIf { it.isNotBlank() }?.let { "（${shortDigest(it)}）" }.orEmpty()
        "本地未找到与所审摘要$digestNote 完全相符的公共库快照（源库可能未安装、已更新或已删除），无法展示源码。"
    }

    SnapshotVerificationFailureReason.DIGEST_MISMATCH -> {
        val currentInfo = buildList {
            failure.currentVersion?.takeIf { it.isNotBlank() }?.let { add("v$it") }
            failure.currentDigest?.takeIf { it.isNotBlank() }?.let { add(shortDigest(it)) }
        }.joinToString(" · ")
        val expectedNote = failure.expectedDigest?.takeIf { it.isNotBlank() }?.let(::shortDigest) ?: "未知"
        if (currentInfo.isNotEmpty()) {
            "本地当前公共库（$currentInfo）与所审摘要（$expectedNote）不一致；为避免误展示其他版本源码，已阻止查看。"
        } else {
            "本地公共库与所审摘要（$expectedNote）不一致；为避免误展示其他版本源码，已阻止查看。"
        }
    }

    SnapshotVerificationFailureReason.VERSION_MISMATCH -> {
        val expectedVer = failure.expectedVersion?.let { "v$it" } ?: "未知"
        val currentVer = failure.currentVersion?.let { "v$it" } ?: "未知"
        "请求版本号（$expectedVer）与本地摘要对应版本（$currentVer）不一致，已阻止展示源码。"
    }

    SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT ->
        "快照完整性校验未通过（重新计算的 SHA-256 与声明摘要不符），已阻止展示源码。"
}

internal enum class SnapshotFileChangeKind { ADDED, MODIFIED, REMOVED }

internal data class DiffLine(
    val prefix: Char,
    val text: String,
)

internal fun countLogicalLines(text: String?): Int =
    if (text.isNullOrEmpty()) 0 else text.lines().size

internal data class SourceDisplayLine(
    val lineNumber: Int,
    val text: String,
    val isContinuation: Boolean = false,
    val diffPrefix: Char? = null,
)

internal data class SourceFilePage(
    val pageIndex: Int,
    val totalPages: Int,
    val startLine: Int,
    val endLine: Int,
    val totalLines: Int,
    val totalChars: Int,
    val lines: List<SourceDisplayLine>,
) {
    val hasPrevious: Boolean get() = pageIndex > 0
    val hasNext: Boolean get() = pageIndex + 1 < totalPages
}

internal fun paginateSourceLines(
    content: String,
    pageIndex: Int,
    pageSize: Int = SOURCE_VIEWER_PAGE_LINES,
    maxCharsPerSegment: Int = SOURCE_VIEWER_WRAPPED_LINE_MAX_CHARS,
): SourceFilePage {
    val safePageSize = pageSize.coerceAtLeast(1)
    if (content.isEmpty()) {
        return SourceFilePage(
            pageIndex = 0,
            totalPages = 1,
            startLine = 0,
            endLine = 0,
            totalLines = 0,
            totalChars = 0,
            lines = emptyList(),
        )
    }
    val rawLines = content.lines()
    val totalLines = rawLines.size
    val totalPages = ((totalLines - 1) / safePageSize) + 1
    val clampedPage = pageIndex.coerceIn(0, totalPages - 1)
    val startIdx = clampedPage * safePageSize
    val endIdxExclusive = minOf(startIdx + safePageSize, totalLines)
    val displayLines = buildList(endIdxExclusive - startIdx) {
        for (idx in startIdx until endIdxExclusive) {
            val lineNumber = idx + 1
            val chunks = chunkDiffLineForWrap(rawLines[idx], maxCharsPerSegment)
            chunks.forEachIndexed { chunkIdx, chunk ->
                add(
                    SourceDisplayLine(
                        lineNumber = lineNumber,
                        text = chunk,
                        isContinuation = chunkIdx > 0,
                    ),
                )
            }
        }
    }
    return SourceFilePage(
        pageIndex = clampedPage,
        totalPages = totalPages,
        startLine = startIdx + 1,
        endLine = endIdxExclusive,
        totalLines = totalLines,
        totalChars = content.length,
        lines = displayLines,
    )
}

internal data class FullDiffComputation(
    val lines: List<DiffLine>,
    val tooLargeForUnifiedDiff: Boolean = false,
)

internal fun computeFullDiffLines(oldText: String, newText: String): FullDiffComputation {
    val oldLines = oldText.lines()
    val newLines = newText.lines()
    if (oldLines.size + newLines.size > FULL_DIFF_MAX_COMBINED_LINES) {
        return FullDiffComputation(lines = emptyList(), tooLargeForUnifiedDiff = true)
    }
    val patch = DiffUtils.diff(oldLines, newLines)
    val result = mutableListOf<DiffLine>()
    for (delta in patch.deltas) {
        val oldStart = delta.source.position
        val newStart = delta.target.position
        result += DiffLine('@', "@@ -${oldStart + 1} +${newStart + 1} @@")
        val beforeStart = (oldStart - 2).coerceAtLeast(0)
        for (ctxIdx in beforeStart until oldStart) {
            result += DiffLine(' ', oldLines[ctxIdx])
        }
        when (delta.type) {
            DeltaType.DELETE, DeltaType.CHANGE -> {
                for (line in delta.source.lines) {
                    result += DiffLine('-', line)
                }
            }
            else -> Unit
        }
        when (delta.type) {
            DeltaType.INSERT, DeltaType.CHANGE -> {
                for (line in delta.target.lines) {
                    result += DiffLine('+', line)
                }
            }
            else -> Unit
        }
        val afterStart = oldStart + delta.source.size()
        val afterEnd = minOf(afterStart + 2, oldLines.size)
        for (ctxIdx in afterStart until afterEnd) {
            result += DiffLine(' ', oldLines[ctxIdx])
        }
    }
    return FullDiffComputation(lines = result, tooLargeForUnifiedDiff = false)
}

internal fun paginateDiffLines(
    diffLines: List<DiffLine>,
    pageIndex: Int,
    pageSize: Int = SOURCE_VIEWER_PAGE_LINES,
    maxCharsPerSegment: Int = SOURCE_VIEWER_WRAPPED_LINE_MAX_CHARS,
): SourceFilePage {
    val safePageSize = pageSize.coerceAtLeast(1)
    if (diffLines.isEmpty()) {
        return SourceFilePage(
            pageIndex = 0,
            totalPages = 1,
            startLine = 0,
            endLine = 0,
            totalLines = 0,
            totalChars = 0,
            lines = emptyList(),
        )
    }
    val totalLines = diffLines.size
    val totalPages = ((totalLines - 1) / safePageSize) + 1
    val clampedPage = pageIndex.coerceIn(0, totalPages - 1)
    val startIdx = clampedPage * safePageSize
    val endIdxExclusive = minOf(startIdx + safePageSize, totalLines)
    val totalChars = diffLines.sumOf { it.text.length }
    val displayLines = buildList(endIdxExclusive - startIdx) {
        for (idx in startIdx until endIdxExclusive) {
            val line = diffLines[idx]
            val chunks = chunkDiffLineForWrap(line.text, maxCharsPerSegment)
            chunks.forEachIndexed { chunkIdx, chunk ->
                add(
                    SourceDisplayLine(
                        lineNumber = idx + 1,
                        text = chunk,
                        isContinuation = chunkIdx > 0,
                        diffPrefix = line.prefix,
                    ),
                )
            }
        }
    }
    return SourceFilePage(
        pageIndex = clampedPage,
        totalPages = totalPages,
        startLine = startIdx + 1,
        endLine = endIdxExclusive,
        totalLines = totalLines,
        totalChars = totalChars,
        lines = displayLines,
    )
}

internal data class SnapshotFileDiff(
    val path: String,
    val kind: SnapshotFileChangeKind,
    val oldContent: String?,
    val newContent: String?,
    val diffLines: List<DiffLine>,
    val truncated: Boolean = false,
    val oldLineCount: Int = countLogicalLines(oldContent),
    val newLineCount: Int = countLogicalLines(newContent),
)

internal data class LibrarySnapshotReview(
    val libraryId: String,
    val name: String,
    val description: String,
    val oldVersion: String?,
    val newVersion: String,
    val oldDigest: String?,
    val newDigest: String,
    val oldEntry: String?,
    val newEntry: String,
    val fileDiffs: List<SnapshotFileDiff>,
    val addedDirectories: List<String>,
    val removedDirectories: List<String>,
    val targetSnapshot: SnapshotVerificationResult,
    val previousSnapshot: SnapshotVerificationResult? = null,
    val unchangedPaths: List<String> = emptyList(),
) {
    val isUpgrade: Boolean get() = oldDigest != null
    val sameVersionDigestChanged: Boolean
        get() = oldVersion != null && oldVersion == newVersion && oldDigest != newDigest
}

internal fun buildLibrarySnapshotReview(
    locked: LockedLibrary?,
    target: InstalledExtension,
): LibrarySnapshotReview {
    val targetVerification = verifyInstalledLibrarySnapshot(target, expectedDigest = target.contentDigest)
    val previousVerification = locked?.let { verifyLockedLibrarySnapshot(it, expectedDigest = it.digest) }
    val oldFiles = (previousVerification as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty()
    val newFiles = (targetVerification as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty()
    val oldDirs = (previousVerification as? SnapshotVerificationResult.Verified)
        ?.let { projectDirectories(oldFiles.keys, it.snapshot.directories) }
        .orEmpty()
    val newDirs = (targetVerification as? SnapshotVerificationResult.Verified)
        ?.let { projectDirectories(newFiles.keys, it.snapshot.directories) }
        .orEmpty()
    val diffs = computeFileDiffs(oldFiles, newFiles)
    val changedPaths = diffs.mapTo(mutableSetOf()) { it.path }
    val unchangedPaths = newFiles.keys.filter { it !in changedPaths }.sorted()

    return LibrarySnapshotReview(
        libraryId = target.manifest.id,
        name = target.manifest.name,
        description = target.manifest.description,
        oldVersion = locked?.version,
        newVersion = target.manifest.version,
        oldDigest = locked?.digest,
        newDigest = target.contentDigest,
        oldEntry = locked?.manifest?.entry,
        newEntry = target.manifest.entry,
        fileDiffs = diffs,
        addedDirectories = (newDirs - oldDirs).sorted(),
        removedDirectories = (oldDirs - newDirs).sorted(),
        targetSnapshot = targetVerification,
        previousSnapshot = previousVerification,
        unchangedPaths = unchangedPaths,
    )
}

internal enum class ReviewLibraryChangeKind { ADDED, UPDATED, UNCHANGED, REMOVED }

internal data class ReviewLibraryEntry(
    val id: String,
    val name: String,
    val changeKind: ReviewLibraryChangeKind,
    val oldVersion: String?,
    val newVersion: String?,
    val oldDigest: String?,
    val newDigest: String?,
    val fileDiffs: List<SnapshotFileDiff>,
    val oldSnapshot: SnapshotVerificationResult? = null,
    val newSnapshot: SnapshotVerificationResult? = null,
) {
    val sameVersionDigestChanged: Boolean
        get() = changeKind == ReviewLibraryChangeKind.UPDATED &&
            oldVersion != null && oldVersion == newVersion && oldDigest != newDigest
}

internal data class ExtensionReviewSummary(
    val preview: InstalledExtension,
    val current: InstalledExtension?,
    val addedCapabilities: Set<ExtensionCapability>,
    val addedKvPermission: Boolean,
    val addedDomains: List<String>,
    val addedImageDomains: List<String>,
    val addedBackgroundHttp: Boolean,
    val libraryChanges: List<ReviewLibraryEntry>,
    val fileCount: Int,
    val directoryCount: Int,
    val previewSnapshot: SnapshotVerificationResult = verifyExtensionPackageSnapshot(preview),
    val currentSnapshot: SnapshotVerificationResult? = current?.let(::verifyExtensionPackageSnapshot),
    val previewFileDiffs: List<SnapshotFileDiff> = emptyList(),
) {
    val isUpdate: Boolean get() = current != null
    val isSameContent: Boolean get() = current != null && current.contentDigest == preview.contentDigest
    val sameVersionDigestChanged: Boolean
        get() = current != null &&
            current.manifest.version == preview.manifest.version &&
            current.contentDigest != preview.contentDigest

    val hasPermissionExpansion: Boolean
        get() = addedKvPermission || addedDomains.isNotEmpty() || addedImageDomains.isNotEmpty() || addedBackgroundHttp

    val hasCapabilityExpansion: Boolean
        get() = addedCapabilities.isNotEmpty()

    val hasLibraryAdditionsOrUpdates: Boolean
        get() = libraryChanges.any {
            it.changeKind == ReviewLibraryChangeKind.ADDED || it.changeKind == ReviewLibraryChangeKind.UPDATED
        }

    val requiresExplicitAck: Boolean
        get() = hasPermissionExpansion || hasCapabilityExpansion || hasLibraryAdditionsOrUpdates
}

internal fun buildExtensionReviewSummary(
    preview: InstalledExtension,
    current: InstalledExtension? = null,
): ExtensionReviewSummary {
    val existingCaps = current?.manifest?.capabilities.orEmpty()
    val existingKv = current?.manifest?.permissions?.kv == true
    val existingDomains = current?.manifest?.permissions?.allowedDomains.orEmpty().toSet()

    val addedCapabilities = preview.manifest.capabilities - existingCaps
    val addedKvPermission = preview.manifest.permissions.kv && !existingKv
    val addedDomains = preview.manifest.permissions.allowedDomains.filter { it !in existingDomains }
    val existingImageDomains = current?.manifest?.permissions?.allowedImageDomains.orEmpty().toSet()
    val addedImageDomains = preview.manifest.permissions.allowedImageDomains.filter { it !in existingImageDomains }
    val addedBackgroundHttp = preview.manifest.permissions.allowBackgroundHttp &&
        current?.manifest?.permissions?.allowBackgroundHttp != true

    val previewSnapshot = verifyExtensionPackageSnapshot(preview)
    val currentSnapshot = current?.let(::verifyExtensionPackageSnapshot)
    val previewFileDiffs = computeFileDiffs(
        (currentSnapshot as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty(),
        (previewSnapshot as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty(),
    )

    val oldLocks = current?.lockedLibraries.orEmpty()
    val newLocks = preview.lockedLibraries
    val allLibIds = (oldLocks.keys + newLocks.keys).sorted()
    val libraryChanges = allLibIds.map { id ->
        val oldLock = oldLocks[id]
        val newLock = newLocks[id]
        val oldVerified = oldLock?.let { verifyLockedLibrarySnapshot(it, expectedDigest = it.digest) }
        val newVerified = newLock?.let { verifyLockedLibrarySnapshot(it, expectedDigest = it.digest) }
        val oldFiles = (oldVerified as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty()
        val newFiles = (newVerified as? SnapshotVerificationResult.Verified)?.snapshot?.files.orEmpty()
        when {
            oldLock == null && newLock != null -> ReviewLibraryEntry(
                id = id,
                name = newLock.manifest.name,
                changeKind = ReviewLibraryChangeKind.ADDED,
                oldVersion = null,
                newVersion = newLock.version,
                oldDigest = null,
                newDigest = newLock.digest,
                fileDiffs = computeFileDiffs(emptyMap(), newFiles),
                oldSnapshot = null,
                newSnapshot = newVerified,
            )

            oldLock != null && newLock == null -> ReviewLibraryEntry(
                id = id,
                name = oldLock.manifest.name,
                changeKind = ReviewLibraryChangeKind.REMOVED,
                oldVersion = oldLock.version,
                newVersion = null,
                oldDigest = oldLock.digest,
                newDigest = null,
                fileDiffs = emptyList(),
                oldSnapshot = oldVerified,
                newSnapshot = null,
            )

            oldLock != null && newLock != null -> {
                val changed = oldLock.digest != newLock.digest
                ReviewLibraryEntry(
                    id = id,
                    name = newLock.manifest.name,
                    changeKind = if (changed) ReviewLibraryChangeKind.UPDATED else ReviewLibraryChangeKind.UNCHANGED,
                    oldVersion = oldLock.version,
                    newVersion = newLock.version,
                    oldDigest = oldLock.digest,
                    newDigest = newLock.digest,
                    fileDiffs = if (changed) {
                        computeFileDiffs(oldFiles, newFiles)
                    } else {
                        emptyList()
                    },
                    oldSnapshot = oldVerified,
                    newSnapshot = newVerified,
                )
            }

            else -> error("Unreachable library entry state")
        }
    }

    return ExtensionReviewSummary(
        preview = preview,
        current = current,
        addedCapabilities = addedCapabilities,
        addedKvPermission = addedKvPermission,
        addedDomains = addedDomains,
        addedImageDomains = addedImageDomains,
        addedBackgroundHttp = addedBackgroundHttp,
        libraryChanges = libraryChanges,
        fileCount = preview.files.size + 1,
        directoryCount = preview.directories.size,
        previewSnapshot = previewSnapshot,
        currentSnapshot = currentSnapshot,
        previewFileDiffs = previewFileDiffs,
    )
}

internal fun snapshotFileMap(
    entry: String,
    source: String,
    files: Map<String, String>,
): Map<String, String> = buildMap {
    put(entry, source)
    putAll(files)
}

internal fun computeFileDiffs(
    oldFiles: Map<String, String>,
    newFiles: Map<String, String>,
    previewMaxLines: Int = DEFAULT_DIFF_PREVIEW_LINES,
): List<SnapshotFileDiff> {
    val maxLines = previewMaxLines.coerceAtLeast(1)
    val allPaths = (oldFiles.keys + newFiles.keys).sorted()
    val diffs = mutableListOf<SnapshotFileDiff>()
    for (path in allPaths) {
        val oldText = oldFiles[path]
        val newText = newFiles[path]
        when {
            oldText == null && newText != null -> {
                val lines = if (newText.isEmpty()) emptyList() else newText.lines()
                val truncated = lines.size > maxLines
                diffs += SnapshotFileDiff(
                    path = path,
                    kind = SnapshotFileChangeKind.ADDED,
                    oldContent = null,
                    newContent = newText,
                    diffLines = lines.take(maxLines).map { DiffLine('+', it) },
                    truncated = truncated,
                    oldLineCount = 0,
                    newLineCount = lines.size,
                )
            }

            oldText != null && newText == null -> {
                val lines = if (oldText.isEmpty()) emptyList() else oldText.lines()
                val truncated = lines.size > maxLines
                diffs += SnapshotFileDiff(
                    path = path,
                    kind = SnapshotFileChangeKind.REMOVED,
                    oldContent = oldText,
                    newContent = null,
                    diffLines = lines.take(maxLines).map { DiffLine('-', it) },
                    truncated = truncated,
                    oldLineCount = lines.size,
                    newLineCount = 0,
                )
            }

            oldText != null && newText != null && oldText != newText -> {
                val (lines, truncated) = buildUnifiedDiffLines(oldText, newText, maxLines)
                diffs += SnapshotFileDiff(
                    path = path,
                    kind = SnapshotFileChangeKind.MODIFIED,
                    oldContent = oldText,
                    newContent = newText,
                    diffLines = lines,
                    truncated = truncated,
                    oldLineCount = countLogicalLines(oldText),
                    newLineCount = countLogicalLines(newText),
                )
            }
        }
    }
    return diffs
}

private fun buildUnifiedDiffLines(
    oldText: String,
    newText: String,
    maxLines: Int,
): Pair<List<DiffLine>, Boolean> {
    val oldLines = oldText.lines()
    val newLines = newText.lines()
    if (oldLines.size + newLines.size > 1_200) {
        val half = (maxLines / 2).coerceAtLeast(1)
        val fallback = buildList {
            oldLines.take(half).forEach { add(DiffLine('-', it)) }
            newLines.take(maxLines - size).forEach { add(DiffLine('+', it)) }
        }
        return fallback to true
    }
    val patch = DiffUtils.diff(oldLines, newLines)
    val result = mutableListOf<DiffLine>()
    var truncated = false
    for (delta in patch.deltas) {
        if (result.size >= maxLines) {
            truncated = true
            break
        }
        val oldStart = delta.source.position
        val newStart = delta.target.position
        result += DiffLine('@', "@@ -${oldStart + 1} +${newStart + 1} @@")
        if (oldStart > 0 && result.size < maxLines) {
            result += DiffLine(' ', oldLines[oldStart - 1])
        }
        when (delta.type) {
            DeltaType.DELETE, DeltaType.CHANGE -> {
                for (line in delta.source.lines) {
                    if (result.size >= maxLines) {
                        truncated = true
                        break
                    }
                    result += DiffLine('-', line)
                }
            }
            else -> Unit
        }
        when (delta.type) {
            DeltaType.INSERT, DeltaType.CHANGE -> {
                for (line in delta.target.lines) {
                    if (result.size >= maxLines) {
                        truncated = true
                        break
                    }
                    result += DiffLine('+', line)
                }
            }
            else -> Unit
        }
        val afterIdx = oldStart + delta.source.size()
        if (afterIdx < oldLines.size && result.size < maxLines) {
            result += DiffLine(' ', oldLines[afterIdx])
        }
    }
    return result to truncated
}

internal data class StarterProjectSpec(
    val manifest: ExtensionManifest,
    val entrySource: String,
    val extraFiles: Map<String, String> = emptyMap(),
    val extraDirectories: Set<String> = emptySet(),
)

internal fun buildStarterProject(
    context: Context,
    id: String,
    name: String,
    description: String,
    kind: ExtensionKind,
    moduleMode: ExtensionModuleMode,
    capabilities: Set<ExtensionCapability>,
    enableKv: Boolean,
    includeSampleFiles: Boolean,
): StarterProjectSpec = buildStarterProjectSpec(
    id = id,
    name = name,
    description = description,
    kind = kind,
    moduleMode = moduleMode,
    capabilities = capabilities,
    enableKv = enableKv,
    includeSampleFiles = includeSampleFiles,
    commandDescription = context.getString(R.string.ex_ext_starter_command_description),
    commandUsage = context.getString(R.string.ex_ext_starter_command_usage),
)

internal fun buildStarterProjectSpec(
    id: String,
    name: String,
    description: String,
    kind: ExtensionKind,
    moduleMode: ExtensionModuleMode,
    capabilities: Set<ExtensionCapability>,
    enableKv: Boolean,
    includeSampleFiles: Boolean,
    commandDescription: String = "示例斜杠命令",
    commandUsage: String = "[文本]",
): StarterProjectSpec {
    if (kind == ExtensionKind.LIBRARY) {
        val manifest = ExtensionManifest(
            id = id,
            name = name,
            version = "1.0.0",
            description = description,
            entry = "main.js",
            kind = ExtensionKind.LIBRARY,
            moduleMode = ExtensionModuleMode.ESM,
        )
        return if (includeSampleFiles) {
            StarterProjectSpec(
                manifest = manifest,
                entrySource = buildString {
                    appendLine("// 公共库：$name ($id)")
                    appendLine("// 宿主脚本锁定此库后，可通过以下方式导入公开函数：")
                    appendLine("// import { greet, formatLabel } from '@lib/$id';")
                    appendLine()
                    appendLine("export { formatLabel } from './src/format.js';")
                    appendLine()
                    appendLine("export function greet(target = '世界') {")
                    appendLine("    return '你好，' + String(target) + '！';")
                    appendLine("}")
                },
                extraFiles = mapOf(
                    "src/format.js" to buildString {
                        appendLine("export function formatLabel(title, value) {")
                        appendLine("    return String(title) + '：' + String(value);")
                        appendLine("}")
                    },
                ),
            )
        } else {
            StarterProjectSpec(
                manifest = manifest,
                entrySource = buildString {
                    appendLine("// 公共库：$name ($id)")
                    appendLine("// 宿主脚本锁定此库后，可通过以下方式导入公开函数：")
                    appendLine("// import { greet } from '@lib/$id';")
                    appendLine()
                    appendLine("export function greet(target = '世界') {")
                    appendLine("    return '你好，' + String(target) + '！';")
                    appendLine("}")
                },
            )
        }
    }

    val commands = if (ExtensionCapability.COMMANDS in capabilities) {
        listOf(
            ExtensionCommandSpec(
                name = "hello",
                description = commandDescription,
                usage = commandUsage,
            ),
        )
    } else {
        emptyList()
    }

    val tools = if (ExtensionCapability.TOOLS in capabilities) {
        listOf(
            ExtensionToolSpec(
                name = "echo_text",
                description = "Echo the input text back with extension metadata.",
                parameters = buildJsonObject {
                    put("text", buildJsonObject { put("type", "string") })
                },
                required = listOf("text"),
            ),
        )
    } else {
        emptyList()
    }

    val manifest = ExtensionManifest(
        id = id,
        name = name,
        version = "1.0.0",
        description = description,
        entry = "main.js",
        capabilities = capabilities,
        permissions = ExtensionPermissions(kv = enableKv),
        tools = tools,
        commands = commands,
        kind = ExtensionKind.SCRIPT,
        moduleMode = moduleMode,
    )

    val isEsm = moduleMode == ExtensionModuleMode.ESM
    val useHelper = isEsm && includeSampleFiles
    val exportPrefix = if (isEsm) "export " else ""

    val sections = mutableListOf<String>()
    sections += buildString {
        appendLine("// $name ($id)")
        if (isEsm) {
            appendLine("// ESM 模块模式：使用 export 导出扩展钩子，可用相对路径拆分文件或通过 @lib/<库ID> 引入公共库")
        }
        if (enableKv) {
            append("// KV 存储已启用：可使用 RikkaExt.kv.get / set / remove / keys")
        } else {
            append("// 可使用 RikkaExt.log(msg) 输出运行日志")
        }
    }

    if (useHelper) {
        sections += "import { formatGreeting } from './src/helper.js';"
    }

    if (ExtensionCapability.RENDER in capabilities) {
        sections += """
            ${exportPrefix}function renderMessage({ text, depth, role }) {
                return text;
            }
        """.trimIndent()
    }

    if (ExtensionCapability.COMMANDS in capabilities) {
        val body = if (useHelper) {
            """
                if (name === 'hello') {
                    const input = String(args || '').trim();
                    RikkaExt.log('执行 /hello' + (input ? ': ' + input : ''));
                    return formatGreeting(input, RikkaExt.extension.name);
                }
                throw new Error('未知命令: ' + name);
            """.trimIndent()
        } else {
            """
                if (name === 'hello') {
                    const input = String(args || '').trim();
                    RikkaExt.log('执行 /hello' + (input ? ': ' + input : ''));
                    return input ? '你好，' + input + '！' : '你好！来自 ' + RikkaExt.extension.name;
                }
                throw new Error('未知命令: ' + name);
            """.trimIndent()
        }
        sections += "${exportPrefix}function runCommand(name, args) {\n${body.prependIndent("    ")}\n}"
    }

    if (ExtensionCapability.CARD_ACTIONS in capabilities) {
        sections += """
            ${exportPrefix}function onCardAction(action, payload) {
                RikkaExt.log('收到卡片动作: ' + action);
                return { ok: true, action, payload };
            }
        """.trimIndent()
    }

    if (ExtensionCapability.AFTER_RESPONSE in capabilities) {
        sections += """
            ${exportPrefix}function onAfterResponse({ text, assistantName, messageCount }) {
                RikkaExt.log('收到回复（' + String(text || '').length + ' 字）');
            }
        """.trimIndent()
    }

    if (ExtensionCapability.PROMPT in capabilities) {
        sections += """
            ${exportPrefix}function buildPrompt({ assistantName, messageCount }) {
                return null;
            }
        """.trimIndent()
    }

    if (ExtensionCapability.TOOLS in capabilities) {
        sections += """
            ${exportPrefix}function runTool(toolName, args) {
                if (toolName === 'echo_text') {
                    return { extension: RikkaExt.extension.id, text: String(args.text ?? '') };
                }
                return { error: 'Unknown tool: ' + toolName };
            }
        """.trimIndent()
    }

    val extraFiles = if (useHelper) {
        mapOf(
            "src/helper.js" to buildString {
                appendLine("export function formatGreeting(input, extensionName) {")
                appendLine("    return input ? '你好，' + input + '！' : '你好！来自 ' + extensionName;")
                appendLine("}")
            },
        )
    } else {
        emptyMap()
    }

    return StarterProjectSpec(
        manifest = manifest,
        entrySource = sections.joinToString("\n\n") + "\n",
        extraFiles = extraFiles,
    )
}
