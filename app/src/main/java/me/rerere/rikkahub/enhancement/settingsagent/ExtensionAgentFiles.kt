package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionProjectEditor
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionRevisionMismatch
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.enhancement.extensions.LockedLibrary
import me.rerere.rikkahub.enhancement.extensions.MAX_PROJECT_PATH_LENGTH
import me.rerere.rikkahub.enhancement.extensions.extensionIdPattern
import me.rerere.rikkahub.enhancement.extensions.validateManifest
import me.rerere.rikkahub.enhancement.extensions.validateProject
import me.rerere.rikkahub.enhancement.extensions.validateProjectPath
import me.rerere.rikkahub.utils.JsonInstant

private const val MAX_OPERATIONS = 16
private const val MAX_OPERATION_RESULT_BYTES = 20_000
private val digestPattern = Regex("[0-9a-f]{64}")
private val extensionGet = SettingsAgentToolNames.EXTENSION_GET
private val operationFields = mapOf(
    "create_file" to setOf("relativePath", "content"),
    "edit_file" to setOf("relativePath", "edits"),
    "create_directory" to setOf("relativePath"),
    "move" to setOf("from", "to"),
    "delete" to setOf("relativePath"),
    "set_entry" to setOf("relativePath"),
    "convert_to_esm" to emptySet(),
    "add_dependency" to setOf("libraryId", "version", "digest"),
    "update_dependency" to setOf("libraryId", "version", "digest"),
    "remove_dependency" to setOf("libraryId", "version", "digest"),
)

private fun schema(type: String) = buildJsonObject { put("type", type) }
private val stringSchema = schema("string")
private val batchProperties = extensionGrantProperties + mapOf(
    "id" to stringSchema,
    "revision" to stringSchema,
    "manifest" to schema("object"),
    "source" to stringSchema,
    "operations" to buildJsonObject {
        put("type", "array")
        put("maxItems", MAX_OPERATIONS)
        putJsonObject("items") {
            put("type", "object")
            putJsonObject("properties") {
                putJsonObject("op") {
                    put("type", "string")
                    put("enum", JsonArray(operationFields.keys.map(::JsonPrimitive)))
                }
                for (field in listOf("relativePath", "content", "from", "to", "libraryId", "version", "digest")) {
                    put(field, stringSchema)
                }
                put("edits", editProperties.getValue("edits"))
            }
            putJsonArray("required") { add("op") }
        }
    },
)

internal fun createExtensionFilesTool(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.EXTENSION_FILES,
    "Apply up to $MAX_OPERATIONS QuickJS project operations atomically in order. Pass id, project revision, " +
        "and both capabilities and permissions (including empty grants). Paths are project-relative. " +
        "Use create_file(relativePath, content), edit_file(relativePath, edits with optional absolute UTF-16 matchOffset), " +
        "create_directory(relativePath), move(from, to), delete(relativePath) recursively for directories, " +
        "set_entry(relativePath), convert_to_esm, or add_dependency/update_dependency/remove_dependency(libraryId, version, digest). " +
        "For add/update use the installed library's contentDigest; for remove use the current lock. " +
        "To create a project, put grants in manifest and pass source for its entry instead of revision; use kind=library and moduleMode=esm for libraries.",
    mutationLock, batchProperties, listOf("id", "operations"),
) { input ->
    val request = ExtensionFilesRequest(input)
    val initial = if (request.createsProject) null else extensions.project(request.id)
    val manifest = request.manifestFor(initial, policy)
    lateinit var report: JsonObject
    val edit: ExtensionProjectEditor.() -> Unit = {
        request.checkPermissions(manifest, policy)
        report = request.applyTo(this, initial)
    }
    val updated = if (initial == null) {
        extensions.createProject(manifest, requireNotNull(request.source), edit)
    } else {
        extensions.mutateProject(request.id, requireNotNull(request.revision), edit = edit)
    }
    JsonObject(report + mapOf(
        "revision" to JsonPrimitive(updated.revision),
        "contentDigest" to JsonPrimitive(updated.contentDigest),
    ))
}

/** Local approval preview; simulates the same operations without writing the package or KV. */
internal suspend fun previewExtensionFiles(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    input: JsonObject,
): JsonObject = withContext(Dispatchers.Default) {
    try {
        val request = ExtensionFilesRequest(input)
        val installed = extensions.listInstalled()
        val initial = installed.firstOrNull { it.manifest.id == request.id }
        val manifest = request.manifestFor(initial, policy)
        request.checkPermissions(manifest, policy)
        val baseline = initial ?: InstalledExtension(manifest, false, requireNotNull(request.source), 0)
        val editor = ExtensionProjectEditor(baseline, installed)
        val report = request.applyTo(editor, initial)
        val draft = editor.finish()
        validateProject(draft)
        JsonObject(report + ("contentDigest" to JsonPrimitive(draft.contentDigest)))
    } catch (e: ExtensionAgentOperationFailure) {
        e.result
    } catch (_: ExtensionRevisionMismatch) {
        AgentTextEditFailure(AgentTextEditErrorCode.STALE_REVISION, extensionGet).result
    } catch (e: IllegalArgumentException) {
        extensionOperationError(e)
    }
}

internal suspend fun previewExtensionEdit(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    input: JsonObject,
): JsonObject = withContext(Dispatchers.Default) {
    try {
        val id = input.requireText("id")
        val project = extensions.project(id)
        val revision = input.requireText("revision")
        project.checkAgentProjectRevision(revision)
        requireAgentExtensionGrants(id, project, input, policy)
        val path = input.text("relativePath") ?: project.manifest.entry
        validateAgentProjectPath(path)
        val source = requireNotNull(project.readFile(path)) { "Project file does not exist" }
        val edit = applyExtensionFileEdits(path, source, input["edits"])
        extensionOperationResult(id, project.manifest, revision, listOf(
            OperationReport(
                buildJsonObject {
                    put("op", "edit_file")
                    put("relativePath", extensionPreviewText(path))
                },
                buildJsonObject { put("diff", extensionEditDetails(edit, source.length)) },
            ),
        ))
    } catch (e: ExtensionAgentOperationFailure) {
        e.result
    } catch (_: ExtensionRevisionMismatch) {
        AgentTextEditFailure(AgentTextEditErrorCode.STALE_REVISION, extensionGet).result
    } catch (e: IllegalArgumentException) {
        extensionOperationError(e)
    }
}

internal fun applyExtensionFileEdits(path: String, source: String, edits: JsonElement?): AgentTextEdit =
    try {
        applyAgentTextEdits(source, edits, extensionGet)
    } catch (e: AgentTextEditFailure) {
        throw ExtensionAgentOperationFailure(JsonObject(e.result + ("relativePath" to JsonPrimitive(extensionPreviewText(path)))))
    }

private class ExtensionFilesRequest(private val input: JsonObject) {
    val id = input.requireText("id")
    val revision = input.text("revision")
    private val provided = input["manifest"]?.let {
        require(it is JsonObject) { "Expected a manifest object" }
        it
    }
    val createsProject get() = provided != null
    val source = input.text("source")
    private val operations = input["operations"] as? JsonArray

    init {
        require(input.keys.all { it in batchProperties }) { "Unknown project operation argument" }
        require(extensionIdPattern.matches(id)) { "Invalid extension ID" }
        require(operations != null && operations.size in (if (createsProject) 0 else 1)..MAX_OPERATIONS) {
            "Provide an operations array with up to $MAX_OPERATIONS operations"
        }
        if (createsProject) {
            require(revision == null && source != null) { "For creation, provide manifest and source without revision" }
            require(source.isEditableText()) { "Cannot write credentials or redaction markers into project files" }
            require(input.keys.none { it in extensionGrantProperties }) { "Declare creation grants inside manifest" }
        } else {
            require(revision != null && source == null) { "For existing projects, provide revision and file operations" }
        }
    }

    fun manifestFor(existing: InstalledExtension?, policy: SettingsAgentPolicyStore): ExtensionManifest {
        if (provided != null) {
            require(existing == null) { "Extension ID already exists" }
            require(provided.text("id")?.let { it == id } != false) { "Extension IDs disagree" }
            val manifest = effectiveExtensionManifest(id, provided, null)
            require(!manifest.missingGrants(provided)) { "Explicitly supply both capabilities and permissions" }
            require(manifest.dependencies.isEmpty()) { "Declare dependencies through add_dependency operations" }
            validateManifest(manifest)
            return manifest
        }
        if (existing == null) throw ExtensionRevisionMismatch()
        existing.checkAgentProjectRevision(revision)
        requireAgentExtensionGrants(id, existing, input, policy, explicit = true)
        return existing.manifest
    }

    fun checkPermissions(manifest: ExtensionManifest, policy: SettingsAgentPolicyStore) {
        checkExtensionPermissions(manifest, policy.isAllowSensitiveWrites())
    }

    fun applyTo(editor: ExtensionProjectEditor, initial: InstalledExtension?): JsonObject {
        val reports = buildList {
            if (initial == null) {
                add(OperationReport(
                    buildJsonObject {
                        put("op", "create_project")
                        put("relativePath", extensionPreviewText(editor.manifest.entry))
                        put("kind", Json.encodeToJsonElement(editor.manifest.kind))
                    },
                    buildJsonObject { put("diff", creationDiff(requireNotNull(source))) },
                ))
            }
            requireNotNull(operations).forEachIndexed { index, operation ->
                add(editor.applyAgentOperation(index, operation))
            }
        }
        return extensionOperationResult(id, editor.manifest, revision, reports)
    }
}

internal class ExtensionAgentOperationFailure(val result: JsonObject) : IllegalArgumentException()

private fun extensionOperationError(error: IllegalArgumentException): JsonObject = when (error) {
    is AgentTextEditFailure -> error.result
    else -> buildJsonObject {
        val message = if (error is kotlinx.serialization.SerializationException) null else error.message
        put("error", message?.let { extensionPreviewText(it, 300) } ?: "Invalid project operation")
    }
}

private data class OperationReport(val summary: JsonObject, val details: JsonObject = buildJsonObject {})

private fun ExtensionProjectEditor.applyAgentOperation(index: Int, element: JsonElement): OperationReport {
    require(element is JsonObject) { "Expected an object in operations[$index]" }
    val op = element.requireText("op")
    val fields = requireNotNull(operationFields[op]) { "Unknown operation in operations[$index]" }
    val target = buildJsonObject {
        put("op", op)
        put("operationIndex", index)
        for (key in listOf("relativePath", "from", "to", "libraryId")) {
            element.text(key)?.let { put(key, extensionPreviewText(it)) }
        }
    }
    fun path(key: String = "relativePath") = element.requireText(key).also(::validateAgentProjectPath)
    try {
        require(element.keys == fields + "op") { "Expected fields: ${fields.joinToString()}" }
        val summary = target.toMutableMap()
        val details = buildJsonObject {
            when (op) {
                "create_file" -> {
                    val content = element.requireText("content")
                    require(content.isEditableText()) { "Cannot write credentials or redaction markers into project files" }
                    createFile(path(), content)
                    put("diff", creationDiff(content))
                }
                "edit_file" -> {
                    val path = path()
                    val source = requireNotNull(readFile(path)) { "Project file does not exist" }
                    val edit = applyAgentTextEdits(source, element["edits"], extensionGet)
                    writeFile(path, edit.text)
                    val report = extensionEditDetails(edit, source.length)
                    summary["matchOffsets"] = report.getValue("matchOffsets")
                    put("diff", report)
                }
                "create_directory" -> createDirectory(path())
                "move", "delete" -> {
                    val from = path(if (op == "move") "from" else "relativePath")
                    val affected = pathsAt(from)
                    require(affected.isNotEmpty()) { "Project path does not exist" }
                    summary["isDirectory"] = JsonPrimitive(affected.first().isDirectory)
                    summary["fileCount"] = JsonPrimitive(affected.count { !it.isDirectory })
                    summary["directoryCount"] = JsonPrimitive(affected.count { it.isDirectory })
                    putJsonArray("affectedPaths") {
                        affected.take(4).forEach { add(extensionPreviewText(it.path)) }
                    }
                    if (affected.size > 4) put("affectedPathsTruncated", true)
                    if (op == "move") {
                        move(from, path("to"))
                    } else {
                        readFile(from)?.let { put("diff", deletionDiff(it)) }
                        delete(from)
                    }
                }
                "set_entry" -> {
                    summary["previousEntry"] = JsonPrimitive(extensionPreviewText(manifest.entry))
                    setEntry(path())
                }
                "convert_to_esm" -> {
                    require(manifest.moduleMode == ExtensionModuleMode.CLASSIC) { "Project is already an ES module" }
                    summary["relativePath"] = JsonPrimitive(extensionPreviewText(manifest.entry))
                    summary["previousModuleMode"] = JsonPrimitive("classic")
                    summary["moduleMode"] = JsonPrimitive("esm")
                    manifest = manifest.copy(moduleMode = ExtensionModuleMode.ESM)
                }
                "add_dependency", "update_dependency", "remove_dependency" -> {
                    val id = element.requireText("libraryId")
                    val version = element.requireText("version")
                    val digest = element.requireText("digest")
                    require(extensionIdPattern.matches(id) && digestPattern.matches(digest)) { "Invalid library ID or digest" }
                    val old = lockedLibrary(id)
                    if (old != null) summary["previousLibrary"] = old.agentSummary()
                    when (op) {
                        "remove_dependency" -> {
                            require(old != null && old.version == version && old.digest == digest) {
                                "Locked library changed. Re-read the project's lockedLibraries."
                            }
                            removeLibrary(id)
                        }
                        else -> {
                            require((old == null) == (op == "add_dependency")) { "Use the operation matching the current lock" }
                            lockLibrary(id, digest)
                            val locked = checkNotNull(lockedLibrary(id))
                            require(locked.version == version) { "Library version changed. Re-read the library." }
                            summary["library"] = locked.agentSummary()
                        }
                    }
                }
            }
        }
        return OperationReport(JsonObject(summary), details)
    } catch (e: IllegalArgumentException) {
        throw ExtensionAgentOperationFailure(JsonObject(target + extensionOperationError(e)))
    }
}

private fun extensionOperationResult(
    id: String,
    manifest: ExtensionManifest,
    baseRevision: String?,
    reports: List<OperationReport>,
): JsonObject {
    val header = buildJsonObject {
        put("id", id)
        put("name", extensionPreviewText(manifest.name, 120))
        put("entry", extensionPreviewText(manifest.entry))
        put("moduleMode", Json.encodeToJsonElement(manifest.moduleMode))
        put("capabilities", Json.encodeToJsonElement(manifest.capabilities))
        put("permissions", JsonInstant.encodeToJsonElement(manifest.permissions))
        put("operationCount", reports.size)
        if (baseRevision != null) put("baseRevision", baseRevision)
    }
    val essential = reports.sumOf { it.summary.toString().encodeToByteArray().size + 1 }
    var remaining = MAX_OPERATION_RESULT_BYTES - header.toString().encodeToByteArray().size - essential
    require(remaining >= 0) { "Operation paths and summaries are too large. Use a smaller batch." }
    var truncated = false
    val operations = reports.map { report ->
        val extra = report.details.toString().encodeToByteArray().size
        if (extra > remaining) {
            truncated = true
            report.summary
        } else {
            remaining -= extra
            JsonObject(report.summary + report.details)
        }
    }
    return buildJsonObject {
        header.forEach { (key, value) -> put(key, value) }
        put("operations", JsonArray(operations))
        if (truncated) put("detailsTruncated", true)
    }
}

private fun creationDiff(content: String) = buildJsonObject {
    put("beforeLength", 0)
    put("afterLength", content.length)
    put("after", extensionPreviewText(content, 240))
    if (content.length > 240) put("truncated", true)
}

private fun deletionDiff(content: String) = buildJsonObject {
    put("beforeLength", content.length)
    put("afterLength", 0)
    put("before", extensionPreviewText(content, 240))
    if (content.length > 240) put("truncated", true)
}

internal fun extensionEditDetails(edit: AgentTextEdit, beforeLength: Int): JsonObject = buildJsonObject {
    val changes = edit.changes.sortedBy { it.editIndex }
    put("beforeLength", beforeLength)
    put("afterLength", edit.text.length)
    put("matchOffsets", JsonArray(changes.map { JsonPrimitive(it.matchOffset) }))
    putJsonArray("changes") {
        for (change in changes.take(3)) add(buildJsonObject {
            put("editIndex", change.editIndex)
            put("matchOffset", change.matchOffset)
            put("before", extensionPreviewText(change.old, 90))
            put("after", extensionPreviewText(change.new, 90))
            if (change.old.length > 90 || change.new.length > 90) put("truncated", true)
        })
    }
    if (edit.changes.size > 3) put("changesTruncated", true)
}

internal fun InstalledExtension.checkAgentProjectRevision(revision: String?, required: Boolean = true) {
    if (revision == null && required) throw IllegalArgumentException("Read the project and supply its revision")
    if (revision != null && revision != this.revision) throw ExtensionRevisionMismatch()
}

internal fun requireAgentExtensionGrants(
    id: String,
    existing: InstalledExtension,
    input: JsonObject,
    policy: SettingsAgentPolicyStore,
    explicit: Boolean = false,
) {
    val grants = JsonObject(input.filterKeys { it in extensionGrantProperties })
    require((!explicit || grants.keys == extensionGrantProperties.keys) && !existing.manifest.missingGrants(grants)) {
        "Explicitly supply both capabilities and permissions"
    }
    (grants["permissions"] as? JsonObject)?.flag("kv")
    val declared = effectiveExtensionManifest(id, grants, existing, replacingSource = true)
    require(declared == existing.manifest) { "Capabilities and permissions must match the installed extension" }
    checkExtensionPermissions(existing.manifest, policy.isAllowSensitiveWrites())
}

internal fun validateAgentProjectPath(path: String) {
    require(!path.containsRedactionMarker()) { "Supply the original project path" }
    try {
        validateProjectPath(path)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("Invalid or reserved project path")
    }
}

internal fun extensionPreviewText(text: String, limit: Int = MAX_PROJECT_PATH_LENGTH): String {
    val visible = redactFreeTextSecrets(text)
    return visible.take(visible.safeTextBoundary(limit))
}

internal fun redactExtensionJson(element: JsonElement): JsonElement {
    fun redactText(value: JsonElement): JsonElement = when (value) {
        is JsonObject -> JsonObject(value.entries.associate { (key, child) ->
            redactFreeTextSecrets(key) to redactText(child)
        })
        is JsonArray -> JsonArray(value.map(::redactText))
        is JsonPrimitive -> if (value.isString) JsonPrimitive(redactFreeTextSecrets(value.content)) else value
    }
    return redactText(redactJson(element))
}

private fun LockedLibrary.agentSummary() = buildJsonObject {
    put("id", id)
    put("version", extensionPreviewText(version, 80))
    put("digest", digest)
    put("entry", extensionPreviewText(manifest.entry))
}

internal fun extensionSourcePage(source: String, offset: Int, requestedLimit: Int?, query: String?): JsonObject {
    val visible = redactFreeTextSecrets(source)
    val redacted = !source.isEditableText(visible)
    var limit = requestedLimit?.coerceAtMost(8000) ?: if (query == null) 4_000 else 600
    require(limit >= 0) { "Invalid text range: limit must be >= 0" }
    if (redacted && query != null) limit = 0
    while (true) {
        val page = textPage(visible, offset, limit, query)
        if (page.toString().encodeToByteArray().size < 9_000) {
            return if (redacted) JsonObject(page + ("redacted" to JsonPrimitive(true))) else page
        }
        limit /= 2
    }
}

internal fun extensionProjectMetadata(extension: InstalledExtension, input: JsonObject, query: String?): JsonObject =
    buildJsonObject {
        val tree = extension.fileTree()
        put("kind", Json.encodeToJsonElement(extension.manifest.kind))
        put("moduleMode", Json.encodeToJsonElement(extension.manifest.moduleMode))
        put("fileCount", tree.count { !it.isDirectory })
        put("directoryCount", tree.count { it.isDirectory })
        putExtensionPage("fileTree", "nextTreeOffset", tree.size, input.number("treeOffset", 0), 2_000) { index ->
            val item = tree[index]
            buildJsonObject {
                put("relativePath", extensionPreviewText(item.path))
                put("isDirectory", item.isDirectory)
            }
        }
        val locks = extension.lockedLibraries.values.sortedBy { it.id }
        put("lockedLibraryCount", locks.size)
        putExtensionPage("lockedLibraries", "nextLibraryOffset", locks.size, input.number("libraryOffset", 0), 2_000) {
            locks[it].agentSummary()
        }
        if (query != null) {
            val files = tree.filterNot { it.isDirectory }
            putExtensionPage("searchResults", "nextSearchOffset", files.size, input.number("searchOffset", 0), 4_000) { index ->
                val path = files[index].path
                val source = checkNotNull(extension.readFile(path))
                if (!source.isEditableText() || source.nextAgentTextMatch(query, 0) < 0) {
                    null
                } else {
                    var width = minOf(query.length + 64, 240)
                    var page = textPage(source, 0, width, query)
                    while (page.getValue("hits").toString().encodeToByteArray().size > 2_400) {
                        width /= 2
                        page = textPage(source, 0, width, query)
                    }
                    buildJsonObject {
                        put("relativePath", extensionPreviewText(path))
                        put("hits", page.getValue("hits"))
                        page["nextHitsOffset"]?.let { put("nextHitsOffset", it) }
                    }
                }
            }
        }
    }

private fun JsonObjectBuilder.putExtensionPage(
    key: String,
    nextKey: String,
    total: Int,
    offset: Int,
    byteLimit: Int,
    itemAt: (Int) -> JsonObject?,
) {
    require(offset >= 0) { "Project offsets must be non-negative" }
    var cursor = offset.coerceAtMost(total)
    var remaining = byteLimit
    putJsonArray(key) {
        while (cursor < total) {
            val item = itemAt(cursor)
            if (item != null) {
                remaining -= item.toString().encodeToByteArray().size + 1
                if (remaining < 0 && cursor > offset) break
                add(item)
            }
            cursor++
        }
    }
    if (cursor < total) put(nextKey, cursor)
}
