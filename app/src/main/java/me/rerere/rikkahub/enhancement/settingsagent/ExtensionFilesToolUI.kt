package me.rerere.rikkahub.enhancement.settingsagent

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.util.fastForEachIndexed
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Alert02
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.CheckmarkCircle02
import me.rerere.hugeicons.stroke.File01
import me.rerere.hugeicons.stroke.FolderCode
import me.rerere.hugeicons.stroke.Internet
import me.rerere.hugeicons.stroke.Package
import me.rerere.hugeicons.stroke.Shield01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.enhancement.extensions.SnapshotFileSourceTarget
import me.rerere.rikkahub.enhancement.extensions.SnapshotFileSourceViewerContent
import me.rerere.rikkahub.enhancement.extensions.SnapshotOpenFullSourceChip
import me.rerere.rikkahub.enhancement.extensions.SnapshotVerificationFailureReason
import me.rerere.rikkahub.enhancement.extensions.SnapshotVerificationResult
import me.rerere.rikkahub.enhancement.extensions.VerifiedSnapshot
import me.rerere.rikkahub.enhancement.extensions.countLogicalLines
import me.rerere.rikkahub.enhancement.extensions.formatLineCount
import me.rerere.rikkahub.enhancement.extensions.formatSnapshotVerificationFailureMessage
import me.rerere.rikkahub.enhancement.extensions.resolveVerifiedLibrarySnapshot
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import me.rerere.rikkahub.ui.components.message.tools.ToolDetailHeader
import me.rerere.rikkahub.ui.components.message.tools.ToolExpandToggleRow
import me.rerere.rikkahub.ui.components.message.tools.ToolSegmentedItemSurface
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.ui.components.message.tools.toolDetailSize
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.components.ui.sheetPageTransitionSpec
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.components.DotLoading
import me.rerere.ui.richtext.ExpandableDiffView
import me.rerere.ui.theme.semanticColors
import java.io.IOException

private const val MAX_INLINE_FILE_OPS = 4
private const val MAX_INLINE_DEP_FILES = 4
private const val DEFAULT_EXPANDED_FILE_DIFF_OPS = 2
private const val MAX_INLINE_AFFECTED_PATHS = 2
private const val INLINE_TEXT_EXCERPT_MAX_CHARS = 48

internal const val STALE_TOOL_APPROVAL_CODE = "stale_tool_approval"
internal const val STALE_TOOL_APPROVAL_MESSAGE =
    "扩展或工具自审批后已变更或被停用，为避免执行未审查代码已拦截，请重新发起审批。"

internal enum class ExtensionFileOpType {
    CREATE_PROJECT,
    CREATE_FILE,
    EDIT_FILE,
    CREATE_DIRECTORY,
    MOVE,
    DELETE,
    SET_ENTRY,
    CONVERT_TO_ESM,
    ADD_DEPENDENCY,
    UPDATE_DEPENDENCY,
    REMOVE_DEPENDENCY,
    UNKNOWN,
}

internal data class ExtensionDependencySnapshot(
    val id: String,
    val version: String?,
    val digest: String?,
    val entry: String?,
    val displayName: String? = null,
)

internal data class ExtensionFileEditPreviewItem(
    val index: Int,
    val oldText: String,
    val newText: String,
    val matchOffset: Int? = null,
    val truncated: Boolean = false,
)

internal data class ExtensionFileOpItem(
    val index: Int,
    val opType: ExtensionFileOpType,
    val rawOp: String,
    val relativePath: String? = null,
    val fromPath: String? = null,
    val toPath: String? = null,
    val previousEntry: String? = null,
    val projectKind: String? = null,
    val isDirectory: Boolean? = null,
    val fileCount: Int? = null,
    val directoryCount: Int? = null,
    val affectedPaths: List<String> = emptyList(),
    val affectedPathsTruncated: Boolean = false,
    val beforeLength: Int? = null,
    val afterLength: Int? = null,
    val createdContent: String? = null,
    val deletedContent: String? = null,
    val contentTruncated: Boolean = false,
    val edits: List<ExtensionFileEditPreviewItem> = emptyList(),
    val matchOffsets: List<Int> = emptyList(),
    val changesTruncated: Boolean = false,
    val libraryId: String? = null,
    val previousLibrary: ExtensionDependencySnapshot? = null,
    val targetLibrary: ExtensionDependencySnapshot? = null,
) {
    val isDependencyMutation: Boolean
        get() = opType == ExtensionFileOpType.ADD_DEPENDENCY || opType == ExtensionFileOpType.UPDATE_DEPENDENCY

    val isHighRisk: Boolean
        get() = opType == ExtensionFileOpType.DELETE ||
            opType == ExtensionFileOpType.ADD_DEPENDENCY ||
            opType == ExtensionFileOpType.UPDATE_DEPENDENCY ||
            opType == ExtensionFileOpType.CONVERT_TO_ESM

    val hasExpandableDiff: Boolean
        get() = when (opType) {
            ExtensionFileOpType.CREATE_PROJECT,
            ExtensionFileOpType.CREATE_FILE,
            -> !createdContent.isNullOrEmpty()

            ExtensionFileOpType.DELETE -> !deletedContent.isNullOrEmpty()
            ExtensionFileOpType.EDIT_FILE -> edits.isNotEmpty()
            else -> false
        }
}

internal data class ExtensionGrantSummary(
    val declared: Boolean,
    val capabilities: List<String>,
    val kv: Boolean?,
    val allowedDomains: List<String>,
    val allowedImageDomains: List<String>,
    val allowBackgroundHttp: Boolean?,
) {
    val hasElevatedRisk: Boolean
        get() = kv == true || allowedDomains.isNotEmpty() || allowedImageDomains.isNotEmpty() ||
            allowBackgroundHttp == true || capabilities.isNotEmpty()
}

internal data class HostPermissionSharingRisk(
    val hasNetworkAccess: Boolean,
    val hasKvAccess: Boolean,
    val allowedDomains: List<String>,
    val allowedImageDomains: List<String>,
    val allowBackgroundHttp: Boolean,
    val capabilities: List<String>,
    val dependencyIds: List<String>,
)

internal data class ParsedExtensionFilesBatch(
    val id: String?,
    val displayName: String?,
    val createsProject: Boolean,
    val kind: String?,
    val moduleMode: String?,
    val entry: String?,
    val revision: String?,
    val contentDigest: String?,
    val grants: ExtensionGrantSummary?,
    val operations: List<ExtensionFileOpItem>,
    val detailsTruncated: Boolean,
    val hostPermissionRisk: HostPermissionSharingRisk?,
)

internal sealed interface ExtensionApprovalSimulation {
    data object Idle : ExtensionApprovalSimulation
    data object Loading : ExtensionApprovalSimulation

    data class Ready(
        val report: JsonObject,
        val existing: InstalledExtension? = null,
        val libraryNames: Map<String, String> = emptyMap(),
    ) : ExtensionApprovalSimulation

    data class Failed(
        val errorResult: JsonObject,
        val existing: InstalledExtension? = null,
        val libraryNames: Map<String, String> = emptyMap(),
    ) : ExtensionApprovalSimulation
}

internal enum class DependencyFileAuditStatus {
    ADDED,
    MODIFIED,
    REMOVED,
    UNCHANGED,
    SNAPSHOT,
}

internal data class DependencyAuditFileItem(
    val path: String,
    val status: DependencyFileAuditStatus,
    val isEntry: Boolean,
    val lineCount: Int,
    val oldLineCount: Int? = null,
    val redacted: Boolean,
    val target: SnapshotFileSourceTarget,
)

internal sealed interface DependencySourceInspection {
    data object Loading : DependencySourceInspection

    data class Verified(
        val primaryDigest: String,
        val primaryVersion: String,
        val files: List<DependencyAuditFileItem>,
        val anyRedacted: Boolean,
        val secondaryWarning: String? = null,
    ) : DependencySourceInspection

    data class Unverified(
        val reason: SnapshotVerificationFailureReason,
        val message: String,
    ) : DependencySourceInspection
}

private data class RedactedSnapshotFile(
    val rawPath: String,
    val displayPath: String,
    val rawContent: String,
    val visibleContent: String,
    val lineCount: Int,
    val isEntry: Boolean,
    val redacted: Boolean,
)

private data class RedactedVerifiedSnapshot(
    val id: String,
    val version: String,
    val entry: String,
    val digest: String,
    val filesByRawPath: Map<String, RedactedSnapshotFile>,
    val sortedRawPaths: List<String>,
    val anyRedacted: Boolean,
)

private fun redactVerifiedSnapshotForAiUi(snapshot: VerifiedSnapshot): RedactedVerifiedSnapshot {
    val files = LinkedHashMap<String, RedactedSnapshotFile>(snapshot.files.size)
    var anyRedacted = false
    for (rawPath in snapshot.sortedPaths) {
        val rawContent = snapshot.files[rawPath].orEmpty()
        val displayPath = redactFreeTextSecrets(rawPath)
        val visibleContent = redactFreeTextSecrets(rawContent)
        val fileRedacted = !rawContent.isEditableText(visibleContent) || displayPath != rawPath
        if (fileRedacted) anyRedacted = true
        files[rawPath] = RedactedSnapshotFile(
            rawPath = rawPath,
            displayPath = displayPath,
            rawContent = rawContent,
            visibleContent = visibleContent,
            lineCount = countLogicalLines(visibleContent),
            isEntry = rawPath == snapshot.entry,
            redacted = fileRedacted,
        )
    }
    return RedactedVerifiedSnapshot(
        id = redactFreeTextSecrets(snapshot.id),
        version = redactFreeTextSecrets(snapshot.version),
        entry = redactFreeTextSecrets(snapshot.entry),
        digest = snapshot.digest,
        filesByRawPath = files,
        sortedRawPaths = snapshot.sortedPaths,
        anyRedacted = anyRedacted,
    )
}

/**
 * 仅在 AI 依赖审批/详情面板内按需校验本地公共库快照并生成脱敏后的文件审查模型。
 * 严格要求重新计算的 SHA-256 与所审摘要完全一致，绝不回退展示本地其他版本，也不写入聊天、AI 或日志。
 */
internal fun inspectDependencyOperationSource(
    op: ExtensionFileOpItem,
    hostExtension: InstalledExtension?,
    installedLibraries: List<InstalledExtension>,
): DependencySourceInspection {
    val libraryId = op.libraryId ?: op.targetLibrary?.id ?: op.previousLibrary?.id
    if (libraryId.isNullOrBlank()) {
        return DependencySourceInspection.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            message = "缺少公共库标识，无法验证源码快照。",
        )
    }
    val hostLocks = hostExtension?.lockedLibraries.orEmpty()
    val scopeLabel = "@lib/${redactFreeTextSecrets(libraryId)}"

    return when (op.opType) {
        ExtensionFileOpType.ADD_DEPENDENCY -> {
            val targetResult = resolveVerifiedLibrarySnapshot(
                libraryId = libraryId,
                expectedDigest = op.targetLibrary?.digest,
                expectedVersion = op.targetLibrary?.version,
                installedLibraries = installedLibraries,
                hostLockedLibraries = hostLocks,
            )
            when (targetResult) {
                is SnapshotVerificationResult.Unverified -> DependencySourceInspection.Unverified(
                    reason = targetResult.reason,
                    message = redactFreeTextSecrets(formatSnapshotVerificationFailureMessage(targetResult)),
                )

                is SnapshotVerificationResult.Verified -> {
                    val safe = redactVerifiedSnapshotForAiUi(targetResult.snapshot)
                    val items = safe.sortedRawPaths.map { rawPath ->
                        val file = safe.filesByRawPath.getValue(rawPath)
                        DependencyAuditFileItem(
                            path = file.displayPath,
                            status = DependencyFileAuditStatus.SNAPSHOT,
                            isEntry = file.isEntry,
                            lineCount = file.lineCount,
                            redacted = file.redacted,
                            target = SnapshotFileSourceTarget(
                                path = file.displayPath,
                                scopeLabel = scopeLabel,
                                newContent = file.visibleContent,
                                oldContent = null,
                                newDigest = safe.digest,
                                oldDigest = null,
                                newVersion = safe.version,
                                isEntry = file.isEntry,
                                redacted = file.redacted,
                            ),
                        )
                    }
                    DependencySourceInspection.Verified(
                        primaryDigest = safe.digest,
                        primaryVersion = safe.version,
                        files = items,
                        anyRedacted = safe.anyRedacted,
                    )
                }
            }
        }

        ExtensionFileOpType.REMOVE_DEPENDENCY -> {
            val prevResult = resolveVerifiedLibrarySnapshot(
                libraryId = libraryId,
                expectedDigest = op.previousLibrary?.digest,
                expectedVersion = op.previousLibrary?.version,
                installedLibraries = installedLibraries,
                hostLockedLibraries = hostLocks,
            )
            when (prevResult) {
                is SnapshotVerificationResult.Unverified -> DependencySourceInspection.Unverified(
                    reason = prevResult.reason,
                    message = redactFreeTextSecrets(formatSnapshotVerificationFailureMessage(prevResult)),
                )

                is SnapshotVerificationResult.Verified -> {
                    val safe = redactVerifiedSnapshotForAiUi(prevResult.snapshot)
                    val items = safe.sortedRawPaths.map { rawPath ->
                        val file = safe.filesByRawPath.getValue(rawPath)
                        DependencyAuditFileItem(
                            path = file.displayPath,
                            status = DependencyFileAuditStatus.REMOVED,
                            isEntry = file.isEntry,
                            lineCount = file.lineCount,
                            oldLineCount = file.lineCount,
                            redacted = file.redacted,
                            target = SnapshotFileSourceTarget(
                                path = file.displayPath,
                                scopeLabel = scopeLabel,
                                newContent = null,
                                oldContent = file.visibleContent,
                                newDigest = null,
                                oldDigest = safe.digest,
                                oldVersion = safe.version,
                                isEntry = file.isEntry,
                                redacted = file.redacted,
                            ),
                        )
                    }
                    DependencySourceInspection.Verified(
                        primaryDigest = safe.digest,
                        primaryVersion = safe.version,
                        files = items,
                        anyRedacted = safe.anyRedacted,
                    )
                }
            }
        }

        ExtensionFileOpType.UPDATE_DEPENDENCY -> {
            val targetResult = resolveVerifiedLibrarySnapshot(
                libraryId = libraryId,
                expectedDigest = op.targetLibrary?.digest,
                expectedVersion = op.targetLibrary?.version,
                installedLibraries = installedLibraries,
                hostLockedLibraries = hostLocks,
            )
            when (targetResult) {
                is SnapshotVerificationResult.Unverified -> DependencySourceInspection.Unverified(
                    reason = targetResult.reason,
                    message = redactFreeTextSecrets(formatSnapshotVerificationFailureMessage(targetResult)),
                )

                is SnapshotVerificationResult.Verified -> {
                    val safeTarget = redactVerifiedSnapshotForAiUi(targetResult.snapshot)
                    val prevDigest = op.previousLibrary?.digest
                    val prevResult = prevDigest?.let {
                        resolveVerifiedLibrarySnapshot(
                            libraryId = libraryId,
                            expectedDigest = it,
                            expectedVersion = op.previousLibrary.version,
                            installedLibraries = installedLibraries,
                            hostLockedLibraries = hostLocks,
                        )
                    }
                    val safePrev = (prevResult as? SnapshotVerificationResult.Verified)
                        ?.snapshot
                        ?.let(::redactVerifiedSnapshotForAiUi)
                    val secondaryWarning = when {
                        safePrev != null -> null
                        prevDigest == null -> "缺少变更前旧快照摘要，仅展示已校验的目标快照源码。"
                        else -> "变更前旧快照在本地已不存在或摘要不符，无法对比旧版；仅展示已校验的目标快照源码。"
                    }

                    val rawPaths = linkedSetOf<String>().apply {
                        addAll(safeTarget.sortedRawPaths)
                        safePrev?.sortedRawPaths?.let(::addAll)
                    }
                    val items = rawPaths.map { rawPath ->
                        val newFile = safeTarget.filesByRawPath[rawPath]
                        val oldFile = safePrev?.filesByRawPath?.get(rawPath)
                        val status = when {
                            safePrev == null -> DependencyFileAuditStatus.SNAPSHOT
                            oldFile == null && newFile != null -> DependencyFileAuditStatus.ADDED
                            oldFile != null && newFile == null -> DependencyFileAuditStatus.REMOVED
                            oldFile != null && newFile != null && oldFile.rawContent != newFile.rawContent ->
                                DependencyFileAuditStatus.MODIFIED
                            else -> DependencyFileAuditStatus.UNCHANGED
                        }
                        val displayPath = newFile?.displayPath ?: oldFile!!.displayPath
                        val isEntry = newFile?.isEntry ?: oldFile?.isEntry ?: false
                        val redacted = newFile?.redacted == true || oldFile?.redacted == true
                        DependencyAuditFileItem(
                            path = displayPath,
                            status = status,
                            isEntry = isEntry,
                            lineCount = newFile?.lineCount ?: oldFile?.lineCount ?: 0,
                            oldLineCount = oldFile?.lineCount,
                            redacted = redacted,
                            target = SnapshotFileSourceTarget(
                                path = displayPath,
                                scopeLabel = scopeLabel,
                                newContent = newFile?.visibleContent,
                                oldContent = oldFile?.visibleContent,
                                newDigest = safeTarget.digest,
                                oldDigest = safePrev?.digest,
                                newVersion = safeTarget.version,
                                oldVersion = safePrev?.version,
                                isEntry = isEntry,
                                redacted = redacted,
                                oldUnavailableNote = secondaryWarning,
                            ),
                        )
                    }.sortedWith(
                        compareBy<DependencyAuditFileItem> {
                            when (it.status) {
                                DependencyFileAuditStatus.MODIFIED -> 0
                                DependencyFileAuditStatus.ADDED -> 1
                                DependencyFileAuditStatus.REMOVED -> 2
                                DependencyFileAuditStatus.SNAPSHOT -> if (it.isEntry) 0 else 1
                                DependencyFileAuditStatus.UNCHANGED -> 3
                            }
                        }.thenByDescending { it.isEntry }.thenBy { it.path },
                    )

                    DependencySourceInspection.Verified(
                        primaryDigest = safeTarget.digest,
                        primaryVersion = safeTarget.version,
                        files = items,
                        anyRedacted = safeTarget.anyRedacted || safePrev?.anyRedacted == true,
                        secondaryWarning = secondaryWarning,
                    )
                }
            }
        }

        else -> DependencySourceInspection.Unverified(
            reason = SnapshotVerificationFailureReason.INVALID_DIGEST,
            message = "当前操作不包含可校验的公共库快照。",
        )
    }
}

internal object ExtensionFilesToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_FILES

    override val genericTitleRes: Int = R.string.ex_agent_edit_extension

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveExtensionContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FolderCode

    @Composable
    override fun title(context: ToolUIContext): String = formatExtensionFilesActionTitle(context)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = title(context)

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.tool.approvalState is ToolApprovalState.Denied) {
            return !isStreamingIncompleteEditArgs(context) &&
                (compactExtensionTarget(context) != null || countRequestedExtensionFileOps(context.arguments) > 0)
        }
        if (friendlyExtensionErrorText(context.content) != null) return true
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        return compactExtensionTarget(context) != null ||
            countRequestedExtensionFileOps(context.arguments) > 0 ||
            context.content?.jsonObjectOrNull?.isNotEmpty() == true
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val simulation = rememberExtensionFilesSimulation(context)
        val batch = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted, simulation) {
            parseExtensionFilesPlan(
                context = context,
                simulation = (simulation as? ExtensionApprovalSimulation.Ready)?.report,
                existing = when (simulation) {
                    is ExtensionApprovalSimulation.Ready -> simulation.existing
                    is ExtensionApprovalSimulation.Failed -> simulation.existing
                    else -> null
                },
                libraryNames = when (simulation) {
                    is ExtensionApprovalSimulation.Ready -> simulation.libraryNames
                    is ExtensionApprovalSimulation.Failed -> simulation.libraryNames
                    else -> emptyMap()
                },
            )
        }
        ExtensionFilesSummary(
            context = context,
            batch = batch,
            simulation = simulation,
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val simulation = rememberExtensionFilesSimulation(context)
        val batch = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted, simulation) {
            parseExtensionFilesPlan(
                context = context,
                simulation = (simulation as? ExtensionApprovalSimulation.Ready)?.report,
                existing = when (simulation) {
                    is ExtensionApprovalSimulation.Ready -> simulation.existing
                    is ExtensionApprovalSimulation.Failed -> simulation.existing
                    else -> null
                },
                libraryNames = when (simulation) {
                    is ExtensionApprovalSimulation.Ready -> simulation.libraryNames
                    is ExtensionApprovalSimulation.Failed -> simulation.libraryNames
                    else -> emptyMap()
                },
            )
        }
        ExtensionFilesPreview(
            renderer = this,
            context = context,
            batch = batch,
            simulation = simulation,
        )
    }
}

// ---------- Title, Error & Parsing Helpers ----------

internal fun formatExtensionFilesActionTitle(context: ToolUIContext): String {
    if (isStreamingIncompleteEditArgs(context)) return "修改扩展项目"
    val args = context.arguments.jsonObjectOrNull
    val content = context.content?.jsonObjectOrNull
    val manifest = args?.get("manifest")?.jsonObjectOrNull
    val createsProject = manifest != null ||
        (content?.get("operations") as? JsonArray)?.firstOrNull()?.jsonObjectOrNull?.editStrField("op") == "create_project"
    val kind = manifest?.editStrField("kind")
        ?: (content?.get("operations") as? JsonArray)?.firstOrNull()?.jsonObjectOrNull?.editStrField("kind")
    val opCount = content?.get("operationCount")?.jsonPrimitiveOrNull?.intOrNull?.takeIf { it > 0 }
        ?: (content?.get("operations") as? JsonArray)?.size?.takeIf { it > 0 }
        ?: countRequestedExtensionFileOps(context.arguments)

    if (createsProject) {
        val base = if (kind.equals("library", ignoreCase = true)) "创建公共库" else "创建扩展项目"
        return if (opCount > 1) "$base（$opCount 项）" else base
    }
    return if (opCount > 1) "修改扩展项目（$opCount 项）" else "修改扩展项目"
}

private fun countRequestedExtensionFileOps(arguments: JsonElement): Int {
    val args = arguments.jsonObjectOrNull ?: return 0
    val creates = args["manifest"] is JsonObject
    val ops = (args["operations"] as? JsonArray)?.size ?: 0
    return ops + if (creates) 1 else 0
}

internal fun formatShortDigest(digest: String): String {
    val clean = redactFreeTextSecrets(digest.trim())
    return if (clean.length > 12) "${clean.take(12)}…" else clean
}

internal fun friendlyExtensionErrorText(element: JsonElement?): String? {
    val obj = element?.jsonObjectOrNull ?: return null
    val code = obj.editStrField("code")
    if (code == STALE_TOOL_APPROVAL_CODE) {
        return STALE_TOOL_APPROVAL_MESSAGE
    }
    val rawError = obj.editStrField("error")?.takeIf { it.isNotBlank() } ?: return null
    val opIndex = obj["operationIndex"]?.jsonPrimitiveOrNull?.intOrNull?.takeIf { it >= 0 }
    val relPath = obj.editStrField("relativePath")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)
    val errorCode = obj.editStrField("errorCode")

    val baseMessage = when {
        errorCode == AgentTextEditErrorCode.STALE_REVISION.name ->
            "扩展项目已更新或不存在，请重新读取最新版本后再操作（本次未修改）"

        errorCode != null -> element.editErrorText() ?: redactFreeTextSecrets(rawError)

        rawError.startsWith("No match for edits[") || rawError.startsWith("Ambiguous edits[") ->
            element.editErrorText() ?: redactFreeTextSecrets(rawError)

        else -> mapKnownExtensionErrorMessage(rawError)
    }

    val prefix = buildList {
        if (opIndex != null) add("第 ${opIndex + 1} 步")
        if (relPath != null && relPath !in baseMessage) add(relPath)
    }.joinToString(" · ")

    return if (prefix.isNotEmpty()) "$prefix：$baseMessage" else baseMessage
}

private fun mapKnownExtensionErrorMessage(raw: String): String = when {
    raw == "Top-level extension fields conflict with manifest" ->
        "顶层扩展字段与 manifest 冲突，请修正后重新提交。"

    raw == "Use extension_edit or extension_files to change project files, entry, or module mode" ->
        "多文件项目请使用 extension_edit 或 extension_files 修改文件、入口或模块模式，本次未修改"

    raw.contains("Sensitive writes", ignoreCase = true) ||
        raw.contains("Sensitive settings writes", ignoreCase = true) ->
        "未开启敏感写入权限，无法应用网络域名等敏感权限变更"

    raw == "Explicitly supply both capabilities and permissions" ||
        raw == "修改扩展时必须显式声明 capabilities 和 permissions" ->
        "必须显式声明 capabilities 和 permissions 授权项，本次未修改"

    raw == "Capabilities and permissions must match the installed extension" ->
        "声明的权限与当前已安装扩展不一致，请先重新读取项目后再操作"

    raw == "Declare creation grants inside manifest" ->
        "创建项目时请在 manifest 内声明 capabilities 与 permissions"

    raw == "Declare dependencies through add_dependency operations" ->
        "公共库依赖需通过 add_dependency 操作显式锁定"

    raw == "Extension ID already exists" ->
        "已存在同 ID 的扩展项目，无法重复创建"

    raw == "Extension does not exist" || raw.startsWith("Unknown extension:") ->
        "未找到对应的扩展项目"

    raw == "Project file does not exist" || raw.startsWith("Missing project file:") ->
        "目标项目文件不存在"

    raw == "Project path does not exist" || raw.startsWith("Missing project path:") ->
        "目标文件或目录不存在"

    raw.startsWith("Project path already exists:") ->
        "目标路径已存在，无法重复创建或覆盖"

    raw == "Cannot move into a descendant" ->
        "不能将目录移动到其自身的子目录内"

    raw == "File and directory paths conflict" || raw.startsWith("Parent is a file:") ->
        "文件路径与目录路径冲突"

    raw.startsWith("Invalid or reserved project path") || raw.startsWith("Invalid project path") ->
        "目标路径无效或属于保留路径（如 manifest.json、.rikka、@lib）"

    raw == "Project is already an ES module" ->
        "该项目已经是 ESM 模块模式，无需重复转换"

    raw.startsWith("Library changed, review again:") ->
        "公共库内容摘要已变更，请重新读取并审查最新摘要后再锁定"

    raw == "Library version changed. Re-read the library." ->
        "公共库版本已变更，请重新读取公共库后再提交"

    raw == "Locked library changed. Re-read the project's lockedLibraries." ->
        "项目已锁定的公共库已变更，请重新读取 lockedLibraries 后再移除"

    raw.startsWith("Missing library:") ->
        "未找到对应的已安装公共库"

    raw == "Use the operation matching the current lock" ->
        "依赖操作与当前锁库状态不匹配，请核对是新增还是升级依赖"

    raw.startsWith("Unknown dependency:") ->
        "该项目尚未锁定此公共库依赖"

    raw == "Cannot write credentials or redaction markers into project files" ->
        "不允许将疑似密钥或脱敏占位符写入项目文件"

    raw == "Read the project and supply its revision" ->
        "请先读取扩展并携带最新 revision"

    raw == "For creation, provide manifest and source without revision" ||
        raw == "For existing projects, provide revision and file operations" ->
        "创建与修改项目参数不匹配，请检查 manifest、source 与 revision"

    raw == "Extension entry is empty" ->
        "扩展入口文件内容不能为空"

    raw.startsWith("Missing entry:") ->
        "入口文件不存在，请检查入口路径"

    raw == "Extension project too large" ||
        raw.startsWith("File too large:") ||
        raw == "Extension package is too large" ->
        "文件或扩展项目体积超出限制，本次未保存"

    raw == "Invalid library ID or digest" ->
        "公共库 ID 或 SHA-256 摘要格式无效"

    raw.startsWith("Provide an operations array") ->
        "操作列表为空或超出单批上限（最多 16 项）"

    raw.startsWith("Operation paths and summaries are too large") ->
        "单批操作的路径和摘要超出上限，请拆分为更小批次"

    else -> redactFreeTextSecrets(raw)
}

internal fun parseExtensionFilesPlan(
    context: ToolUIContext,
    simulation: JsonObject? = null,
    existing: InstalledExtension? = null,
    libraryNames: Map<String, String> = emptyMap(),
): ParsedExtensionFilesBatch? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val args = context.arguments.jsonObjectOrNull
    val content = context.content?.jsonObjectOrNull?.takeUnless { "error" in it }
    val report = content ?: simulation?.takeUnless { "error" in it }
    if ((args == null || args.isEmpty()) && report == null) return null

    val manifestObj = args?.get("manifest")?.jsonObjectOrNull
    val createsProject = manifestObj != null ||
        (report?.get("operations") as? JsonArray)?.firstOrNull()?.jsonObjectOrNull?.editStrField("op") == "create_project"

    val rawId = report?.editStrField("id")
        ?: args?.editStrField("id")
        ?: manifestObj?.editStrField("id")
    val safeId = rawId?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)

    val displayName = cleanCompactTargetName(report?.editStrField("name"))
        ?: cleanCompactTargetName(manifestObj?.editStrField("name"))
        ?: cleanCompactTargetName(existing?.manifest?.name)
        ?: cleanCompactTargetName(safeId)

    val kind = manifestObj?.editStrField("kind")
        ?: (report?.get("operations") as? JsonArray)?.firstOrNull()?.jsonObjectOrNull?.editStrField("kind")
        ?: existing?.manifest?.kind?.name?.lowercase()

    val moduleMode = report?.editStrField("moduleMode")
        ?: manifestObj?.editStrField("moduleMode")
        ?: existing?.manifest?.moduleMode?.name?.lowercase()

    val entry = (report?.editStrField("entry")
        ?: manifestObj?.editStrField("entry")
        ?: existing?.manifest?.entry)?.let(::redactFreeTextSecrets)

    val revision = report?.editStrField("revision")
        ?: report?.editStrField("baseRevision")
        ?: args?.editStrField("revision")
    val contentDigest = report?.editStrField("contentDigest")
    val detailsTruncated = report?.get("detailsTruncated")?.jsonPrimitiveOrNull?.booleanOrNull == true

    val grants = extractExtensionFilesGrants(args = args, manifestObj = manifestObj, report = report, existing = existing)

    val requestOps = (args?.get("operations") as? JsonArray).orEmpty().mapNotNull { it.jsonObjectOrNull }
    val reportOps = (report?.get("operations") as? JsonArray).orEmpty().mapNotNull { it.jsonObjectOrNull }

    val operations = mergeExtensionFileOperations(
        createsProject = createsProject,
        manifestObj = manifestObj,
        createSource = args?.editStrictString("source"),
        requestOps = requestOps,
        reportOps = reportOps,
        existing = existing,
        libraryNames = libraryNames,
    )

    val depIds = operations.filter { it.isDependencyMutation }.mapNotNull { it.libraryId }.distinct()
    val hostPermissionRisk = if (depIds.isNotEmpty()) {
        val effDomains = grants?.allowedDomains
            ?: existing?.manifest?.permissions?.allowedDomains?.map(::redactFreeTextSecrets).orEmpty()
        val effKv = grants?.kv ?: existing?.manifest?.permissions?.kv ?: false
        val effImageDomains = grants?.allowedImageDomains
            ?: existing?.manifest?.permissions?.allowedImageDomains?.map(::redactFreeTextSecrets).orEmpty()
        val effBackgroundHttp = grants?.allowBackgroundHttp ?: existing?.manifest?.permissions?.allowBackgroundHttp ?: false
        val effCaps = grants?.capabilities
            ?: existing?.manifest?.capabilities?.map { it.name.lowercase() }.orEmpty()
        HostPermissionSharingRisk(
            hasNetworkAccess = effDomains.isNotEmpty() || effImageDomains.isNotEmpty() || effBackgroundHttp,
            hasKvAccess = effKv,
            allowedDomains = effDomains,
            allowedImageDomains = effImageDomains,
            allowBackgroundHttp = effBackgroundHttp,
            capabilities = effCaps,
            dependencyIds = depIds,
        )
    } else {
        null
    }

    return ParsedExtensionFilesBatch(
        id = safeId,
        displayName = displayName,
        createsProject = createsProject,
        kind = kind,
        moduleMode = moduleMode,
        entry = entry,
        revision = revision?.let(::redactFreeTextSecrets),
        contentDigest = contentDigest?.let(::redactFreeTextSecrets),
        grants = grants,
        operations = operations,
        detailsTruncated = detailsTruncated,
        hostPermissionRisk = hostPermissionRisk,
    )
}

private fun extractExtensionFilesGrants(
    args: JsonObject?,
    manifestObj: JsonObject?,
    report: JsonObject?,
    existing: InstalledExtension?,
): ExtensionGrantSummary? {
    val grantSource = report ?: manifestObj ?: args
    val declared = when {
        manifestObj != null -> "capabilities" in manifestObj && "permissions" in manifestObj
        args != null -> "capabilities" in args && "permissions" in args
        else -> report != null
    }
    val capsArray = grantSource?.get("capabilities") as? JsonArray
    val permsObj = grantSource?.get("permissions")?.jsonObjectOrNull
    if (capsArray == null && permsObj == null) {
        val existingManifest = existing?.manifest ?: return null
        return ExtensionGrantSummary(
            declared = false,
            capabilities = existingManifest.capabilities.map { it.name.lowercase() }.sorted(),
            kv = existingManifest.permissions.kv,
            allowedDomains = existingManifest.permissions.allowedDomains.map(::redactFreeTextSecrets),
            allowedImageDomains = existingManifest.permissions.allowedImageDomains.map(::redactFreeTextSecrets),
            allowBackgroundHttp = existingManifest.permissions.allowBackgroundHttp,
        )
    }
    val capabilities = capsArray.orEmpty().mapNotNull { el ->
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?.let(::redactFreeTextSecrets)
    }
    val kv = permsObj?.get("kv")?.jsonPrimitiveOrNull?.booleanOrNull
    return ExtensionGrantSummary(
        declared = declared,
        capabilities = capabilities,
        kv = kv,
        allowedDomains = permsObj?.previewExtensionDomains("allowedDomains").orEmpty(),
        allowedImageDomains = permsObj?.previewExtensionDomains("allowedImageDomains").orEmpty(),
        allowBackgroundHttp = permsObj?.get("allowBackgroundHttp")?.jsonPrimitiveOrNull?.booleanOrNull,
    )
}

private fun mergeExtensionFileOperations(
    createsProject: Boolean,
    manifestObj: JsonObject?,
    createSource: String?,
    requestOps: List<JsonObject>,
    reportOps: List<JsonObject>,
    existing: InstalledExtension?,
    libraryNames: Map<String, String>,
): List<ExtensionFileOpItem> {
    val result = mutableListOf<ExtensionFileOpItem>()
    val reportCreate = reportOps.firstOrNull { it.editStrField("op") == "create_project" }
    val reportByIndex = reportOps.mapNotNull { op ->
        val idx = op["operationIndex"]?.jsonPrimitiveOrNull?.intOrNull ?: return@mapNotNull null
        idx to op
    }.toMap()

    if (createsProject || reportCreate != null) {
        val diff = reportCreate?.get("diff")?.jsonObjectOrNull
        val rawContent = createSource ?: diff?.editStrictString("after")
        val safeContent = rawContent?.let(::redactFreeTextSecrets)
        val entryPath = (reportCreate?.editStrField("relativePath")
            ?: manifestObj?.editStrField("entry")
            ?: "main.js").let(::redactFreeTextSecrets)
        result += ExtensionFileOpItem(
            index = result.size,
            opType = ExtensionFileOpType.CREATE_PROJECT,
            rawOp = "create_project",
            relativePath = entryPath,
            projectKind = reportCreate?.editStrField("kind") ?: manifestObj?.editStrField("kind"),
            beforeLength = 0,
            afterLength = diff?.get("afterLength")?.jsonPrimitiveOrNull?.intOrNull ?: createSource?.length,
            createdContent = safeContent,
            contentTruncated = createSource == null && diff?.get("truncated")?.jsonPrimitiveOrNull?.booleanOrNull == true,
        )
    }

    if (requestOps.isNotEmpty()) {
        requestOps.forEachIndexed { reqIdx, req ->
            val rep = reportByIndex[reqIdx]
            result += parseSingleExtensionFileOp(
                displayIndex = result.size,
                req = req,
                rep = rep,
                existing = existing,
                libraryNames = libraryNames,
            )
        }
    } else {
        // 历史记录可能只有输出中的 operations 列表
        reportOps.filterNot { it.editStrField("op") == "create_project" }.forEach { rep ->
            result += parseSingleExtensionFileOp(
                displayIndex = result.size,
                req = null,
                rep = rep,
                existing = existing,
                libraryNames = libraryNames,
            )
        }
    }

    return result
}

private fun parseSingleExtensionFileOp(
    displayIndex: Int,
    req: JsonObject?,
    rep: JsonObject?,
    existing: InstalledExtension?,
    libraryNames: Map<String, String>,
): ExtensionFileOpItem {
    val rawOp = rep?.editStrField("op") ?: req?.editStrField("op") ?: ""
    val opType = when (rawOp) {
        "create_project" -> ExtensionFileOpType.CREATE_PROJECT
        "create_file" -> ExtensionFileOpType.CREATE_FILE
        "edit_file" -> ExtensionFileOpType.EDIT_FILE
        "create_directory" -> ExtensionFileOpType.CREATE_DIRECTORY
        "move" -> ExtensionFileOpType.MOVE
        "delete" -> ExtensionFileOpType.DELETE
        "set_entry" -> ExtensionFileOpType.SET_ENTRY
        "convert_to_esm" -> ExtensionFileOpType.CONVERT_TO_ESM
        "add_dependency" -> ExtensionFileOpType.ADD_DEPENDENCY
        "update_dependency" -> ExtensionFileOpType.UPDATE_DEPENDENCY
        "remove_dependency" -> ExtensionFileOpType.REMOVE_DEPENDENCY
        else -> ExtensionFileOpType.UNKNOWN
    }

    val diff = rep?.get("diff")?.jsonObjectOrNull
    val relativePath = (rep?.editStrField("relativePath") ?: req?.editStrField("relativePath"))
        ?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)
    val fromPath = (rep?.editStrField("from") ?: req?.editStrField("from"))
        ?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)
    val toPath = (rep?.editStrField("to") ?: req?.editStrField("to"))
        ?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)
    val previousEntry = rep?.editStrField("previousEntry")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)
        ?: existing?.manifest?.entry?.takeIf { opType == ExtensionFileOpType.SET_ENTRY }?.let(::redactFreeTextSecrets)

    val affectedPaths = (rep?.get("affectedPaths") as? JsonArray).orEmpty().mapNotNull { el ->
        (el as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
            ?.let(::redactFreeTextSecrets)
    }
    val affectedPathsTruncated = rep?.get("affectedPathsTruncated")?.jsonPrimitiveOrNull?.booleanOrNull == true
    val isDirectory = rep?.get("isDirectory")?.jsonPrimitiveOrNull?.booleanOrNull
    val fileCount = rep?.get("fileCount")?.jsonPrimitiveOrNull?.intOrNull
    val directoryCount = rep?.get("directoryCount")?.jsonPrimitiveOrNull?.intOrNull
    val beforeLength = diff?.get("beforeLength")?.jsonPrimitiveOrNull?.intOrNull
    val rawCreateContent = req?.editStrictString("content") ?: diff?.editStrictString("after")
    val afterLength = diff?.get("afterLength")?.jsonPrimitiveOrNull?.intOrNull
        ?: if (opType == ExtensionFileOpType.CREATE_FILE) rawCreateContent?.length else null

    val createdContent = if (opType == ExtensionFileOpType.CREATE_FILE) {
        rawCreateContent?.let(::redactFreeTextSecrets)
    } else null
    val deletedContent = if (opType == ExtensionFileOpType.DELETE) {
        diff?.editStrictString("before")?.let(::redactFreeTextSecrets)
    } else null
    val contentTruncated = when (opType) {
        ExtensionFileOpType.CREATE_FILE ->
            req?.editStrictString("content") == null && diff?.get("truncated")?.jsonPrimitiveOrNull?.booleanOrNull == true
        ExtensionFileOpType.DELETE ->
            diff?.get("truncated")?.jsonPrimitiveOrNull?.booleanOrNull == true
        else -> false
    }

    val reportMatchOffsets = ((rep?.get("matchOffsets") as? JsonArray)
        ?: (diff?.get("matchOffsets") as? JsonArray)).orEmpty().map { it.agentMatchOffset() }

    val edits: List<ExtensionFileEditPreviewItem>
    val changesTruncated: Boolean
    if (opType == ExtensionFileOpType.EDIT_FILE) {
        val reqEdits = (req?.get("edits") as? JsonArray).orEmpty().mapIndexedNotNull { idx, el ->
            val obj = el.jsonObjectOrNull ?: return@mapIndexedNotNull null
            val rawOld = obj.editStrictString("oldText") ?: return@mapIndexedNotNull null
            val rawNew = obj.editStrictString("newText") ?: return@mapIndexedNotNull null
            ExtensionFileEditPreviewItem(
                index = idx,
                oldText = redactFreeTextSecrets(rawOld),
                newText = redactFreeTextSecrets(rawNew),
                matchOffset = obj["matchOffset"].agentMatchOffset() ?: reportMatchOffsets.getOrNull(idx),
            )
        }
        if (reqEdits.isNotEmpty()) {
            edits = reqEdits
            changesTruncated = false
        } else {
            val repChanges = (diff?.get("changes") as? JsonArray).orEmpty().mapIndexedNotNull { idx, el ->
                val obj = el.jsonObjectOrNull ?: return@mapIndexedNotNull null
                val editIndex = obj["editIndex"].agentMatchOffset() ?: idx
                val rawOld = obj.editStrictString("before") ?: return@mapIndexedNotNull null
                val rawNew = obj.editStrictString("after") ?: return@mapIndexedNotNull null
                ExtensionFileEditPreviewItem(
                    index = editIndex,
                    oldText = redactFreeTextSecrets(rawOld),
                    newText = redactFreeTextSecrets(rawNew),
                    matchOffset = obj["matchOffset"].agentMatchOffset() ?: reportMatchOffsets.getOrNull(editIndex),
                    truncated = obj["truncated"]?.jsonPrimitiveOrNull?.booleanOrNull == true,
                )
            }
            edits = repChanges
            changesTruncated = diff?.get("changesTruncated")?.jsonPrimitiveOrNull?.booleanOrNull == true
        }
    } else {
        edits = emptyList()
        changesTruncated = false
    }

    val libraryId = (rep?.editStrField("libraryId") ?: req?.editStrField("libraryId"))
        ?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets)

    fun parseLibSummary(obj: JsonObject?): ExtensionDependencySnapshot? {
        if (obj == null) return null
        val id = obj.editStrField("id")?.let(::redactFreeTextSecrets) ?: libraryId ?: return null
        return ExtensionDependencySnapshot(
            id = id,
            version = obj.editStrField("version")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets),
            digest = obj.editStrField("digest")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets),
            entry = obj.editStrField("entry")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets),
            displayName = libraryNames[id]?.let(::redactFreeTextSecrets),
        )
    }

    val repPreviousLib = parseLibSummary(rep?.get("previousLibrary")?.jsonObjectOrNull)
        ?: libraryId?.let { libId ->
            existing?.lockedLibraries?.get(libId)?.let { lock ->
                ExtensionDependencySnapshot(
                    id = libId,
                    version = redactFreeTextSecrets(lock.version),
                    digest = redactFreeTextSecrets(lock.digest),
                    entry = redactFreeTextSecrets(lock.manifest.entry),
                    displayName = cleanCompactTargetName(lock.manifest.name) ?: libraryNames[libId],
                )
            }
        }
    val reqLib = if (libraryId != null) {
        ExtensionDependencySnapshot(
            id = libraryId,
            version = req?.editStrField("version")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets),
            digest = req?.editStrField("digest")?.takeIf { it.isNotBlank() }?.let(::redactFreeTextSecrets),
            entry = null,
            displayName = libraryNames[libraryId]?.let(::redactFreeTextSecrets),
        )
    } else null
    val repTargetLib = parseLibSummary(rep?.get("library")?.jsonObjectOrNull)

    val previousLibrary: ExtensionDependencySnapshot?
    val targetLibrary: ExtensionDependencySnapshot?
    when (opType) {
        ExtensionFileOpType.REMOVE_DEPENDENCY -> {
            previousLibrary = repPreviousLib ?: reqLib
            targetLibrary = null
        }

        ExtensionFileOpType.ADD_DEPENDENCY,
        ExtensionFileOpType.UPDATE_DEPENDENCY,
        -> {
            previousLibrary = repPreviousLib
            targetLibrary = repTargetLib ?: reqLib
        }

        else -> {
            previousLibrary = null
            targetLibrary = null
        }
    }

    val combinedOffsets = (edits.mapNotNull { it.matchOffset } + reportMatchOffsets.filterNotNull()).distinct()

    return ExtensionFileOpItem(
        index = displayIndex,
        opType = opType,
        rawOp = rawOp,
        relativePath = relativePath,
        fromPath = fromPath,
        toPath = toPath,
        previousEntry = previousEntry,
        isDirectory = isDirectory,
        fileCount = fileCount,
        directoryCount = directoryCount,
        affectedPaths = affectedPaths,
        affectedPathsTruncated = affectedPathsTruncated,
        beforeLength = beforeLength,
        afterLength = afterLength,
        createdContent = createdContent,
        deletedContent = deletedContent,
        contentTruncated = contentTruncated,
        edits = edits,
        matchOffsets = combinedOffsets,
        changesTruncated = changesTruncated,
        libraryId = libraryId,
        previousLibrary = previousLibrary,
        targetLibrary = targetLibrary,
    )
}

// ---------- Async Read-Only Approval Simulation ----------

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberExtensionFilesSimulation(
    context: ToolUIContext,
): ExtensionApprovalSimulation = rememberExtensionApprovalSimulation(
    context = context,
    simulate = { repo, policy, args -> previewExtensionFiles(repo, policy, args) },
)

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberExtensionEditSimulation(
    context: ToolUIContext,
): ExtensionApprovalSimulation = rememberExtensionApprovalSimulation(
    context = context,
    simulate = { repo, policy, args -> previewExtensionEdit(repo, policy, args) },
)

@OptIn(ExperimentalCoroutinesApi::class)
@Composable
private fun rememberExtensionApprovalSimulation(
    context: ToolUIContext,
    simulate: suspend (ExtensionRepository, SettingsAgentPolicyStore, JsonObject) -> JsonObject,
): ExtensionApprovalSimulation {
    val shouldSimulate = context.tool.isPending && !isStreamingIncompleteEditArgs(context)
    val args = remember(context.arguments, shouldSimulate) {
        if (shouldSimulate) context.arguments.jsonObjectOrNull else null
    }
    if (!shouldSimulate || args == null) return ExtensionApprovalSimulation.Idle

    val appContext = LocalContext.current.applicationContext
    val targetId = remember(args) {
        args.editStrField("id")?.trim()?.takeIf { it.isNotEmpty() }
            ?: args["manifest"]?.jsonObjectOrNull?.editStrField("id")?.trim()?.takeIf { it.isNotEmpty() }
    }

    val state by produceState<ExtensionApprovalSimulation>(
        initialValue = ExtensionApprovalSimulation.Loading,
        key1 = context.tool.toolCallId,
        key2 = args,
        key3 = appContext,
    ) {
        val (repo, policy) = withContext(Dispatchers.IO) {
            ExtensionRepository.forContext(appContext) to SettingsAgentPolicyStore.forContext(appContext)
        }
        try {
            repo.listInstalled()
        } catch (_: IOException) {
            // 后续模拟会给出具体错误状态
        } catch (_: IllegalArgumentException) {
            // 后续模拟会给出具体错误状态
        }

        combine(
            repo.extensionsFlow.map { list -> list.map { it.manifest.id to it.revision } }.distinctUntilChanged(),
            policy.allowSensitiveWritesFlow,
        ) { revisions, allowSensitive -> revisions to allowSensitive }
            .collectLatest {
                val installed = repo.extensionsFlow.value
                val existing = targetId?.let { id -> installed.firstOrNull { it.manifest.id == id } }
                val libraryNames = installed
                    .filter { it.manifest.kind == ExtensionKind.LIBRARY }
                    .associate { it.manifest.id to it.manifest.name }
                val preview = try {
                    simulate(repo, policy, args)
                } catch (_: IOException) {
                    buildJsonObject { put("error", "无法读取本地扩展数据，请核对原始参数") }
                } catch (_: IllegalArgumentException) {
                    buildJsonObject { put("error", "项目参数校验失败，请核对原始参数") }
                }
                value = if ("error" in preview) {
                    ExtensionApprovalSimulation.Failed(
                        errorResult = preview,
                        existing = existing,
                        libraryNames = libraryNames,
                    )
                } else {
                    ExtensionApprovalSimulation.Ready(
                        report = preview,
                        existing = existing,
                        libraryNames = libraryNames,
                    )
                }
            }
    }
    return state
}

@Composable
internal fun rememberDependencySourceInspections(
    toolCallId: String,
    batch: ParsedExtensionFilesBatch?,
): Map<Int, DependencySourceInspection> {
    val dependencyOps = remember(batch?.operations) {
        batch?.operations.orEmpty().filter {
            it.opType == ExtensionFileOpType.ADD_DEPENDENCY ||
                it.opType == ExtensionFileOpType.UPDATE_DEPENDENCY ||
                it.opType == ExtensionFileOpType.REMOVE_DEPENDENCY
        }
    }
    if (dependencyOps.isEmpty()) return emptyMap()

    val appContext = LocalContext.current.applicationContext
    val hostId = batch?.id
    val loadingMap = remember(dependencyOps) {
        dependencyOps.associate { it.index to DependencySourceInspection.Loading }
    }

    val inspections by produceState<Map<Int, DependencySourceInspection>>(
        initialValue = loadingMap,
        key1 = toolCallId,
        key2 = hostId,
        key3 = dependencyOps,
    ) {
        val repo = withContext(Dispatchers.IO) {
            ExtensionRepository.forContext(appContext)
        }
        try {
            repo.listInstalled()
        } catch (_: IOException) {
            // 后续校验会根据当前状态提示无法验证
        } catch (_: IllegalArgumentException) {
            // 后续校验会根据当前状态提示无法验证
        }

        repo.extensionsFlow
            .map { list -> list.map { it.manifest.id to it.revision } }
            .distinctUntilChanged()
            .collectLatest {
                val installed = repo.extensionsFlow.value
                val host = hostId?.let { id -> installed.firstOrNull { it.manifest.id == id } }
                val libraries = installed.filter { it.manifest.kind == ExtensionKind.LIBRARY }
                value = withContext(Dispatchers.Default) {
                    dependencyOps.associate { op ->
                        op.index to inspectDependencyOperationSource(
                            op = op,
                            hostExtension = host,
                            installedLibraries = libraries,
                        )
                    }
                }
            }
    }
    return inspections
}

// ---------- Inline Summary UI ----------

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionFilesSummary(
    context: ToolUIContext,
    batch: ParsedExtensionFilesBatch?,
    simulation: ExtensionApprovalSimulation,
) {
    val isDenied = context.tool.approvalState is ToolApprovalState.Denied
    val error = if (isDenied) null else friendlyExtensionErrorText(context.content)
    val isPending = context.tool.isPending

    if (error != null) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            batch?.displayName?.let { name ->
                ToolTargetLine(target = ToolTargetLabel(primary = name))
            }
            ToolErrorBanner(error)
        }
        return
    }

    if (batch == null) {
        if (isPending) {
            Text(
                text = stringResource(R.string.ex_agent_edit_preview_unavailable),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }

    var showAll by remember(context.tool.toolCallId) { mutableStateOf(false) }
    val visibleOps = if (showAll) batch.operations else batch.operations.take(MAX_INLINE_FILE_OPS)
    val hiddenOps = if (showAll) emptyList() else batch.operations.drop(MAX_INLINE_FILE_OPS)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 项目标识行
        ExtensionProjectHeaderLine(
            batch = batch,
            isPending = isPending,
            inline = true,
        )

        // 待审批：异步只读模拟状态与失败/过期风险提示
        if (isPending) {
            ExtensionSimulationBanner(simulation = simulation, compact = true)
        }

        // 授权声明（审批态始终明确声明；完成态仅在有敏感权限或网络域名时简要展示）
        if (isPending || batch.grants?.let {
                it.allowedDomains.isNotEmpty() || it.allowedImageDomains.isNotEmpty() || it.allowBackgroundHttp == true
            } == true) {
            batch.grants?.let { grants ->
                ExtensionGrantsSection(
                    grants = grants,
                    showEmptyDeclaration = isPending,
                    compact = true,
                )
            }
        }

        // 公共库共享宿主权限风险（审批态或存在新增/升级依赖时提示）
        if (isPending && batch.hostPermissionRisk != null) {
            HostPermissionRiskBanner(
                risk = batch.hostPermissionRisk,
                compact = true,
            )
        }

        // 紧凑操作列表
        if (visibleOps.size == 1 && !isPending) {
            ToolSegmentedItemSurface(index = 0, count = 1) {
                ExtensionFileOpInlineContent(
                    op = visibleOps.single(),
                    isPending = false,
                )
            }
        } else if (visibleOps.isNotEmpty()) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                visibleOps.fastForEachIndexed { index, op ->
                    ToolSegmentedItemSurface(index = index, count = visibleOps.size) {
                        ExtensionFileOpInlineContent(
                            op = op,
                            isPending = isPending,
                        )
                    }
                }
            }
        }

        if (hiddenOps.isNotEmpty() || showAll && batch.operations.size > MAX_INLINE_FILE_OPS) {
            val overflowLabel = remember(hiddenOps) {
                buildOverflowOperationLabel(hiddenOps)
            }
            ToolExpandToggleRow(
                expanded = showAll,
                moreText = overflowLabel,
                onToggle = { showAll = !showAll },
            )
        }
    }
}

private fun buildOverflowOperationLabel(hiddenOps: List<ExtensionFileOpItem>): String {
    val count = hiddenOps.size
    val riskKinds = buildList {
        if (hiddenOps.any { it.opType == ExtensionFileOpType.DELETE }) add("删除")
        if (hiddenOps.any { it.isDependencyMutation }) add("依赖变更")
        if (hiddenOps.any { it.opType == ExtensionFileOpType.CONVERT_TO_ESM }) add("转为 ESM")
    }
    return if (riskKinds.isNotEmpty()) {
        "另有 $count 项操作（含${riskKinds.joinToString("、")}）"
    } else {
        "另有 $count 项操作"
    }
}

@Composable
private fun ExtensionFileOpInlineContent(
    op: ExtensionFileOpItem,
    isPending: Boolean,
) {
    val pathMaxLines = if (isPending) Int.MAX_VALUE else 2
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ExtensionFileOpBadge(opType = op.opType, rawOp = op.rawOp)
            val headline = formatOperationInlineHeadline(op)
            if (headline != null) {
                Text(
                    text = headline,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = pathMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 次级摘要（范围、匹配位置、前后版本/摘要、或单行紧凑 diff）
        when (op.opType) {
            ExtensionFileOpType.CREATE_PROJECT,
            ExtensionFileOpType.CREATE_FILE,
            -> {
                val meta = buildList {
                    if (op.opType == ExtensionFileOpType.CREATE_PROJECT && op.projectKind != null) {
                        add(if (op.projectKind.equals("library", true)) "公共库" else "扩展脚本")
                    }
                    op.afterLength?.let { add("$it 字符") }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                val excerpt = remember(op.createdContent) {
                    op.createdContent?.let { firstCompactContentLine(it) }
                }
                if (excerpt != null) {
                    InlineDiffPreview(CompactDiffLines(addedLine = excerpt))
                }
            }

            ExtensionFileOpType.EDIT_FILE -> {
                val meta = buildList {
                    if (op.edits.size > 1) add("共 ${op.edits.size} 处修改")
                    op.matchOffsets.firstOrNull()?.let { firstOffset ->
                        add(
                            if (op.matchOffsets.size > 1) {
                                "原文位置 $firstOffset 等 ${op.matchOffsets.size} 处"
                            } else {
                                "原文位置 $firstOffset"
                            },
                        )
                    }
                }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(
                        text = meta,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                val firstEdit = op.edits.firstOrNull()
                if (firstEdit != null) {
                    val compactDiff = rememberDiffCalculation(
                        input = firstEdit,
                        fastSync = isFastSyncDiff(firstEdit.oldText, firstEdit.newText),
                    ) { item ->
                        extractCompactDiffLines(item.oldText, item.newText)
                    }
                    if (compactDiff != null) {
                        InlineDiffPreview(compactDiff)
                    }
                }
            }

            ExtensionFileOpType.MOVE -> {
                val scope = formatPathScopeText(op, isDelete = false)
                if (scope != null) {
                    Text(
                        text = scope,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isPending) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (isPending && op.affectedPaths.size > 1) {
                    val sample = op.affectedPaths.take(MAX_INLINE_AFFECTED_PATHS).joinToString("、")
                    val more = op.affectedPaths.size - MAX_INLINE_AFFECTED_PATHS
                    Text(
                        text = "涉及：$sample" + if (more > 0 || op.affectedPathsTruncated) " 等路径" else "",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            ExtensionFileOpType.DELETE -> {
                val scope = formatPathScopeText(op, isDelete = true)
                if (scope != null) {
                    Text(
                        text = scope,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        color = if (op.isDirectory == true) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = if (isPending) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (op.isDirectory == true && op.affectedPaths.isNotEmpty()) {
                    val sample = op.affectedPaths.take(MAX_INLINE_AFFECTED_PATHS).joinToString("、")
                    val more = op.affectedPaths.size - MAX_INLINE_AFFECTED_PATHS
                    Text(
                        text = "包含：$sample" + if (more > 0 || op.affectedPathsTruncated) " 等路径" else "",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (isPending) 3 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    val excerpt = remember(op.deletedContent) {
                        op.deletedContent?.let { firstCompactContentLine(it) }
                    }
                    if (excerpt != null) {
                        InlineDiffPreview(CompactDiffLines(removedLine = excerpt))
                    }
                }
            }

            ExtensionFileOpType.SET_ENTRY -> {
                if (op.previousEntry != null && op.relativePath != null && op.previousEntry != op.relativePath) {
                    Text(
                        text = "${op.previousEntry} → ${op.relativePath}",
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = pathMaxLines,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            ExtensionFileOpType.CONVERT_TO_ESM -> {
                Text(
                    text = buildString {
                        append("Classic → ESM")
                        op.relativePath?.let { append(" · 入口 $it") }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = pathMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            ExtensionFileOpType.ADD_DEPENDENCY,
            ExtensionFileOpType.UPDATE_DEPENDENCY,
            ExtensionFileOpType.REMOVE_DEPENDENCY,
            -> {
                DependencyChangeCompactMeta(op = op, isPending = isPending)
            }

            ExtensionFileOpType.CREATE_DIRECTORY,
            ExtensionFileOpType.UNKNOWN,
            -> Unit
        }
    }
}

private fun formatOperationInlineHeadline(op: ExtensionFileOpItem): String? = when (op.opType) {
    ExtensionFileOpType.MOVE -> {
        val from = op.fromPath.orEmpty()
        val to = op.toPath.orEmpty()
        if (from.isNotEmpty() || to.isNotEmpty()) "$from → $to" else null
    }

    ExtensionFileOpType.CREATE_DIRECTORY -> op.relativePath?.let { "$it/" }
    ExtensionFileOpType.CONVERT_TO_ESM -> op.relativePath ?: "ESM 模块"
    ExtensionFileOpType.ADD_DEPENDENCY,
    ExtensionFileOpType.UPDATE_DEPENDENCY,
    ExtensionFileOpType.REMOVE_DEPENDENCY,
    -> {
        val id = op.libraryId ?: op.targetLibrary?.id ?: op.previousLibrary?.id
        val name = op.targetLibrary?.displayName ?: op.previousLibrary?.displayName
        when {
            id != null && !name.isNullOrBlank() && name != id -> "$name (@lib/$id)"
            id != null -> "@lib/$id"
            else -> null
        }
    }

    else -> op.relativePath
}

private fun formatPathScopeText(op: ExtensionFileOpItem, isDelete: Boolean): String? {
    val files = op.fileCount
    val dirs = op.directoryCount
    if (op.isDirectory == true) {
        val parts = buildList {
            if (files != null && files > 0) add("$files 个文件")
            if (dirs != null && dirs > 0) add("$dirs 个目录")
        }
        val prefix = if (isDelete) "递归删除目录" else "移动整个目录"
        return if (parts.isNotEmpty()) "$prefix（含 ${parts.joinToString("、")}）" else prefix
    }
    if (isDelete && op.beforeLength != null) {
        return "删除文件（${op.beforeLength} 字符）"
    }
    return null
}

private fun firstCompactContentLine(text: String): String? {
    val line = text.lineSequence()
        .map { it.replace('\t', ' ').trim() }
        .firstOrNull { it.isNotEmpty() }
        ?: return null
    if (line.length <= INLINE_TEXT_EXCERPT_MAX_CHARS) return line
    val cut = line.safeTextBoundary(INLINE_TEXT_EXCERPT_MAX_CHARS - 1)
    return line.substring(0, cut) + "…"
}

@Composable
private fun DependencyChangeCompactMeta(
    op: ExtensionFileOpItem,
    isPending: Boolean,
) {
    val prev = op.previousLibrary
    val next = op.targetLibrary
    val sameVersionDigestChanged = op.opType == ExtensionFileOpType.UPDATE_DEPENDENCY &&
        prev?.version != null && next?.version != null &&
        prev.version == next.version &&
        prev.digest != null && next.digest != null &&
        prev.digest != next.digest

    val versionLine = when (op.opType) {
        ExtensionFileOpType.ADD_DEPENDENCY -> next?.version?.let { "锁定版本 v$it" }
        ExtensionFileOpType.REMOVE_DEPENDENCY -> prev?.version?.let { "移除锁定 v$it" }
        ExtensionFileOpType.UPDATE_DEPENDENCY -> when {
            prev?.version != null && next?.version != null && prev.version != next.version ->
                "v${prev.version} → v${next.version}"
            next?.version != null -> "v${next.version}"
            else -> null
        }
        else -> null
    }
    val digestLine = when (op.opType) {
        ExtensionFileOpType.ADD_DEPENDENCY -> next?.digest?.let { "摘要 ${formatShortDigest(it)}" }
        ExtensionFileOpType.REMOVE_DEPENDENCY -> prev?.digest?.let { "摘要 ${formatShortDigest(it)}" }
        ExtensionFileOpType.UPDATE_DEPENDENCY -> when {
            prev?.digest != null && next?.digest != null && prev.digest != next.digest ->
                "摘要 ${formatShortDigest(prev.digest)} → ${formatShortDigest(next.digest)}"
            next?.digest != null -> "摘要 ${formatShortDigest(next.digest)}"
            else -> null
        }
        else -> null
    }

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val combined = listOfNotNull(versionLine, digestLine).joinToString(" · ")
        if (combined.isNotEmpty()) {
            Text(
                text = combined,
                style = MaterialTheme.typography.labelSmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = if (isPending) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (sameVersionDigestChanged) {
            StatusPill(
                text = "同版本源码摘要已变更",
                containerColor = MaterialTheme.semanticColors.warning.container,
                contentColor = MaterialTheme.semanticColors.warning.foreground,
            )
        }
        if (isPending && op.isDependencyMutation) {
            Text(
                text = "点击详情可按文件查阅已校验快照源码",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

// ---------- Detail BottomSheet Preview UI ----------

private data class ExtensionFilesSourcePage(
    val opIndex: Int,
    val target: SnapshotFileSourceTarget,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtensionFilesPreview(
    renderer: ToolUIRenderer,
    context: ToolUIContext,
    batch: ParsedExtensionFilesBatch?,
    simulation: ExtensionApprovalSimulation,
) {
    val isDenied = context.tool.approvalState is ToolApprovalState.Denied
    val error = if (isDenied) null else friendlyExtensionErrorText(context.content)
    val isPending = context.tool.isPending
    val expandableIndices = remember(batch?.operations) {
        batch?.operations.orEmpty().filter { it.hasExpandableDiff }.map { it.index }
    }
    var expandedOpIndices by remember(context.tool.toolCallId, expandableIndices) {
        mutableStateOf(expandableIndices.take(DEFAULT_EXPANDED_FILE_DIFF_OPS).toSet())
    }
    val succeeded = context.tool.isExecuted && !isDenied && error == null && batch != null
    var showRawDetails by remember(context.tool.toolCallId, succeeded) {
        mutableStateOf(!succeeded && batch == null)
    }
    val dependencyInspections = rememberDependencySourceInspections(
        toolCallId = context.tool.toolCallId,
        batch = batch,
    )
    var activeSourcePage by remember(context.tool.toolCallId) {
        mutableStateOf<ExtensionFilesSourcePage?>(null)
    }
    val overviewScrollState = rememberScrollState()

    BackHandler(enabled = activeSourcePage != null) {
        activeSourcePage = null
    }

    AnimatedContent(
        targetState = activeSourcePage,
        modifier = Modifier.toolDetailSize(),
        transitionSpec = sheetPageTransitionSpec { initial, target ->
            initial == null && target != null
        },
        label = "ExtensionFilesDetailNavigation",
    ) { sourcePage ->
        if (sourcePage != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    FilledTonalIconButton(
                        onClick = { activeSourcePage = null },
                        shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ) {
                        Icon(
                            imageVector = HugeIcons.ArrowLeft01,
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = sourcePage.target.path.substringAfterLast('/'),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${sourcePage.target.scopeLabel} · ${sourcePage.target.path}",
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                SnapshotFileSourceViewerContent(target = sourcePage.target)
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp)
                    .verticalScroll(overviewScrollState),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ToolDetailHeader(renderer, context)

                if (isDenied) {
                    val reason = redactFreeTextSecrets((context.tool.approvalState as ToolApprovalState.Denied).reason)
                    StatusPill(
                        text = stringResource(R.string.chat_message_tool_denied) +
                            if (reason.isNotBlank()) "：$reason" else "",
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (error != null) {
                    ToolErrorBanner(error)
                }

                if (isPending) {
                    ExtensionSimulationBanner(simulation = simulation, compact = false)
                }

                if (batch != null) {
                    // 项目概览卡片
                    ExtensionProjectDetailCard(batch = batch)

                    // 授权声明
                    batch.grants?.let { grants ->
                        ExtensionGrantsSection(
                            grants = grants,
                            showEmptyDeclaration = true,
                            compact = false,
                        )
                    }

                    // 公共库共享宿主权限风险说明
                    batch.hostPermissionRisk?.let { risk ->
                        HostPermissionRiskBanner(
                            risk = risk,
                            compact = false,
                        )
                    }

                    // 操作清单与按需展开差异
                    if (batch.operations.isNotEmpty()) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "项目变更（共 ${batch.operations.size} 项）",
                                style = MaterialTheme.typography.titleSmallEmphasized.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (expandableIndices.size > 1) {
                                val allExpanded = expandableIndices.all { it in expandedOpIndices }
                                TextButton(
                                    onClick = {
                                        expandedOpIndices = if (allExpanded) emptySet() else expandableIndices.toSet()
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (allExpanded) R.string.ex_agent_edit_collapse_all else R.string.ex_agent_edit_expand_all,
                                        ),
                                    )
                                }
                            }
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            batch.operations.fastForEachIndexed { pos, op ->
                                val isExpanded = op.index in expandedOpIndices
                                ExtensionFileOpDetailCard(
                                    toolCallId = context.tool.toolCallId,
                                    op = op,
                                    showIndex = batch.operations.size > 1,
                                    shape = cardGroupItemShape(index = pos, count = batch.operations.size),
                                    expanded = isExpanded,
                                    onToggle = {
                                        expandedOpIndices = if (isExpanded) {
                                            expandedOpIndices - op.index
                                        } else {
                                            expandedOpIndices + op.index
                                        }
                                    },
                                    dependencyInspection = dependencyInspections[op.index],
                                    onOpenDependencyFile = { target ->
                                        activeSourcePage = ExtensionFilesSourcePage(
                                            opIndex = op.index,
                                            target = target,
                                        )
                                    },
                                )
                            }
                        }

                        if (batch.detailsTruncated) {
                            Text(
                                text = "部分操作差异已截断，可展开下方原始调用详情查看完整参数与结果。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                } else if (error == null) {
                    Text(
                        text = stringResource(R.string.ex_agent_edit_preview_unavailable),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                CollapsibleRawCallDetails(
                    context = context,
                    expanded = showRawDetails,
                    onToggle = { showRawDetails = !showRawDetails },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ExtensionProjectHeaderLine(
    batch: ParsedExtensionFilesBatch,
    isPending: Boolean,
    inline: Boolean,
) {
    val metaParts = buildList {
        if (batch.kind.equals("library", ignoreCase = true)) add("公共库")
        if (batch.moduleMode.equals("esm", ignoreCase = true)) add("ESM")
        if (!inline || batch.createsProject) {
            batch.entry?.let { add("入口 $it") }
        }
    }
    val secondary = metaParts.joinToString(" · ").ifBlank { null }
    val primary = batch.displayName ?: batch.id
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (primary != null) {
            ToolTargetLine(
                target = ToolTargetLabel(primary = primary, secondary = secondary),
                maxLines = if (isPending) Int.MAX_VALUE else 2,
            )
        }
        val showIdChip = isPending && batch.id != null && batch.id != primary
        if (showIdChip) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                MonospaceChip(text = batch.id)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionProjectDetailCard(batch: ParsedExtensionFilesBatch) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val primary = batch.displayName ?: batch.id
            if (primary != null) {
                ToolTargetLine(
                    target = ToolTargetLabel(
                        primary = primary,
                        secondary = batch.kind?.let {
                            if (it.equals("library", true)) "公共库" else "扩展脚本"
                        },
                    ),
                    maxLines = Int.MAX_VALUE,
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                batch.id?.takeUnless { it == primary }?.let { MonospaceChip(text = it) }
                batch.moduleMode?.let { mode ->
                    StatusPill(
                        text = if (mode.equals("esm", true)) "ESM 模块" else "Classic 脚本",
                        containerColor = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
                batch.entry?.let { entry ->
                    MonospaceChip(text = "入口 $entry")
                }
            }
            batch.contentDigest?.let { digest ->
                Text(
                    text = "结果摘要 (SHA-256)：${formatShortDigest(digest)}",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionFileOpDetailCard(
    toolCallId: String,
    op: ExtensionFileOpItem,
    showIndex: Boolean,
    shape: Shape,
    expanded: Boolean,
    onToggle: () -> Unit,
    dependencyInspection: DependencySourceInspection? = null,
    onOpenDependencyFile: ((SnapshotFileSourceTarget) -> Unit)? = null,
) {
    val canExpand = op.hasExpandableDiff
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (canExpand) Modifier.clickable(onClick = onToggle) else Modifier)
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (showIndex) DiffIndexChip(index = op.index)
                        ExtensionFileOpBadge(opType = op.opType, rawOp = op.rawOp)
                        if (op.opType == ExtensionFileOpType.EDIT_FILE && op.edits.size > 1) {
                            Text(
                                text = "${op.edits.size} 处修改",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    // 完整路径或双方路径（详情不截断）
                    formatOperationInlineHeadline(op)?.let { headline ->
                        Text(
                            text = headline,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = Int.MAX_VALUE,
                        )
                    }

                    // 详细结构化元数据
                    when (op.opType) {
                        ExtensionFileOpType.MOVE,
                        ExtensionFileOpType.DELETE,
                        -> {
                            val scope = formatPathScopeText(op, isDelete = op.opType == ExtensionFileOpType.DELETE)
                            if (scope != null) {
                                Text(
                                    text = scope,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = if (op.opType == ExtensionFileOpType.DELETE && op.isDirectory == true) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            if (op.affectedPaths.isNotEmpty()) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow)
                                        .padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    op.affectedPaths.fastForEach { path ->
                                        Text(
                                            text = path,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = Int.MAX_VALUE,
                                        )
                                    }
                                    if (op.affectedPathsTruncated) {
                                        Text(
                                            text = "… 以及更多受影响路径",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        ExtensionFileOpType.SET_ENTRY -> {
                            if (op.previousEntry != null && op.relativePath != null) {
                                Text(
                                    text = "原入口：${op.previousEntry} → 新入口：${op.relativePath}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = Int.MAX_VALUE,
                                )
                            }
                        }

                        ExtensionFileOpType.CONVERT_TO_ESM -> {
                            Text(
                                text = "模块模式：Classic → ESM",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        ExtensionFileOpType.ADD_DEPENDENCY,
                        ExtensionFileOpType.UPDATE_DEPENDENCY,
                        ExtensionFileOpType.REMOVE_DEPENDENCY,
                        -> {
                            DependencyChangeDetailSection(
                                op = op,
                                inspection = dependencyInspection,
                                onOpenFile = onOpenDependencyFile,
                            )
                        }

                        ExtensionFileOpType.EDIT_FILE -> {
                            if (op.matchOffsets.isNotEmpty()) {
                                Text(
                                    text = "匹配位置：${op.matchOffsets.joinToString("、") { "原文位置 $it" }}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = Int.MAX_VALUE,
                                )
                            }
                        }

                        ExtensionFileOpType.CREATE_PROJECT,
                        ExtensionFileOpType.CREATE_FILE,
                        -> {
                            val meta = buildList {
                                op.projectKind?.let {
                                    add(if (it.equals("library", true)) "类型：公共库" else "类型：扩展脚本")
                                }
                                op.afterLength?.let { add("长度：$it 字符") }
                            }.joinToString(" · ")
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        else -> Unit
                    }
                }

                if (canExpand) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            if (canExpand && expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when (op.opType) {
                        ExtensionFileOpType.CREATE_PROJECT,
                        ExtensionFileOpType.CREATE_FILE,
                        -> {
                            val text = op.createdContent.orEmpty()
                            AsyncExpandableOpDiff(
                                cacheKey = "$toolCallId:create:${op.index}",
                                before = null,
                                after = text,
                                truncatedNote = if (op.contentTruncated) "内容摘要已截断，完整代码请见下方原始调用详情。" else null,
                            )
                        }

                        ExtensionFileOpType.DELETE -> {
                            val text = op.deletedContent.orEmpty()
                            AsyncExpandableOpDiff(
                                cacheKey = "$toolCallId:delete:${op.index}",
                                before = text,
                                after = null,
                                truncatedNote = if (op.contentTruncated) "已删文件内容摘要已截断。" else null,
                            )
                        }

                        ExtensionFileOpType.EDIT_FILE -> {
                            op.edits.fastForEach { edit ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (op.edits.size > 1 || edit.matchOffset != null) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        ) {
                                            if (op.edits.size > 1) DiffIndexChip(index = edit.index)
                                            edit.matchOffset?.let { offset ->
                                                Text(
                                                    text = "原文位置 $offset",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                    AsyncExpandableOpDiff(
                                        cacheKey = "$toolCallId:edit:${op.index}:${edit.index}",
                                        before = edit.oldText.ifEmpty { null },
                                        after = edit.newText.ifEmpty { null },
                                        truncatedNote = if (edit.truncated) "该处变更预览已截断。" else null,
                                    )
                                }
                            }
                            if (op.changesTruncated) {
                                Text(
                                    text = "还有更多修改片段未展示，请查看下方原始调用详情。",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        else -> Unit
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DependencyChangeDetailSection(
    op: ExtensionFileOpItem,
    inspection: DependencySourceInspection?,
    onOpenFile: ((SnapshotFileSourceTarget) -> Unit)?,
) {
    val prev = op.previousLibrary
    val next = op.targetLibrary
    val sameVersionDigestChanged = op.opType == ExtensionFileOpType.UPDATE_DEPENDENCY &&
        prev?.version != null && next?.version != null &&
        prev.version == next.version &&
        prev.digest != null && next.digest != null &&
        prev.digest != next.digest

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (sameVersionDigestChanged) {
            StatusPill(
                text = "版本号未变，但源码摘要已发生变化",
                containerColor = MaterialTheme.semanticColors.warning.container,
                contentColor = MaterialTheme.semanticColors.warning.foreground,
            )
        }
        if (prev != null) {
            Text(
                text = buildString {
                    append(if (op.opType == ExtensionFileOpType.REMOVE_DEPENDENCY) "移除版本：" else "变更前版本：")
                    append(prev.version?.let { "v$it" } ?: "未知")
                    prev.entry?.let { append(" · 入口 $it") }
                },
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            prev.digest?.let { digest ->
                Text(
                    text = "旧摘要：$digest",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = Int.MAX_VALUE,
                )
            }
        }
        if (next != null) {
            Text(
                text = buildString {
                    append(if (op.opType == ExtensionFileOpType.UPDATE_DEPENDENCY) "变更后版本：" else "锁定版本：")
                    append(next.version?.let { "v$it" } ?: "未知")
                    next.entry?.let { append(" · 入口 $it") }
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                ),
                color = MaterialTheme.colorScheme.onSurface,
            )
            next.digest?.let { digest ->
                Text(
                    text = "新摘要：$digest",
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = Int.MAX_VALUE,
                )
            }
        }

        if (inspection != null) {
            DependencySnapshotAuditPanel(
                opIndex = op.index,
                inspection = inspection,
                onOpenFile = onOpenFile,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DependencySnapshotAuditPanel(
    opIndex: Int,
    inspection: DependencySourceInspection,
    onOpenFile: ((SnapshotFileSourceTarget) -> Unit)?,
) {
    val semantic = MaterialTheme.semanticColors
    when (inspection) {
        DependencySourceInspection.Loading -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DotLoading(size = 8.dp)
                Text(
                    text = "正在校验本地公共库快照摘要…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is DependencySourceInspection.Unverified -> {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = if (inspection.reason == SnapshotVerificationFailureReason.DIGEST_MISMATCH ||
                    inspection.reason == SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT
                ) {
                    MaterialTheme.colorScheme.errorContainer
                } else {
                    semantic.warning.container
                },
                contentColor = if (inspection.reason == SnapshotVerificationFailureReason.DIGEST_MISMATCH ||
                    inspection.reason == SnapshotVerificationFailureReason.CORRUPTED_SNAPSHOT
                ) {
                    MaterialTheme.colorScheme.onErrorContainer
                } else {
                    semantic.warning.foreground
                },
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert02,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(14.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "无法验证公共库源码快照",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = inspection.message,
                            style = MaterialTheme.typography.labelSmall,
                        )
                    }
                }
            }
        }

        is DependencySourceInspection.Verified -> {
            var showAllFiles by remember(opIndex, inspection.primaryDigest) { mutableStateOf(false) }
            val visibleFiles = if (showAllFiles) {
                inspection.files
            } else {
                inspection.files.take(MAX_INLINE_DEP_FILES)
            }
            val hiddenCount = (inspection.files.size - visibleFiles.size).coerceAtLeast(0)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = CircleShape,
                        color = semantic.success.container,
                        contentColor = semantic.success.foreground,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = HugeIcons.CheckmarkCircle02,
                                contentDescription = null,
                                modifier = Modifier.size(11.dp),
                            )
                            Text(
                                text = "摘要已校验 · 共 ${inspection.files.size} 个文件",
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                            )
                        }
                    }
                    if (inspection.anyRedacted) {
                        StatusPill(
                            text = "含脱敏内容",
                            containerColor = semantic.warning.container,
                            contentColor = semantic.warning.foreground,
                        )
                    }
                }

                if (inspection.secondaryWarning != null) {
                    Text(
                        text = inspection.secondaryWarning,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.warning.foreground,
                    )
                }

                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    visibleFiles.fastForEachIndexed { index, file ->
                        val canOpen = onOpenFile != null
                        val rowShape = cardGroupItemShape(index = index, count = visibleFiles.size)
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = rowShape,
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(
                                        if (canOpen) {
                                            Modifier.clickable { onOpenFile.invoke(file.target) }
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = HugeIcons.File01,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp),
                                ) {
                                    Text(
                                        text = file.path,
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp),
                                        itemVerticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (file.isEntry) {
                                            StatusPill(
                                                text = "入口",
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                        when (file.status) {
                                            DependencyFileAuditStatus.ADDED -> StatusPill(
                                                text = "新增",
                                                containerColor = semantic.success.container,
                                                contentColor = semantic.success.foreground,
                                            )
                                            DependencyFileAuditStatus.MODIFIED -> StatusPill(
                                                text = "修改",
                                                containerColor = semantic.warning.container,
                                                contentColor = semantic.warning.foreground,
                                            )
                                            DependencyFileAuditStatus.REMOVED -> StatusPill(
                                                text = "删除",
                                                containerColor = MaterialTheme.colorScheme.errorContainer,
                                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                            )
                                            DependencyFileAuditStatus.UNCHANGED -> StatusPill(
                                                text = "未变更",
                                                containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            DependencyFileAuditStatus.SNAPSHOT -> Unit
                                        }
                                        if (file.redacted) {
                                            StatusPill(
                                                text = "已脱敏",
                                                containerColor = semantic.warning.container,
                                                contentColor = semantic.warning.foreground,
                                            )
                                        }
                                        val linesLabel = if (file.status == DependencyFileAuditStatus.MODIFIED && file.oldLineCount != null) {
                                            "${formatLineCount(file.oldLineCount)} → ${formatLineCount(file.lineCount)} 行"
                                        } else {
                                            "${formatLineCount(file.lineCount)} 行"
                                        }
                                        Text(
                                            text = linesLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                if (canOpen) {
                                    SnapshotOpenFullSourceChip(
                                        onClick = { onOpenFile.invoke(file.target) },
                                        label = "查看源码",
                                    )
                                }
                            }
                        }
                    }
                }

                if (hiddenCount > 0 || showAllFiles && inspection.files.size > MAX_INLINE_DEP_FILES) {
                    ToolExpandToggleRow(
                        expanded = showAllFiles,
                        moreText = "另有 $hiddenCount 个文件",
                        onToggle = { showAllFiles = !showAllFiles },
                    )
                }
            }
        }
    }
}

private sealed interface OpDiffState {
    data object Loading : OpDiffState
    data class Ready(val document: TextDiffDocument?) : OpDiffState
}

@Composable
private fun AsyncExpandableOpDiff(
    cacheKey: String,
    before: String?,
    after: String?,
    truncatedNote: String?,
) {
    val diffState = rememberDiffCalculation(
        input = before to after,
        fastSync = isFastSyncDiff(before, after),
    ) { (oldText, newText) ->
        OpDiffState.Ready(buildExpandableTextDiff(oldText, newText))
    } ?: OpDiffState.Loading

    var expandedContextIds by remember(cacheKey, before, after) {
        mutableStateOf(emptySet<Int>())
    }

    when (diffState) {
        OpDiffState.Loading -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DotLoading(size = 8.dp)
                Text(
                    text = "正在生成对比…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is OpDiffState.Ready -> {
            val doc = diffState.document
            if (doc != null) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (!doc.hasApproximateChanges) {
                        DiffStatsRow(additions = doc.additions, deletions = doc.deletions)
                    }
                    val rows = remember(doc, expandedContextIds) {
                        doc.toDisplayRows(expandedContextIds)
                    }
                    ExpandableDiffView(
                        rows = rows,
                        onExpandContext = { contextId ->
                            expandedContextIds = expandedContextIds + contextId
                        },
                        modifier = Modifier.fillMaxWidth(),
                        softWrap = true,
                    )
                    if (expandedContextIds.isNotEmpty()) {
                        Text(
                            text = "收起未变更上下文",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .align(Alignment.End)
                                .clip(RoundedCornerShape(6.dp))
                                .clickable { expandedContextIds = emptySet() }
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                    }
                    if (!truncatedNote.isNullOrBlank()) {
                        Text(
                            text = truncatedNote,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else {
                Text(
                    text = stringResource(R.string.ex_agent_edit_no_visual_diff),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ---------- Shared Extension Risk, Grants & Badges ----------

@Composable
internal fun ExtensionSimulationBanner(
    simulation: ExtensionApprovalSimulation,
    compact: Boolean,
) {
    when (simulation) {
        ExtensionApprovalSimulation.Idle,
        is ExtensionApprovalSimulation.Ready,
        -> Unit

        ExtensionApprovalSimulation.Loading -> {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                DotLoading(size = 8.dp)
                Text(
                    text = "正在只读模拟变更…",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        is ExtensionApprovalSimulation.Failed -> {
            val reason = remember(simulation.errorResult) {
                friendlyExtensionErrorText(simulation.errorResult)
                    ?: "预检失败，批准后可能无法执行"
            }
            val isStale = simulation.errorResult.editStrField("errorCode") == AgentTextEditErrorCode.STALE_REVISION.name
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Alert02,
                        contentDescription = null,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(15.dp),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (isStale) "版本已过期 · 模拟校验未通过" else "预检未通过 · 批准后可能执行失败",
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = reason,
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = if (compact) 3 else Int.MAX_VALUE,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HostPermissionRiskBanner(
    risk: HostPermissionSharingRisk,
    compact: Boolean,
) {
    val useError = risk.hasNetworkAccess
    val container = if (useError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.semanticColors.warning.container
    }
    val content = if (useError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.semanticColors.warning.foreground
    }
    val hostScope = buildList {
        if (risk.hasKvAccess) add("KV 本地存储")
        if (risk.allowedDomains.isNotEmpty()) add("网络域名 ${risk.allowedDomains.joinToString(", ")}")
        if (risk.allowedImageDomains.isNotEmpty()) add("卡片图片域名 ${risk.allowedImageDomains.joinToString(", ")}")
        if (risk.allowBackgroundHttp) add("回复后允许 HTTP")
        if (risk.capabilities.isNotEmpty()) add("能力 ${risk.capabilities.joinToString(", ")}")
    }
    val detail = if (hostScope.isNotEmpty()) {
        "公共库与宿主在同一 QuickJS 实例中执行，将共享宿主权限与数据（${hostScope.joinToString("；")}），锁定后不会随源库自动更新。"
    } else {
        "公共库与宿主在同一 QuickJS 实例中执行，可访问本次调用传入的参数与上下文，锁定后不会随源库自动更新。"
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = container,
        contentColor = content,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = HugeIcons.Shield01,
                contentDescription = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(15.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "公共库共享宿主权限风险",
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                )
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = if (compact) 3 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ExtensionGrantsSection(
    grants: ExtensionGrantSummary,
    showEmptyDeclaration: Boolean,
    compact: Boolean,
) {
    val hasAnyGrant = grants.hasElevatedRisk
    if (!hasAnyGrant && !showEmptyDeclaration) return

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!hasAnyGrant) {
            Text(
                text = if (grants.declared) "授权声明：无额外能力 · 无本地 KV 与网络权限" else "当前项目无额外能力与敏感权限",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return
        }

        if (grants.capabilities.isNotEmpty() || grants.kv == true) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (grants.capabilities.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.ex_agent_capabilities, grants.capabilities.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (grants.kv == true) {
                    StatusPill(
                        text = stringResource(R.string.ex_agent_kv_permission),
                        containerColor = MaterialTheme.semanticColors.warning.container,
                        contentColor = MaterialTheme.semanticColors.warning.foreground,
                    )
                }
            }
        }

        if (grants.allowedDomains.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = HugeIcons.Internet,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = stringResource(R.string.ex_agent_domain_permissions, grants.allowedDomains.joinToString(", ")),
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = if (compact) 2 else Int.MAX_VALUE,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        ExtensionImageAndBackgroundGrants(
            grants.allowedImageDomains.takeIf { it.isNotEmpty() },
            grants.allowBackgroundHttp?.takeIf { it },
        )
    }
}

internal fun JsonObject.previewExtensionDomains(key: String): List<String>? =
    (get(key) as? JsonArray)?.mapNotNull { item ->
        (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf(String::isNotBlank)
            ?.let(::redactFreeTextSecrets)
    }

@Composable
internal fun ExtensionImageAndBackgroundGrants(imageDomains: List<String>?, allowBackgroundHttp: Boolean?) {
    if (imageDomains != null) {
        val label = if (imageDomains.isEmpty()) "卡片图片域名已清空" else "卡片图片域名 ${imageDomains.joinToString(", ")}"
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
    if (allowBackgroundHttp != null) {
        Text(
            if (allowBackgroundHttp) "回复后允许 HTTP" else "回复后 HTTP 已关闭",
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

@Composable
private fun ExtensionFileOpBadge(
    opType: ExtensionFileOpType,
    rawOp: String,
) {
    val colors = MaterialTheme.semanticColors
    val (label, bg, fg) = when (opType) {
        ExtensionFileOpType.CREATE_PROJECT -> Triple("新建项目", colors.success.container, colors.success.foreground)
        ExtensionFileOpType.CREATE_FILE -> Triple("新建文件", colors.success.container, colors.success.foreground)
        ExtensionFileOpType.CREATE_DIRECTORY -> Triple("新建目录", colors.success.container, colors.success.foreground)
        ExtensionFileOpType.EDIT_FILE -> Triple("修改文件", colors.warning.container, colors.warning.foreground)
        ExtensionFileOpType.MOVE -> Triple("移动", colors.info.container, colors.info.foreground)
        ExtensionFileOpType.DELETE -> Triple("删除", colors.error.container, colors.error.foreground)
        ExtensionFileOpType.SET_ENTRY -> Triple("切换入口", colors.info.container, colors.info.foreground)
        ExtensionFileOpType.CONVERT_TO_ESM -> Triple("转为 ESM", colors.warning.container, colors.warning.foreground)
        ExtensionFileOpType.ADD_DEPENDENCY -> Triple("添加依赖", colors.success.container, colors.success.foreground)
        ExtensionFileOpType.UPDATE_DEPENDENCY -> Triple("升级依赖", colors.warning.container, colors.warning.foreground)
        ExtensionFileOpType.REMOVE_DEPENDENCY -> Triple("移除依赖", colors.error.container, colors.error.foreground)
        ExtensionFileOpType.UNKNOWN -> Triple(
            redactFreeTextSecrets(rawOp).ifBlank { "操作" },
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = bg,
        contentColor = fg,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            if (opType == ExtensionFileOpType.ADD_DEPENDENCY ||
                opType == ExtensionFileOpType.UPDATE_DEPENDENCY ||
                opType == ExtensionFileOpType.REMOVE_DEPENDENCY
            ) {
                Icon(
                    imageVector = HugeIcons.Package,
                    contentDescription = null,
                    modifier = Modifier.size(11.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
            )
        }
    }
}
