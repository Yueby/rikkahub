package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.json.*
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.utils.JsonInstant
import kotlin.uuid.Uuid

private val strictJson = Json(JsonInstant) { ignoreUnknownKeys = false }

fun encodeSettingsJson(settings: Settings): JsonObject = JsonInstant.encodeToJsonElement(settings).jsonObject

fun decodeSettingsStrict(element: JsonElement): Settings = try {
    strictJson.decodeFromJsonElement<Settings>(element).also { require(!it.init) }
} catch (_: IllegalArgumentException) {
    // Serialization errors can include excerpts of the original, unredacted JSON.
    throw IllegalArgumentException("Invalid settings JSON: check field names, types, and required properties")
}

@Serializable
data class SettingsPatchOperation(val op: String, val path: String, val value: JsonElement? = null)

@Serializable
data class SettingDiffItem(val path: String, val op: String, val beforeSummary: String, val afterSummary: String)

data class SettingsPatchResult(
    val settings: Settings,
    val diff: List<SettingDiffItem>,
    val affectsConversationDefaults: Boolean,
    internal val displayMetadata: JsonObject? = null,
)

internal sealed interface PathSegment {
    data class Key(val name: String) : PathSegment
    data class Id(val value: String) : PathSegment
}

private val selector = Regex("""(.*)\[id=(.+)]""")
private val invalidEscape = Regex("~(?![01])")
private val indexPattern = Regex("0|[1-9][0-9]*")

internal fun parseSettingsPath(path: String): List<PathSegment> {
    if (path.isEmpty()) return emptyList()
    require(path.startsWith("/") && path.length <= 2048) { "Expected a JSON Pointer" }
    return path.drop(1).split('/').flatMap { raw ->
        require(!invalidEscape.containsMatchIn(raw)) { "Invalid JSON Pointer escape" }
        val key = raw.replace("~1", "/").replace("~0", "~")
        val match = selector.matchEntire(key) ?: return@flatMap listOf(PathSegment.Key(key))
        val (property, id) = match.destructured
        buildList<PathSegment> {
            if (property.isNotEmpty()) add(PathSegment.Key(property))
            add(PathSegment.Id(id))
        }
    }.also { require(it.size <= 64) { "Settings path is too deep" } }
}

internal fun hasNumericArrayIndex(operations: List<SettingsPatchOperation>): Boolean =
    operations.any { operation ->
        parseSettingsPath(operation.path).any { it is PathSegment.Key && it.name.toIntOrNull() != null }
    }

// Diffs compare the endpoints of the entire batch. An index can refer to different
// items at those endpoints, including when a later operation moves the edited item.
internal fun List<SettingDiffItem>.withoutShiftedComparisons(): List<SettingDiffItem> {
    if (size < 2) return this
    val paths = map { runCatching { parseSettingsPath(it.path) }.getOrDefault(emptyList()) }
    fun PathSegment.index() = (this as? PathSegment.Key)?.name?.toIntOrNull()
    fun sameItem(a: PathSegment, b: PathSegment) = a == b ||
        a is PathSegment.Id && b.index() != null || b is PathSegment.Id && a.index() != null

    return mapIndexed { i, diff ->
        val path = paths[i]
        val lastIndex = path.indexOfLast { it.index() != null || it == PathSegment.Key("-") }
        val unstable = lastIndex >= 0 && indices.any { j ->
            // An ID edit can remove an item during normalization (distinctBy). Older records
            // only have paths, so handle it like a structural edit to the containing list.
            val changesId = paths[j].lastOrNull() == PathSegment.Key("id")
            val other = if (changesId) paths[j].dropLast(1) else paths[j]
            if (i == j || other.lastIndex > lastIndex) return@any false
            if (other.isEmpty()) return@any true
            val end = other.lastIndex
            if (!(0 until end).all { sameItem(path[it], other[it]) }) return@any false
            val target = path[end]
            val edit = other.last()
            // Historical whole-item edits don't record whether they changed the ID.
            val replacesItem = (this[j].op == "replace" || this[j].op == "merge") &&
                (edit is PathSegment.Id || edit.index() != null)
            val shiftsItems = changesId || replacesItem || this[j].op == "add" || this[j].op == "remove"
            if (shiftsItems && (target.index() != null || target == PathSegment.Key("-"))) {
                edit is PathSegment.Id || (edit.index() ?: return@any false) <= (target.index() ?: Int.MAX_VALUE)
            } else {
                sameItem(target, edit)
            }
        }
        if (unstable) diff.copy(beforeSummary = "", afterSummary = "") else diff
    }
}

private fun JsonArray.index(segment: PathSegment, allowEnd: Boolean = false): Int? = when (segment) {
    is PathSegment.Key -> when {
        segment.name == "-" && allowEnd -> size
        indexPattern.matches(segment.name) -> segment.name.toIntOrNull()?.takeIf { it < size || allowEnd && it == size }
        else -> null
    }
    is PathSegment.Id -> indices.filter {
        ((get(it) as? JsonObject)?.get("id") as? JsonPrimitive)?.content == segment.value
    }.singleOrNull()
}

private fun JsonElement.child(segment: PathSegment): JsonElement? = when (this) {
    is JsonObject -> (segment as? PathSegment.Key)?.let { get(it.name) }
    is JsonArray -> index(segment)?.let(::get)
    else -> null
}

private fun JsonElement.at(path: List<PathSegment>): JsonElement? =
    path.fold(this as JsonElement?) { current, segment -> current?.child(segment) }

// A null segment is a UUID selector. Never treat a user-supplied property name as a selector.
private val editableTextFields = setOf(
    listOf("titlePrompt"), listOf("translatePrompt"), listOf("ocrPrompt"), listOf("suggestionPrompt"),
    listOf("assistants", null, "systemPrompt"),
    listOf("assistants", null, "messageTemplate"),
    listOf("assistants", null, "compressPrompt"),
    listOf("assistants", null, "regexes", null, "findRegex"),
    listOf("assistants", null, "regexes", null, "replaceString"),
    listOf("quickMessages", null, "content"),
    listOf("modeInjections", null, "content"),
    listOf("lorebooks", null, "entries", null, "content"),
)

private fun List<PathSegment>.editPath(): String? {
    if (map { (it as? PathSegment.Key)?.name } !in editableTextFields) return null
    return buildString {
        for (segment in this@editPath) when (segment) {
            is PathSegment.Key -> append("/${segment.name}")
            is PathSegment.Id -> {
                if (Uuid.parseOrNull(segment.value) == null) return null
                append("[id=${segment.value}]")
            }
        }
    }
}

internal fun isSettingsPatchTextPath(path: String): Boolean {
    val segments = runCatching { parseSettingsPath(path) }.getOrNull() ?: return false
    return !isSensitiveSettingsPath(path) &&
        segments.map { segment ->
            when (segment) {
                is PathSegment.Id -> {
                    if (Uuid.parseOrNull(segment.value) == null) return false
                    null
                }
                is PathSegment.Key -> segment.name.takeUnless(indexPattern::matches)
            }
        } in editableTextFields
}

// Reads may use indexes. Return the resolved UUID path so the write survives list reordering.
private fun JsonElement.resolveEditPath(path: List<PathSegment>, allowMissingLeaf: Boolean = false): String? {
    var current = this
    return path.mapIndexed { index, segment ->
        val parent = current
        val child = parent.child(segment)
        current = if (child == null && allowMissingLeaf && index == path.lastIndex &&
            parent is JsonObject && segment is PathSegment.Key
        ) {
            JsonNull
        } else child ?: return null
        if (parent is JsonArray && segment is PathSegment.Key) {
            val id = (current as? JsonObject)?.get("id") as? JsonPrimitive ?: return null
            PathSegment.Id(id.content).also { if (parent.index(it) == null) return null }
        } else segment
    }.editPath()
}

private data class PatchTextEndpoint(
    val target: String,
    val startsAtOriginal: Boolean,
    val afterOperation: JsonElement?,
)

internal fun prepareSettingsEdit(
    settings: Settings,
    path: String,
    revision: String,
    edits: JsonElement?,
    allowSensitiveWrites: Boolean,
): SnapshotUpdate<AgentTextEdit> {
    val segments = parseSettingsPath(path)
    val target = requireNotNull(segments.editPath()) { "Use an editable text field with [id=UUID] selectors from settings_get" }
    val root = encodeSettingsJson(settings)
    val value = root.at(segments)
    require(value is JsonPrimitive && value.isString) { "Target missing or ambiguous. Read it again with settings_get." }
    if (textRevision(target, value.content) != revision) {
        throw AgentTextEditFailure(AgentTextEditErrorCode.STALE_REVISION, SettingsAgentToolNames.SETTINGS_GET)
    }
    val edit = applyAgentTextEdits(value.content, edits, SettingsAgentToolNames.SETTINGS_GET)
    if (segments.getOrNull(2) == PathSegment.Key("regexes")) {
        val pattern = if (segments.last() == PathSegment.Key("findRegex")) edit.text else {
            root.at(segments.dropLast(1) + PathSegment.Key("findRegex"))!!.jsonPrimitive.content
        }
        require(runCatching { Regex(pattern) }.isSuccess) { "Invalid regular expression. Check escaping and grouping." }
    }
    val operation = SettingsPatchOperation("replace", target, JsonPrimitive(edit.text))
    // settings_edit 已经携带逐处替换的片段，不必再为整篇正文生成显示数据。
    val patch = SettingsPathEngine.applyPatch(settings, listOf(operation), allowSensitiveWrites, captureTextChanges = false)
    require(encodeSettingsJson(patch.settings).at(segments) == operation.value) { "Settings normalization changed the edited field" }
    return SnapshotUpdate(patch.settings, listOf(target), edit)
}

private val uuidLists = setOf(
    "assistants", "regexes", "lorebooks", "entries", "modeInjections", "quickMessages",
    "assistantTags", "customThemes", "mcpServers", "providers", "models", "ttsProviders",
    "asrProviders", "mediaGenerationProviders",
)
private val conversationFields = setOf(
    "chatModelId", "reasoningLevel", "enableWebSearch", "builtInSearch", "mcpServers",
    "workspaceId", "extraWorkspaceIds", "enabledSkills", "enabledExtensionIds", "modeInjectionIds", "lorebookIds",
)

object SettingsPathEngine {
    fun buildOverview(
        settings: Settings,
        extensions: List<InstalledExtension>,
        skills: List<SkillMetadata>,
        snapshots: List<SettingsSnapshotMeta>,
        automationTaskCount: Int? = null,
    ): JsonObject {
        val sections = encodeSettingsJson(settings)
        return buildJsonObject {
            put("sections", buildJsonObject {
                sections.forEach { (name, value) ->
                    put(name, when (value) {
                        is JsonArray -> buildJsonObject { put("count", value.size) }
                        is JsonObject -> buildJsonObject { put("fields", value.size) }
                        else -> buildJsonObject { put("kind", "value") }
                    })
                }
            })
            for (name in listOf(
                "assistants", "lorebooks", "modeInjections", "quickMessages",
                "providers", "mcpServers", "customThemes",
            )) {
                val items = sections[name] as? JsonArray ?: continue
                put(name, JsonArray(items.take(20).mapNotNull { item ->
                    val obj = item as? JsonObject ?: return@mapNotNull null
                    buildJsonObject {
                        obj["id"]?.let { put("id", it) }
                        val label = (obj["name"] ?: obj["title"]) as? JsonPrimitive
                        label?.let { put("name", it.content.take(100)) }
                        val models = obj["models"] as? JsonArray
                        if (name == "providers" && models != null) {
                            put("modelCount", models.size)
                            put("models", JsonArray(models.take(8).mapNotNull {
                                val model = it as? JsonObject
                                (model?.get("displayName") ?: model?.get("modelId"))
                                    ?.let { field -> (field as? JsonPrimitive)?.content }
                                    ?.take(80)?.let(::JsonPrimitive)
                            }))
                        }
                        if (name == "assistants") {
                            (obj["enabledExtensionIds"] as? JsonArray)?.let { put("enabledExtensionIds", it) }
                            (obj["lorebookIds"] as? JsonArray)?.let { put("lorebookIds", it) }
                        }
                        val entries = obj["entries"] as? JsonArray
                        if (name == "lorebooks" && entries != null) {
                            put("entryCount", entries.size)
                            put("entries", JsonArray(entries.take(20).mapNotNull { entryEl ->
                                val entry = entryEl as? JsonObject ?: return@mapNotNull null
                                buildJsonObject {
                                    entry["id"]?.let { put("id", it) }
                                    val entryLabel = (entry["name"] ?: entry["comment"] ?: entry["title"]) as? JsonPrimitive
                                    entryLabel?.let { put("name", it.content.take(80)) }
                                    entry["enabled"]?.let { put("enabled", it) }
                                    (entry["keys"] as? JsonArray)?.take(5)?.takeIf { it.isNotEmpty() }?.let {
                                        put("keys", JsonArray(it))
                                    }
                                    (entry["content"] as? JsonPrimitive)?.takeIf { it.isString }?.let {
                                        put("contentLength", it.content.length)
                                    }
                                }
                            }))
                        }
                    }
                }))
            }
            put("extensionCount", extensions.size)
            automationTaskCount?.let { put("automationTaskCount", it) }
            put("extensions", JsonArray(extensions.take(20).map { extensionSummary(it) }))
            put("skillCount", skills.size)
            put("skills", JsonArray(skills.take(20).map { skillSummary(it) }))
            put("snapshots", JsonInstant.encodeToJsonElement(snapshots.take(10).map {
                it.copy(summary = it.summary.take(120), changedPaths = it.changedPaths.take(3).map { path -> path.take(120) })
            }))
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    fun describeSchema(path: String): JsonObject {
        var descriptors = listOf(Settings.serializer().descriptor)
        val segments = parseSettingsPath(path)
        for ((index, segment) in segments.withIndex()) {
            if (segment == PathSegment.Key("type") && descriptors.any { it.kind == PolymorphicKind.SEALED }) {
                require(index == segments.lastIndex) { "Invalid schema path" }
                return buildJsonObject {
                    put("kind", "ENUM")
                    put("nullable", false)
                    put("values", JsonArray(descriptors.flatMap { it.variants() }.map { JsonPrimitive(it.first) }.distinct()))
                }
            }
            descriptors = descriptors.flatMap { it.descend(segment) }.distinct()
            require(descriptors.isNotEmpty()) { "Unknown settings schema path" }
        }
        return if (descriptors.size == 1) descriptors.single().describe() else buildJsonObject {
            put("anyOf", JsonArray(descriptors.map { it.describe() }))
        }
    }

    fun readPath(
        settings: Settings, path: String, maxDepth: Int = 4, offset: Int = 0, limit: Int? = null, query: String? = null,
    ): JsonObject {
        require(offset >= 0 && (limit == null || limit >= 1)) { "Invalid pagination: offset must be >= 0 and limit >= 1" }
        val effectiveDepth = maxDepth.coerceIn(0, 16)
        val segments = parseSettingsPath(path)
        val root = redactJson(encodeSettingsJson(settings))
        val value = requireNotNull(root.at(segments)) {
            "Settings path does not exist"
        }
        val text = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
        if (text != null) {
            val target = root.resolveEditPath(segments)
            val visible = if (target != null || query != null) redactFreeTextSecrets(text) else text
            val page = textPage(visible, offset, limit, query)
            return boundedSettingsResult(buildJsonObject {
                put("path", path)
                if (target != null) {
                    if (text.isEditableText(visible)) {
                        put("editPath", target)
                        put("revision", textRevision(target, text))
                    } else {
                        put("redacted", true)
                    }
                }
                page.forEach { (key, item) -> put(if (key == "text") "value" else key, item) }
            })
        }
        require(query == null) { "Use query on an individual text field" }
        val arrayLimit = (limit ?: 50).coerceIn(1, 250)
        val page = if (value is JsonArray) {
            val safeOffset = offset.coerceAtMost(value.size)
            JsonArray(value.drop(safeOffset).take(arrayLimit))
        } else {
            value
        }

        fun buildResponse(depth: Int, maxNestedStringChars: Int?): JsonObject = buildJsonObject {
            put("path", path)
            if (value is JsonArray) {
                val safeOffset = offset.coerceAtMost(value.size)
                val nextOffset = (safeOffset + (page as JsonArray).size).coerceAtMost(value.size)
                put("total", value.size)
                put("offset", safeOffset)
                put("hasMore", nextOffset < value.size)
                put("nextOffset", nextOffset)
            }
            if (maxNestedStringChars != null) {
                put("nestedStringsPreviewed", true)
            }
            put("value", page.truncate(depth, arrayLimit, maxNestedStringChars))
        }

        val full = buildResponse(effectiveDepth, maxNestedStringChars = null)
        if (full.toString().encodeToByteArray().size < SETTINGS_RESULT_MAX_BYTES) return full

        // Gracefully fit large structured objects/arrays (e.g. lorebooks) by previewing long nested strings
        // and reducing depth before ever dropping the payload.
        for (stringCap in listOf(280, 100)) {
            val previewed = buildResponse(effectiveDepth, maxNestedStringChars = stringCap)
            if (previewed.toString().encodeToByteArray().size < SETTINGS_RESULT_MAX_BYTES) return previewed
        }
        for (reducedDepth in (effectiveDepth - 1).coerceAtMost(3) downTo 1) {
            val compacted = buildResponse(reducedDepth, maxNestedStringChars = 100)
            if (compacted.toString().encodeToByteArray().size < SETTINGS_RESULT_MAX_BYTES) return compacted
        }
        return boundedSettingsResult(full)
    }

    fun applyPatch(
        settings: Settings,
        operations: List<SettingsPatchOperation>,
        allowSensitiveWrites: Boolean,
        captureTextChanges: Boolean = true,
    ): SettingsPatchResult {
        require(!settings.init && operations.size in 1..100) { "Expected 1–100 operations on loaded settings" }
        val original = encodeSettingsJson(settings)
        var current = original
        val textEndpoints = mutableListOf<PatchTextEndpoint?>()
        val resultPaths = operations.map { operation ->
            require(operation.op in setOf("add", "remove", "replace", "merge")) { "Unknown patch operation" }
            val path = parseSettingsPath(operation.path)
            val lastKey = (path.lastOrNull() as? PathSegment.Key)?.name
            require(
                path.firstOrNull() != PathSegment.Key("chatCustomFontPath") &&
                    path.take(2) != listOf(PathSegment.Key("displaySetting"), PathSegment.Key("chatCustomFontPath"))
            ) { "自定义字体路径只能通过原生字体导入修改" }
            if (operation.op == "remove" && lastKey != null) {
                val parentPath = path.dropLast(1)
                val parent = current.at(parentPath) as? JsonObject
                val container = (parentPath.lastOrNull() as? PathSegment.Key)?.name.orEmpty()
                val arrayContainer = (parentPath.getOrNull(parentPath.lastIndex - 1) as? PathSegment.Key)?.name.orEmpty()
                require(!isSensitiveKey(lastKey) && !isSensitiveHeaderValue(parent, lastKey, container, arrayContainer)) {
                    "不支持直接 remove 敏感密钥字段，如需清空请开启敏感写权限后使用 replace 将其置为空字符串"
                }
            }
            findBlockedSensitivePath(emptyList(), listOf(operation), allowSensitiveWrites)?.let { throw sensitiveWriteError() }
            if (path.firstOrNull() == PathSegment.Key("assistants")) {
                if (path.size == 3 && path[2] == PathSegment.Key("id")) {
                    throw IllegalArgumentException("不能通过通用设置补丁删除助手或修改助手 ID；如需删除助手请改用 assistant_delete 工具以同步清理关联记忆和对话")
                }
                if (path.size == 2 && operation.op in setOf("replace", "merge")) {
                    val existingId = (current.at(path) as? JsonObject)?.get("id")
                    val proposedId = (operation.value as? JsonObject)?.get("id")
                    if (existingId != null && proposedId != null && proposedId != existingId) {
                        throw IllegalArgumentException("不能通过通用设置补丁删除助手或修改助手 ID；如需删除助手请改用 assistant_delete 工具以同步清理关联记忆和对话")
                    }
                }
            }
            val edit = current.edit(path, operation) as? JsonObject
                ?: throw IllegalArgumentException("Settings must remain a JSON object")
            val next = restoreRedactedSecrets(current, edit).jsonObject
            require(!nativeFontPathChanged(current, next)) { "自定义字体路径只能通过原生字体导入修改" }
            rejectHeaderSecretReclassification(current, next)
            if (!allowSensitiveWrites && sensitiveSettingsChanged(current, next) != null) throw sensitiveWriteError()
            val afterPath = if (path.lastOrNull() == PathSegment.Key("-")) {
                path.dropLast(1) + PathSegment.Key(((next.at(path.dropLast(1)) as JsonArray).lastIndex).toString())
            } else path
            val textTarget = if (captureTextChanges && isSettingsPatchTextPath(operation.path)) {
                current.resolveEditPath(path, allowMissingLeaf = true)
            } else null
            textEndpoints.add(textTarget?.let { target ->
                val startsAtOriginal = original.resolveEditPath(path, allowMissingLeaf = true) == target &&
                    current.at(path) == original.at(path)
                PatchTextEndpoint(target, startsAtOriginal, next.at(path))
            })
            current = next
            afterPath
        }
        val candidate = decodeSettingsStrict(current)
        requireAssistantsPreserved(settings, candidate)
        val decoded = candidate.normalized()
        validateEffectiveAgentSettings(settings, decoded)
        val final = encodeSettingsJson(decoded)
        if (!allowSensitiveWrites && sensitiveSettingsChanged(original, final) != null) throw sensitiveWriteError()
        val redactedBefore = redactJson(original)
        val redactedAfter = redactJson(final)
        val differences = operations.zip(resultPaths) { operation, afterPath ->
            val path = parseSettingsPath(operation.path)
            // Normalization can also reorder/deduplicate a list after a whole-item replacement.
            if (operation.op == "replace" && path.indices.any { index ->
                    val key = path[index] as? PathSegment.Key
                    if (key?.name?.toIntOrNull() == null) return@any false
                    val prefix = path.take(index + 1)
                    (original.at(prefix) as? JsonObject)?.get("id") != (final.at(prefix) as? JsonObject)?.get("id")
                }
            ) return@zip SettingDiffItem(operation.path, operation.op, "", "")
            SettingDiffItem(
                operation.path,
                operation.op,
                redactedBefore.at(path).summary(),
                redactedAfter.at(afterPath).summary(),
            )
        }.withoutShiftedComparisons()
        val affectsDefaults = conversationDefaults(original) != conversationDefaults(final)
        if (textEndpoints.all { it == null }) return SettingsPatchResult(decoded, differences, affectsDefaults)
        val targetCounts = textEndpoints.filterNotNull().groupingBy { it.target }.eachCount()
        val displayMetadata = buildSettingsPatchMetadata(differences) { index, diff ->
            val endpoint = textEndpoints[index] ?: return@buildSettingsPatchMetadata null
            if (!endpoint.startsAtOriginal || targetCounts[endpoint.target] != 1 ||
                diff.beforeSummary.isEmpty() && diff.afterSummary.isEmpty()
            ) return@buildSettingsPatchMetadata null
            val path = resultPaths[index]
            // The write must still address the same item, with no intervening edit to the field.
            if (current.resolveEditPath(path, allowMissingLeaf = true) != endpoint.target ||
                current.at(path) != endpoint.afterOperation ||
                final.resolveEditPath(path, allowMissingLeaf = true) != endpoint.target
            ) return@buildSettingsPatchMetadata null
            val before = original.at(path)
            if (diff.op == "replace" && before is JsonPrimitive && before.isString && before == final.at(path) &&
                !before.content.containsRedactionMarker() && redactFreeTextSecrets(before.content) == before.content
            ) return@buildSettingsPatchMetadata PatchTextChange.Unchanged
            safePatchTextChange(diff.op, redactedBefore.at(path), redactedAfter.at(path))
        }
        return SettingsPatchResult(decoded, differences, affectsDefaults, displayMetadata)
    }
}

internal fun validateEffectiveAgentSettings(before: Settings, after: Settings) {
    requireAssistantsPreserved(before, after)
    val existing = before.assistants.associateBy { it.id }
    for (assistant in after.assistants) {
        val oldPresets = existing[assistant.id]?.presetMessages.orEmpty().toMutableList()
        for (message in assistant.presetMessages) {
            if (oldPresets.remove(message)) continue
            require(
                (message.role == MessageRole.USER || message.role == MessageRole.ASSISTANT) &&
                    message.parts.all { it is UIMessagePart.Text },
            ) { "助手预设消息仅支持用户或助手角色的纯文本内容" }
        }
    }
}

internal fun removedAssistants(before: Settings, after: Settings) =
    after.assistants.mapTo(mutableSetOf()) { it.id }.let { retained ->
        before.assistants.filterNot { it.id in retained }
    }

private fun requireAssistantsPreserved(before: Settings, after: Settings) {
    require(removedAssistants(before, after).isEmpty()) {
        "不能通过通用设置补丁删除助手或修改助手 ID；如需删除助手请改用 assistant_delete 工具以同步清理关联记忆和对话"
    }
}

internal fun sensitiveWriteError() =
    IllegalArgumentException("Sensitive writes are disabled. Enable them in the app's Settings Agent controls.")

private fun conversationDefaults(settings: JsonObject): Map<JsonElement, Map<String, JsonElement>> =
    (settings["assistants"] as? JsonArray).orEmpty().mapNotNull { item ->
        val assistant = item as? JsonObject ?: return@mapNotNull null
        assistant["id"]?.let { it to assistant.filterKeys(conversationFields::contains) }
    }.toMap()

private fun JsonElement.edit(
    path: List<PathSegment>,
    operation: SettingsPatchOperation,
    listName: String? = null,
): JsonElement? {
    if (path.isEmpty()) return when (operation.op) {
        "remove" -> null
        "merge" -> JsonObject(jsonObject + requireNotNull(operation.value as? JsonObject) { "Merge requires an object" })
        else -> requireNotNull(operation.value) { "Patch value is required" }
    }
    val segment = path.first()
    val rest = path.drop(1)
    val add = operation.op == "add" && rest.isEmpty()
    return when (this) {
        is JsonObject -> {
            val key = requireNotNull(segment as? PathSegment.Key) { "Expected an object property" }.name
            val old = this[key] ?: if (add) JsonNull else throw IllegalArgumentException("Patch path does not exist")
            val updated = old.edit(rest, operation, key)
            JsonObject(toMutableMap().apply { if (updated == null) remove(key) else put(key, updated) })
        }
        is JsonArray -> {
            val index = requireNotNull(index(segment, add && segment is PathSegment.Key)) { "Invalid array index or id" }
            JsonArray(toMutableList().apply {
                if (add && segment is PathSegment.Key) {
                    val newItem = requireNotNull(operation.value) { "Patch value is required" }
                    add(index, withGeneratedId(newItem, listName))
                } else {
                    require(!add) { "Use a numeric index or '-' to insert array items" }
                    val existing = get(index)
                    val rawUpdated = existing.edit(rest, operation)
                    val updated = if (
                        rest.isEmpty() &&
                        operation.op == "replace" &&
                        existing is JsonObject &&
                        rawUpdated is JsonObject &&
                        "id" in existing &&
                        "id" !in rawUpdated
                    ) {
                        JsonObject(rawUpdated + ("id" to existing.getValue("id")))
                    } else {
                        rawUpdated
                    }
                    if (updated == null) removeAt(index) else set(index, updated)
                }
            })
        }
        else -> throw IllegalArgumentException("Patch path does not exist")
    }
}

private fun withGeneratedId(item: JsonElement, listName: String?): JsonElement =
    if (listName in uuidLists && item is JsonObject && "id" !in item) {
        JsonObject(item + ("id" to JsonPrimitive(Uuid.random().toString())))
    } else item

internal const val SETTINGS_RESULT_MAX_BYTES = 24_000

private fun JsonElement?.summary(): String = when (this) {
    null -> "(missing)"
    is JsonArray -> "Array ($size items)"
    is JsonObject -> {
        val hints = buildList {
            for (field in listOf("id", "name", "title", "comment", "displayName", "modelId", "type", "enabled")) {
                val raw = (this@summary[field] as? JsonPrimitive)?.content ?: continue
                if (raw.isBlank()) continue
                val shown = if (field == "id" && raw.length > 16) raw.take(8) + "…" else raw.take(36)
                add("$field=$shown")
                if (size >= 3) break
            }
        }
        if (hints.isEmpty()) "Object ($size fields)" else "Object ($size fields: ${hints.joinToString(", ")})"
    }
    else -> toString().take(160)
}

private fun JsonElement.truncate(depth: Int, limit: Int, maxNestedStringChars: Int? = null): JsonElement = when (this) {
    is JsonObject -> if (depth == 0) {
        JsonPrimitive(summary())
    } else {
        JsonObject(mapValues { it.value.truncate(depth - 1, limit, maxNestedStringChars) })
    }
    is JsonArray -> if (depth == 0) {
        JsonPrimitive(summary())
    } else {
        JsonArray(take(limit).map { it.truncate(depth - 1, limit, maxNestedStringChars) })
    }
    is JsonPrimitive -> if (maxNestedStringChars != null && isString && content.length > maxNestedStringChars) {
        JsonPrimitive(content.take(maxNestedStringChars) + "… (共 ${content.length} 字符，可单独读取此字段路径)")
    } else {
        this
    }
}

internal fun boundedSettingsResult(result: JsonObject): JsonObject =
    if (result.toString().encodeToByteArray().size < SETTINGS_RESULT_MAX_BYTES) result else buildJsonObject {
        listOf("snapshotId", "note", "path", "total", "offset").forEach { key ->
            result[key]?.let { put(key, it) }
        }
        put("truncated", true)
        put("message", "Result exceeds 24 KB. Request a narrower path, fewer items, or a smaller text range.")
    }

// Only use names declared in the schema. Map keys, selectors and custom JSON may be user data.
@OptIn(ExperimentalSerializationApi::class)
internal fun settingsSchemaFields(
    path: String,
    onSelector: (fieldIndex: Int, selector: PathSegment) -> Unit = { _, _ -> },
): List<String> {
    val segments = runCatching { parseSettingsPath(path) }.getOrNull() ?: return emptyList()
    var descriptors = listOf(Settings.serializer().descriptor)
    val fields = mutableListOf<String>()
    for (segment in segments) {
        if (descriptors.any { it.kind == StructureKind.MAP }) break
        val next = descriptors.flatMap { it.descend(segment) }.distinct()
        if (next.isEmpty()) break
        if (descriptors.any { it.kind == StructureKind.LIST }) {
            onSelector(fields.lastIndex, segment)
        } else if (segment is PathSegment.Key) {
            fields.add(segment.name)
        }
        descriptors = next
    }
    return fields
}

@OptIn(ExperimentalSerializationApi::class)
private fun SerialDescriptor.variants(): List<Pair<String, SerialDescriptor>> {
    if (kind != PolymorphicKind.SEALED) return emptyList()
    val choices = getElementDescriptor(1)
    return (0 until choices.elementsCount).map { choices.getElementName(it) to choices.getElementDescriptor(it) }
}

@OptIn(ExperimentalSerializationApi::class)
private fun SerialDescriptor.descend(segment: PathSegment): List<SerialDescriptor> = when (kind) {
    StructureKind.LIST -> if (segment is PathSegment.Id ||
        segment is PathSegment.Key && (indexPattern.matches(segment.name) || segment.name == "-")
    ) listOf(getElementDescriptor(0)) else emptyList()
    StructureKind.MAP -> if (segment is PathSegment.Key) listOf(getElementDescriptor(1)) else emptyList()
    PolymorphicKind.SEALED -> variants().flatMap { it.second.descend(segment) }
    StructureKind.CLASS, StructureKind.OBJECT -> {
        val index = (segment as? PathSegment.Key)?.let { getElementIndex(it.name) } ?: -1
        if (index in 0 until elementsCount) listOf(getElementDescriptor(index)) else emptyList()
    }
    else -> emptyList()
}

@OptIn(ExperimentalSerializationApi::class)
private fun SerialDescriptor.describe(): JsonObject = buildJsonObject {
    put("kind", kind.toString())
    put("serialName", serialName)
    put("nullable", isNullable)
    when (kind) {
        SerialKind.ENUM -> put("values", JsonArray((0 until elementsCount).map { JsonPrimitive(getElementName(it)) }))
        StructureKind.CLASS, StructureKind.OBJECT -> put("properties", buildJsonObject {
            for (index in 0 until elementsCount) {
                val child = getElementDescriptor(index)
                put(getElementName(index), buildJsonObject {
                    put("kind", child.kind.toString())
                    put("nullable", child.isNullable)
                    put("optional", isElementOptional(index))
                })
            }
        })
        PolymorphicKind.SEALED -> {
            put("discriminator", "type")
            put("variants", buildJsonObject { variants().forEach { (name, descriptor) -> put(name, descriptor.describe()) } })
        }
        StructureKind.LIST -> put("items", getElementDescriptor(0).describe())
        else -> Unit
    }
}
