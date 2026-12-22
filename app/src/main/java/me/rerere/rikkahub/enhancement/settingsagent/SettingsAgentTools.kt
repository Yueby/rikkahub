package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.normalized
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection.RegexInjection
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.data.skills.SkillPaths
import me.rerere.rikkahub.data.skills.SkillValidator
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.enhancement.extensions.readBounded
import me.rerere.rikkahub.enhancement.extensions.writeAtomically
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import kotlin.uuid.Uuid

object SettingsAgentToolNames {
    const val SETTINGS_OVERVIEW = "settings_overview"
    const val SETTINGS_SCHEMA = "settings_schema"
    const val SETTINGS_GET = "settings_get"
    const val SETTINGS_PATCH = "settings_patch"
    const val SETTINGS_ROLLBACK = "settings_rollback"
    const val ASSISTANT_DELETE = "assistant_delete"
    const val LOREBOOK_SEARCH = "lorebook_search"
    const val LOREBOOK_UPSERT_ENTRY = "lorebook_upsert_entry"
    const val LOREBOOK_TOGGLE_ENTRY = "lorebook_toggle_entry"
    const val EXTENSION_GET = "extension_get"
    const val EXTENSION_UPSERT = "extension_upsert"
    const val EXTENSION_DELETE = "extension_delete"
    const val SKILL_GET = "skill_get"
    const val SKILL_WRITE = "skill_write"
    const val SKILL_DELETE = "skill_delete"

    val ALL = setOf(
        SETTINGS_OVERVIEW, SETTINGS_SCHEMA, SETTINGS_GET, SETTINGS_PATCH, SETTINGS_ROLLBACK,
        ASSISTANT_DELETE,
        LOREBOOK_SEARCH, LOREBOOK_UPSERT_ENTRY, LOREBOOK_TOGGLE_ENTRY,
        EXTENSION_GET, EXTENSION_UPSERT, EXTENSION_DELETE, SKILL_GET, SKILL_WRITE, SKILL_DELETE,
    )
}

data class AssistantCleanupResult(
    val deletedConversations: Int = 0,
    val deletedMemories: Int = 0,
)

fun interface AssistantDeletionCleaner {
    suspend fun cleanup(deleted: Assistant, remaining: List<Assistant>): AssistantCleanupResult
}

object SettingsAgentTools {
    fun createTools(
        settingsStore: SettingsStore,
        extensions: ExtensionRepository,
        skills: SkillManager,
        policy: SettingsAgentPolicyStore,
        snapshots: SettingsSnapshotStore,
        currentAssistantId: Uuid? = null,
        assistantCleaner: AssistantDeletionCleaner = AssistantDeletionCleaner { _, _ -> AssistantCleanupResult() },
        mutationLock: Mutex = Mutex(),
        includeAssistantDelete: Boolean = true,
    ): List<Tool> {
        val baseTools = listOf(
            tool(SettingsAgentToolNames.SETTINGS_OVERVIEW, "List settings sections, extensions, skills and recent snapshots.") {
                SettingsPathEngine.buildOverview(
                    settingsStore.awaitLoaded(), extensions.listInstalled(), skills.listSkills(), snapshots.listSnapshots(),
                )
            },
            tool(
                SettingsAgentToolNames.SETTINGS_SCHEMA, "Describe the settings schema at a JSON Pointer. Use an empty path for the root.",
                properties = mapOf("path" to string),
            ) { SettingsPathEngine.describeSchema(it.text("path") ?: "") },
            tool(
                SettingsAgentToolNames.SETTINGS_GET, "Read redacted settings by JSON Pointer or [id=…] selector. Paginate arrays and long strings with offset and limit (clamped to 1..8000 for strings, 1..250 for arrays); responses include hasMore and nextOffset.",
                properties = mapOf("path" to string, "maxDepth" to integer, "offset" to integer, "limit" to integer),
                required = listOf("path"),
            ) {
                SettingsPathEngine.readPath(
                    settingsStore.awaitLoaded(), it.requireText("path"),
                    it.number("maxDepth", 4), it.number("offset", 0), it.optionalNumber("limit"),
                )
            },
            tool(
                SettingsAgentToolNames.SETTINGS_PATCH, "Apply replace, add, remove or merge operations atomically. Use /- to append to an array. To delete an assistant along with its conversations and memories, use assistant_delete instead. Provide a concise Chinese reason describing what changed so it appears clearly in the snapshot history UI.",
                mutationLock,
                mapOf(
                    "operations" to operationArray,
                    "reason" to buildJsonObject {
                        put("type", "string")
                        put("description", "Concise Chinese summary of this change shown in snapshot history, e.g. '为小说助手开启 universal-novel-hud 扩展' or '更新世界书角色条目'")
                    },
                ),
                listOf("operations"),
            ) { input ->
                val operations = input.getValue("operations").jsonArray.map { element ->
                    val op = element.jsonObject
                    SettingsPatchOperation(op.requireText("op"), op.requireText("path"), op["value"])
                }
                val summary = input.text("reason")
                    ?.redactedLorebookText()
                    ?.replace(Regex("\\s+"), " ")
                    ?.trim()
                    ?.take(120)
                    ?.takeIf { it.isNotEmpty() }
                    ?: buildFallbackPatchSummary(operations)
                val (snapshot, result) = snapshots.updateWithSnapshot(
                    settingsStore, "pre_patch", summary,
                    allowRetryOnConflict = !hasNumericArrayIndex(operations),
                ) { before ->
                    val patch = SettingsPathEngine.applyPatch(before, operations, policy.isAllowSensitiveWrites())
                    SnapshotUpdate(patch.settings, operations.map { it.path }, patch)
                }
                buildJsonObject {
                    put("snapshotId", snapshot.id)
                    put("summary", snapshot.summary)
                    put("diff", JsonInstant.encodeToJsonElement(result.diff))
                    if (result.affectsConversationDefaults) {
                        put("note", "Existing persisted conversations keep their saved configuration. New conversations inherit the changed defaults.")
                    }
                }
            },
            tool(
                SettingsAgentToolNames.SETTINGS_ROLLBACK, "Restore the entire settings snapshot and save the current settings first.",
                mutationLock, mapOf("snapshotId" to string), listOf("snapshotId"),
            ) {
                val restored = snapshots.restore(it.requireText("snapshotId"), settingsStore, isAgentRollback = true) {
                    policy.isAllowSensitiveWrites()
                }.getOrThrow()
                buildJsonObject { put("snapshotId", restored.id) }
            },
            tool(
                SettingsAgentToolNames.EXTENSION_GET, "List QuickJS extensions or read one extension's manifest, source and KV key names. Set limit=0 to inspect metadata/enabled state without source; otherwise offset (>=0) and limit (clamped to 1..8000) paginate source with hasMore/nextOffset.",
                properties = mapOf("id" to string, "offset" to integer, "limit" to integer),
            ) { input ->
                val id = input.text("id")
                val installed = extensions.listInstalled()
                if (id == null) {
                    listPage("extensions", installed.map(::extensionSummary), input)
                } else {
                    val extension = requireNotNull(installed.find { it.manifest.id == id }) { "Extension does not exist" }
                    val keys = extensions.storage.listEntries(id).keys
                        .filterNot(::isCredentialName)
                    buildJsonObject {
                        put("manifest", redactJson(JsonInstant.encodeToJsonElement(extension.manifest)))
                        put("enabled", extension.enabled)
                        put("installedAt", extension.installedAt)
                        put("source", textPage(extension.scriptSource, input))
                        put("kvKeys", JsonArray(keys.take(50).map { JsonPrimitive(it.take(120)) }))
                    }
                }
            },
            tool(
                SettingsAgentToolNames.EXTENSION_UPSERT, "Create or update a QuickJS extension. Supply a manifest or top-level metadata. When replacing code on an extension with existing capabilities or permissions, explicitly supply both capabilities and permissions. Network permissions require sensitive writes to be enabled.",
                mutationLock, manifestProperties + mapOf("manifest" to obj, "source" to string, "enabled" to bool),
                listOf("source"),
            ) { input ->
                val provided = extensionManifestArguments(input)
                val id = input.text("id") ?: provided.requireText("id")
                require(provided.text("id")?.let { it == id } != false) { "Extension IDs disagree" }
                val source = input.requireText("source")
                val installed = upsertAgentExtension(extensions, policy, id, provided, source, input.flag("enabled"))
                extensionSummary(installed)
            },
            tool(
                SettingsAgentToolNames.EXTENSION_DELETE, "Delete a QuickJS extension and its KV storage.",
                mutationLock, mapOf("id" to string), listOf("id"),
            ) { input ->
                val id = input.requireText("id")
                require(extensions.listInstalled().any { it.manifest.id == id }) { "Extension does not exist" }
                extensions.delete(id)
                success()
            },
            tool(
                SettingsAgentToolNames.SKILL_GET, "List skills or read SKILL.md or a relative file. Set limit=0 for metadata only; otherwise offset (>=0) and limit (clamped to 1..8000) paginate text with hasMore/nextOffset.",
                properties = skillProperties + mapOf("offset" to integer, "limit" to integer),
            ) { input ->
                val name = input.text("name")
                if (name == null) {
                    listPage("skills", skills.listSkills().map(::skillSummary), input)
                } else {
                    validateSkillName(name)
                    val skill = requireNotNull(skills.findSkill(name)) { "Skill does not exist" }
                    val path = input.text("relativePath") ?: "SKILL.md"
                    val root = if (skill.builtin) skills.getBuiltinSkillsDir() else skills.getSkillsDir()
                    val directory = requireNotNull(SkillPaths.resolveSkillDir(root, skill.skillDir.name))
                    val file = resolveAgentSkillFile(directory, path)
                    require(file.isFile) { "Skill file does not exist" }
                    val content = file.inputStream().use { it.readBounded(MAX_SKILL_BYTES) }.decodeToString(throwOnInvalidSequence = true)
                    buildJsonObject {
                        put("skill", skillSummary(skill))
                        put("relativePath", path)
                        put("content", textPage(content, input))
                    }
                }
            },
            tool(
                SettingsAgentToolNames.SKILL_WRITE, "Create or update a user skill or relative file. Write a valid SKILL.md before adding supporting files.",
                mutationLock, skillProperties + ("content" to string), listOf("name", "content"),
            ) { input ->
                val name = validateSkillName(input.requireText("name"))
                val path = input.text("relativePath") ?: "SKILL.md"
                val content = input.requireText("content").encodeToByteArray()
                require(content.size <= MAX_SKILL_BYTES) { "Skill file is too large" }
                val existing = skills.findSkill(name)
                val userRoot = skills.getSkillsDir()
                val nominalDir = requireNotNull(SkillPaths.resolveSkillDir(userRoot, name)) { "Invalid skill directory" }
                val directory = existing?.takeUnless { it.builtin }?.let {
                    requireNotNull(SkillPaths.resolveSkillDir(userRoot, it.skillDir.name)) { "Invalid user skill directory" }
                } ?: nominalDir
                checkSkillDirectoryCollision(directory, name)
                val file = resolveAgentSkillFile(directory, path)
                if (file.name == "SKILL.md" && file.parentFile == directory) {
                    require(SkillValidator.validate(content.decodeToString()).getOrNull() == name) {
                        "Invalid SKILL.md or frontmatter name does not match"
                    }
                } else {
                    require(existing != null && !existing.builtin) { "Create a user SKILL.md before editing supporting files" }
                }
                val overridesBuiltin = existing?.builtin == true || skills.getBuiltinSkillsDir().listFiles().orEmpty().any {
                    resolveAgentSkillFile(it, "SKILL.md").takeIf(File::isFile)?.let { file ->
                        SkillValidator.validate(file.readText()).getOrNull() == name
                    } == true
                }
                file.writeAtomically(content)
                buildJsonObject {
                    put("name", name)
                    put("relativePath", path)
                    put("overridesBuiltin", overridesBuiltin)
                    if (overridesBuiltin) put("note", "The user skill overrides the builtin skill with the same name.")
                }
            },
            tool(
                SettingsAgentToolNames.SKILL_DELETE, "Delete a user skill or one supporting file. Omit relativePath to delete the whole skill.",
                mutationLock, skillProperties, listOf("name"),
            ) { input ->
                val name = validateSkillName(input.requireText("name"))
                val skill = requireNotNull(skills.findSkill(name)) { "Skill does not exist" }
                requireUserSkill(skill)
                val path = input.text("relativePath")
                if (path == null) {
                    check(skills.deleteSkill(skill)) { "Could not delete skill" }
                } else {
                    val dir = requireNotNull(SkillPaths.resolveSkillDir(skills.getSkillsDir(), skill.skillDir.name))
                    val file = resolveAgentSkillFile(dir, path)
                    require(file != dir.resolve("SKILL.md")) { "Omit relativePath to delete a skill's SKILL.md" }
                    require(file.isFile && file.delete()) { "Could not delete skill file" }
                }
                success()
            },
        ) + createLorebookAgentTools(settingsStore, policy, snapshots, mutationLock)
        return if (includeAssistantDelete) {
            baseTools + createAssistantDeleteTool(
                settingsStore = settingsStore,
                snapshots = snapshots,
                currentAssistantId = currentAssistantId,
                assistantCleaner = assistantCleaner,
                mutationLock = mutationLock,
            )
        } else {
            baseTools
        }
    }
}

internal fun createAssistantDeleteTool(
    settingsStore: SettingsStore,
    snapshots: SettingsSnapshotStore,
    currentAssistantId: Uuid? = null,
    assistantCleaner: AssistantDeletionCleaner = AssistantDeletionCleaner { _, _ -> AssistantCleanupResult() },
    mutationLock: Mutex = Mutex(),
): Tool = tool(
    SettingsAgentToolNames.ASSISTANT_DELETE,
    "Delete an assistant by UUID or unique full name and clean up its conversations, memory files, and custom avatar/background. " +
        "Cannot delete the assistant currently hosting this chat or the last remaining assistant. " +
        "Saves a settings snapshot before deletion; conversations and memories cannot be restored by snapshot rollback. " +
        "Optionally provide a concise Chinese reason.",
    mutationLock,
    mapOf(
        "assistant_id" to string,
        "reason" to string,
    ),
    listOf("assistant_id"),
) { input ->
    val selector = input.requireText("assistant_id")
    val initialSettings = settingsStore.awaitLoaded()
    val resolved = initialSettings.assistants.resolveAgentAssistant(selector)
    require(currentAssistantId == null || resolved.id != currentAssistantId) {
        "Cannot delete the assistant currently hosting this chat. Switch to another assistant first."
    }
    require(initialSettings.assistants.size > 1) {
        "Cannot delete the last remaining assistant."
    }
    val redactedName = resolved.name.redactedLorebookText().ifBlank { resolved.id.toString().take(8) }
    val summary = input.lorebookSummary("删除助手「$redactedName」")
    val (snapshot, deletedPair) = snapshots.updateWithSnapshot(
        settingsStore,
        "assistant_delete",
        summary,
    ) { before ->
        val target = before.assistants.resolveAgentAssistant(resolved.id.toString())
        require(currentAssistantId == null || target.id != currentAssistantId) {
            "Cannot delete the assistant currently hosting this chat. Switch to another assistant first."
        }
        require(before.assistants.size > 1) {
            "Cannot delete the last remaining assistant."
        }
        val updated = before.copy(
            assistants = before.assistants.filterNot { it.id == target.id },
        ).normalized()
        SnapshotUpdate(
            settings = updated,
            paths = listOf("/assistants[id=${target.id}]"),
            result = target to updated.assistants,
        )
    }
    val (deleted, remaining) = deletedPair
    val cleanup = withContext(NonCancellable) {
        assistantCleaner.cleanup(deleted, remaining)
    }
    buildJsonObject {
        put("snapshotId", snapshot.id)
        put("summary", snapshot.summary)
        put("assistantId", deleted.id.toString())
        put("assistantName", deleted.name.redactedLorebookText())
        put("deletedConversations", cleanup.deletedConversations)
        put("deletedMemories", cleanup.deletedMemories)
        put(
            "note",
            "Assistant configuration was backed up in the snapshot. Deleted conversations and memories cannot be restored by snapshot rollback.",
        )
    }
}

internal fun List<Assistant>.resolveAgentAssistant(selector: String): Assistant =
    resolveLorebookTarget(selector, "assistant", Assistant::id, Assistant::name)

internal fun createLorebookAgentTools(
    settingsStore: SettingsStore,
    policy: SettingsAgentPolicyStore,
    snapshots: SettingsSnapshotStore,
    mutationLock: Mutex = Mutex(),
): List<Tool> = listOf(
    tool(
        SettingsAgentToolNames.LOREBOOK_SEARCH,
        "Search lorebooks by UUID or partial name and entries by name, keyword, or content. Matching is case-insensitive. " +
            "enabled_only requires both the lorebook and entry to be enabled. " +
            "Entries default to 20 (limit: 1..50). Set include_content for previews up to max_content_chars (default 800).",
        properties = mapOf(
            "lorebook_id" to string, "query" to string, "enabled_only" to bool, "include_content" to bool,
            "max_content_chars" to integer, "limit" to integer,
        ),
    ) { searchLorebooks(settingsStore.awaitLoaded().lorebooks, it) },
    tool(
        SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY,
        "Append a lorebook entry or update only the supplied fields of an existing entry. " +
            "Use the lorebook UUID or unique full name, and the entry UUID for an update. " +
            "Entries need keywords unless constant_active is true. Optionally give a concise Chinese reason.",
        mutationLock,
        mapOf(
            "lorebook_id" to string, "entry_id" to string, "name" to string, "content" to string,
            "keywords" to stringArray, "enabled" to bool, "constant_active" to bool,
            "position" to buildJsonObject {
                put("type", "string")
                put("enum", JsonArray(InjectionPosition.entries.map { JsonPrimitive(it.name) }))
            },
            "depth" to integer, "priority" to integer, "scan_depth" to integer,
            "use_regex" to bool, "case_sensitive" to bool, "reason" to string,
        ),
        listOf("lorebook_id"),
    ) { input ->
        val book = settingsStore.awaitLoaded().lorebooks.resolveAgentLorebook(input.requireText("lorebook_id"))
        val entryId = input.text("entry_id")?.let {
            requireNotNull(Uuid.parseOrNull(it)) { "entry_id must be a UUID" }
        }
        val entry = entryId?.let { book.entries.requireAgentEntry(it) } ?: RegexInjection()
        val action = if (entryId == null) "created" else "updated"
        val verb = if (entryId == null) "新增" else "更新"
        val entryName = (input.text("name") ?: entry.name).redactedLorebookText().ifBlank { "未命名" }
        val summary = input.lorebookSummary("${verb}世界书「${book.name.redactedLorebookText()}」的条目「$entryName」")
        val (snapshot, result) = snapshots.updateWithSnapshot(settingsStore, "lorebook_upsert", summary) { before ->
            val current = before.lorebooks.resolveAgentLorebook(book.id.toString())
            val original = entryId?.let { current.entries.requireAgentEntry(it) } ?: entry
            val updated = original.updateFromAgent(input)
            if (entryId == null || "keywords" in input || "constant_active" in input || "use_regex" in input) {
                updated.requireAgentKeywords()
            }
            if (!policy.isAllowSensitiveWrites()) {
                val oldJson = buildJsonObject { put("entry", JsonInstant.encodeToJsonElement(original)) }
                val newJson = buildJsonObject { put("entry", JsonInstant.encodeToJsonElement(updated)) }
                require(sensitiveSettingsChanged(oldJson, newJson) == null) { "Sensitive settings writes are disabled" }
            }
            val entries = if (entryId == null) current.entries + updated else current.entries.map {
                if (it.id == entryId) updated else it
            }
            val changed = lorebookEntryFields.filter { (field, value) ->
                field in input && (entryId == null || value(original) != value(updated))
            }.keys
            val path = "/lorebooks[id=${current.id}]/entries" + (entryId?.let { "[id=$it]" } ?: "/-")
            SnapshotUpdate(before.withAgentLorebook(current.copy(entries = entries)), listOf(path), buildJsonObject {
                put("action", action)
                put("lorebookId", current.id.toString())
                put("lorebookName", current.name)
                put("entryId", updated.id.toString())
                put("entryName", updated.name)
                put("changedFields", JsonArray(changed.map(::JsonPrimitive)))
            })
        }
        lorebookWriteResult(snapshot, result)
    },
    tool(
        SettingsAgentToolNames.LOREBOOK_TOGGLE_ENTRY,
        "Set enabled and/or constant_active on multiple entries in one lorebook. " +
            "Use a lorebook UUID or unique full name and entry UUIDs or unique full names. Optionally give a concise Chinese reason.",
        mutationLock,
        mapOf(
            "lorebook_id" to string, "entry_ids" to stringArray, "enabled" to bool,
            "constant_active" to bool, "reason" to string,
        ),
        listOf("lorebook_id", "entry_ids"),
    ) { input ->
        val enabled = input.flag("enabled")
        val constantActive = input.flag("constant_active")
        require(enabled != null || constantActive != null) { "Provide enabled or constant_active" }
        val selectors = input.stringList("entry_ids").orEmpty()
        require(selectors.isNotEmpty()) { "Provide at least one entry in entry_ids" }
        val book = settingsStore.awaitLoaded().lorebooks.resolveAgentLorebook(input.requireText("lorebook_id"))
        val ids = selectors.map { book.entries.resolveAgentEntry(it).id }.toSet()
        val changes = listOfNotNull(
            enabled?.let { if (it) "启用" else "停用" },
            constantActive?.let { if (it) "设为常驻" else "取消常驻" },
        ).joinToString("、")
        val summary = input.lorebookSummary("${changes}世界书「${book.name.redactedLorebookText()}」的 ${ids.size} 个条目")
        val (snapshot, result) = snapshots.updateWithSnapshot(settingsStore, "lorebook_toggle", summary) { before ->
            val current = before.lorebooks.resolveAgentLorebook(book.id.toString())
            val updated = ids.associateWith { id ->
                val original = current.entries.requireAgentEntry(id)
                val entry = original.copy(
                    enabled = enabled ?: original.enabled,
                    constantActive = constantActive ?: original.constantActive,
                )
                if (constantActive == false && original.constantActive) entry.requireAgentKeywords()
                entry
            }
            val entries = current.entries.map { updated[it.id] ?: it }
            val paths = ids.map { "/lorebooks[id=${current.id}]/entries[id=$it]" }
            SnapshotUpdate(before.withAgentLorebook(current.copy(entries = entries)), paths, buildJsonObject {
                put("lorebookId", current.id.toString())
                put("lorebookName", current.name)
                put("updatedCount", updated.size)
                putJsonArray("updatedEntries") {
                    updated.values.forEach { entry ->
                        add(buildJsonObject {
                            put("entryId", entry.id.toString())
                            put("entryName", entry.name)
                            put("enabled", entry.enabled)
                            put("constantActive", entry.constantActive)
                        })
                    }
                }
            })
        }
        lorebookWriteResult(snapshot, result)
    },
)

private fun searchLorebooks(lorebooks: List<Lorebook>, input: JsonObject): JsonObject {
    val selector = input.text("lorebook_id")?.trim().orEmpty()
    val id = Uuid.parseOrNull(selector)
    val query = input.text("query")?.trim().orEmpty()
    val enabledOnly = input.flag("enabled_only") == true
    val includeContent = input.flag("include_content") == true
    val maxContentChars = input.number("max_content_chars", 800).coerceIn(1, 8000)
    val limit = input.number("limit", 20).coerceIn(1, 50)
    val books = lorebooks.filter { book ->
        (!enabledOnly || book.enabled) && (id?.let { book.id == it } ?: book.name.redactedLorebookText().contains(selector, true))
    }
    val bookMetadata = books.map { book ->
        buildJsonObject {
            put("lorebookId", book.id.toString())
            put("lorebookName", book.name.redactedLorebookText())
            put("lorebookEnabled", book.enabled)
        }
    }
    val matches = books.asSequence().flatMap { book ->
        book.entries.asSequence()
            .filter { !enabledOnly || it.enabled }
            .filter { entry ->
                query.isEmpty() || entry.name.redactedLorebookText().contains(query, true) ||
                    entry.keywords.any { it.redactedLorebookText().contains(query, true) } ||
                    entry.content.redactedLorebookText().contains(query, true)
            }
            .map { book to it }
    }.take(limit + 1).toList()
    val entries = matches.take(limit).map { (book, entry) ->
        buildJsonObject {
            put("lorebookId", book.id.toString())
            put("lorebookName", book.name.redactedLorebookText())
            put("lorebookEnabled", book.enabled)
            put("entryId", entry.id.toString())
            put("name", entry.name.redactedLorebookText())
            put("enabled", entry.enabled)
            put("constantActive", entry.constantActive)
            put("position", entry.position.name)
            put("depth", entry.injectDepth)
            put("priority", entry.priority)
            put("keywords", JsonArray(entry.keywords.map { JsonPrimitive(it.redactedLorebookText()) }))
            put("contentChars", entry.content.length)
            if (includeContent) put("contentPreview", entry.content.redactedLorebookText().take(maxContentChars))
        }
    }
    var bookCount = bookMetadata.size
    var entryCount = entries.size
    while (true) {
        val result = buildJsonObject {
            put("lorebooks", JsonArray(bookMetadata.take(bookCount)))
            put("entries", JsonArray(entries.take(entryCount)))
            put("hasMoreLorebooks", bookCount < bookMetadata.size)
            put("hasMore", entryCount < matches.size)
        }
        if (boundedSettingsResult(result) == result) return result
        if (entryCount > 0) entryCount-- else bookCount /= 2
    }
}

internal fun List<Lorebook>.resolveAgentLorebook(selector: String): Lorebook =
    resolveLorebookTarget(selector, "lorebook", Lorebook::id, Lorebook::name)

internal fun List<RegexInjection>.resolveAgentEntry(selector: String): RegexInjection =
    resolveLorebookTarget(selector, "entry", RegexInjection::id, RegexInjection::name)

private fun <T> List<T>.resolveLorebookTarget(
    selector: String,
    target: String,
    idOf: (T) -> Uuid,
    nameOf: (T) -> String,
): T {
    val key = selector.trim()
    require(key.isNotEmpty()) { "Provide a $target UUID or name" }
    val id = Uuid.parseOrNull(key)
    val matches = filter { item -> id?.let { idOf(item) == it } ?: nameOf(item).equals(key, true) }
    require(matches.size <= 1) { "Ambiguous $target. Use a unique UUID." }
    return requireNotNull(matches.singleOrNull()) { "$target does not exist" }
}

private fun List<RegexInjection>.requireAgentEntry(id: Uuid): RegexInjection = resolveAgentEntry(id.toString())

private fun Settings.withAgentLorebook(book: Lorebook) =
    copy(lorebooks = lorebooks.map { if (it.id == book.id) book else it })

private fun RegexInjection.updateFromAgent(input: JsonObject): RegexInjection {
    val position = input.text("position")?.let { name ->
        requireNotNull(InjectionPosition.entries.find { it.name == name }) { "Invalid position: $name" }
    }
    val keywords = input.stringList("keywords")
    require(keywords.orEmpty().none { it.isBlank() }) { "Keywords must not be blank" }
    val depth = input.optionalNumber("depth")
    val scanDepth = input.optionalNumber("scan_depth")
    require(depth == null || depth >= 0) { "depth must be non-negative" }
    require(scanDepth == null || scanDepth >= 0) { "scan_depth must be non-negative" }
    return copy(
        name = input.text("name") ?: name,
        content = input.text("content") ?: content,
        keywords = keywords ?: this.keywords,
        enabled = input.flag("enabled") ?: enabled,
        constantActive = input.flag("constant_active") ?: constantActive,
        position = position ?: this.position,
        injectDepth = depth ?: injectDepth,
        priority = input.optionalNumber("priority") ?: priority,
        scanDepth = scanDepth ?: this.scanDepth,
        useRegex = input.flag("use_regex") ?: useRegex,
        caseSensitive = input.flag("case_sensitive") ?: caseSensitive,
    )
}

private fun RegexInjection.requireAgentKeywords() {
    if (constantActive) return
    require(keywords.any { it.isNotBlank() }) { "Provide keywords or set constant_active to true" }
    if (useRegex) {
        keywords.forEachIndexed { index, keyword ->
            require(runCatching { Regex(keyword) }.isSuccess) { "Invalid regular expression in keywords[$index]" }
        }
    }
}

private val lorebookEntryFields: Map<String, (RegexInjection) -> Any> = mapOf(
    "name" to RegexInjection::name,
    "content" to RegexInjection::content,
    "keywords" to RegexInjection::keywords,
    "enabled" to RegexInjection::enabled,
    "constant_active" to RegexInjection::constantActive,
    "position" to RegexInjection::position,
    "depth" to RegexInjection::injectDepth,
    "priority" to RegexInjection::priority,
    "scan_depth" to RegexInjection::scanDepth,
    "use_regex" to RegexInjection::useRegex,
    "case_sensitive" to RegexInjection::caseSensitive,
)

private fun JsonObject.lorebookSummary(fallback: String): String =
    (text("reason")?.takeIf { it.isNotBlank() }?.redactedLorebookText() ?: fallback)
        .replace(Regex("\\s+"), " ")
        .trim()
        .take(120)

private fun lorebookWriteResult(snapshot: SettingsSnapshotMeta, result: JsonObject): JsonObject =
    buildJsonObject {
        put("snapshotId", snapshot.id)
        put("summary", snapshot.summary)
        result.forEach { (key, value) -> put(key, redactJson(value)) }
    }

internal fun String.redactedLorebookText(): String = redactFreeTextSecrets(this)

internal suspend fun upsertAgentExtension(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    id: String,
    provided: JsonObject,
    source: String,
    enabled: Boolean?,
): InstalledExtension = extensions.upsertExtension(id, enabled) { existing ->
    val replacingSource = existing != null && existing.scriptSource != source
    require(!missingExtensionPermissionDeclaration(existing, provided, source)) {
        "替换扩展代码时必须显式声明 capabilities 和 permissions，避免隐式继承未审查权限"
    }
    val manifest = effectiveExtensionManifest(id, provided, existing, replacingSource)
    val allowed = policy.isAllowSensitiveWrites()
    checkExtensionPermissions(manifest, allowed)
    if (existing != null && replacingSource) {
        checkExtensionPermissions(existing.manifest, allowed)
    }
    manifest to source
}

internal fun extensionManifestArguments(input: JsonObject): JsonObject {
    val manifest = input["manifest"]?.jsonObject
        ?: return JsonObject(input.filterKeys { it in manifestProperties })
    return JsonObject(input.filterKeys { it == "capabilities" || it == "permissions" } + manifest)
}

internal fun missingExtensionPermissionDeclaration(existing: InstalledExtension?, provided: JsonObject, source: String?): Boolean {
    if (existing == null || source == null || source == existing.scriptSource) return false
    val manifest = existing.manifest
    return (manifest.capabilities.isNotEmpty() || manifest.permissions.kv || manifest.permissions.allowedDomains.isNotEmpty()) &&
        ("capabilities" !in provided || "permissions" !in provided)
}

internal fun effectiveExtensionManifest(
    id: String,
    provided: JsonObject,
    existing: InstalledExtension?,
    replacingSource: Boolean = false,
): ExtensionManifest {
    val defaults = existing?.let { JsonInstant.encodeToJsonElement(it.manifest).jsonObject }.orEmpty()
    val fields = (defaults + provided + ("id" to JsonPrimitive(id))).toMutableMap()
    val permissions = provided["permissions"] as? JsonObject
    if (permissions != null && !replacingSource) {
        fields["permissions"] = JsonObject((defaults["permissions"] as? JsonObject).orEmpty() + permissions)
    }
    val payload = JsonObject(fields)
    return try {
        Json.decodeFromJsonElement<ExtensionManifest>(payload)
    } catch (_: IllegalArgumentException) {
        throw IllegalArgumentException("Invalid extension manifest")
    }
}

internal fun checkSkillDirectoryCollision(directory: File, name: String) {
    val skillFile = resolveAgentSkillFile(directory, "SKILL.md")
    if (!skillFile.isFile) return
    val content = skillFile.inputStream().use { it.readBounded(MAX_SKILL_BYTES) }.decodeToString()
    val existingName = SkillFrontmatterParser.parse(content)["name"]
    require(existingName == null || existingName == name) { "Skill directory collision: SKILL.md belongs to another skill" }
}

internal fun checkExtensionPermissions(manifest: ExtensionManifest, allowSensitiveWrites: Boolean) {
    if (!allowSensitiveWrites && manifest.permissions.allowedDomains.isNotEmpty()) throw sensitiveWriteError()
}

internal fun requireUserSkill(skill: SkillMetadata) {
    require(!skill.builtin) { "Builtin skills are read-only" }
}

internal fun resolveAgentSkillFile(dir: File, path: String): File {
    require(path.split('/').none { it.isEmpty() || it == "." || it == ".." } &&
        path.none { it == '\\' || it == ':' || it.isISOControl() } && path.length <= 1024
    ) { "Invalid relative skill file path" }
    val target = requireNotNull(SkillPaths.resolveSkillFile(dir, path)) { "Invalid relative skill file path" }
    require(target != dir.canonicalFile) { "Expected a skill file" }
    return target
}

private fun validateSkillName(name: String): String {
    require(name.isNotBlank() && name.trim() == name && !name.startsWith('.') &&
        name.length <= SkillValidator.MAX_NAME_LENGTH && name.none { it in "/\\:" || it.isISOControl() }
    ) { "Invalid skill name" }
    return name
}

internal fun extensionSummary(extension: InstalledExtension) = buildJsonObject {
    put("id", extension.manifest.id)
    put("name", extension.manifest.name.take(120))
    put("version", extension.manifest.version.take(40))
    put("enabled", extension.enabled)
}

internal fun skillSummary(skill: SkillMetadata) = buildJsonObject {
    put("name", skill.name.take(120))
    put("description", skill.description.take(180))
    put("builtin", skill.builtin)
}

private fun success() = buildJsonObject { put("success", true) }

private fun tool(
    name: String,
    description: String,
    mutationLock: Mutex? = null,
    properties: Map<String, JsonElement> = emptyMap(),
    required: List<String> = emptyList(),
    execute: suspend (JsonObject) -> JsonObject,
) = Tool(
    name = name,
    description = description,
    parameters = { InputSchema.Obj(JsonObject(properties), required) },
    needsApproval = { settingsAgentToolNeedsApproval(name) },
    execute = { input ->
        withContext(Dispatchers.IO) {
            val result = try {
                val args = input as? JsonObject ?: throw IllegalArgumentException("Expected a JSON object")
                if (mutationLock == null) execute(args) else mutationLock.withLock { execute(args) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                buildJsonObject {
                    // Raw serialization errors can contain user data.
                    val message = if (e is kotlinx.serialization.SerializationException) "Invalid tool input" else e.message
                    put("error", message?.take(300) ?: "Invalid tool input")
                }
            } catch (_: Exception) {
                buildJsonObject { put("error", "Could not complete the operation") }
            }
            listOf(UIMessagePart.Text(boundedSettingsResult(result).toString()))
        }
    },
)

private fun JsonObject.text(key: String): String? = get(key)?.let {
    require(it is JsonPrimitive && it.isString) { "Expected a string for $key" }
    it.content
}

private fun JsonObject.requireText(key: String): String = requireNotNull(text(key)) { "Missing $key" }
private fun JsonObject.number(key: String, default: Int): Int = optionalNumber(key) ?: default
private fun JsonObject.optionalNumber(key: String): Int? = get(key)?.let {
    requireNotNull((it as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull) { "Expected an integer for $key" }
}
private fun JsonObject.flag(key: String): Boolean? = get(key)?.let {
    requireNotNull((it as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) { "Expected a boolean for $key" }
}

private fun JsonObject.stringList(key: String): List<String>? = get(key)?.let {
    require(it is JsonArray) { "Expected a string array for $key" }
    it.map { element ->
        require(element is JsonPrimitive && element.isString) { "Expected a string array for $key" }
        element.content
    }
}

private fun textPage(text: String, input: JsonObject): JsonObject {
    val offset = input.number("offset", 0)
    val rawLimit = input.number("limit", 4000)
    require(offset >= 0 && rawLimit >= 0) { "Invalid text range: offset and limit must be >= 0" }
    if (rawLimit == 0) {
        return buildJsonObject {
            put("length", text.length)
            put("offset", offset.coerceAtMost(text.length))
            put("text", "")
            put("hasMore", offset < text.length)
            put("nextOffset", offset.coerceAtMost(text.length))
        }
    }
    val limit = rawLimit.coerceIn(1, 8000)
    val safeOffset = offset.coerceAtMost(text.length)
    val chunk = text.drop(safeOffset).take(limit)
    val nextOffset = safeOffset + chunk.length
    return buildJsonObject {
        put("length", text.length)
        put("offset", safeOffset)
        put("text", chunk)
        put("hasMore", nextOffset < text.length)
        put("nextOffset", nextOffset)
    }
}

private fun listPage(key: String, items: List<JsonObject>, input: JsonObject): JsonObject {
    val offset = input.number("offset", 0)
    val rawLimit = input.number("limit", 20)
    require(offset >= 0 && rawLimit >= 1) { "Invalid list range" }
    val limit = rawLimit.coerceIn(1, 40)
    val safeOffset = offset.coerceAtMost(items.size)
    val slice = items.drop(safeOffset).take(limit)
    val nextOffset = safeOffset + slice.size
    return buildJsonObject {
        put(key, JsonArray(slice))
        put("total", items.size)
        put("offset", safeOffset)
        put("hasMore", nextOffset < items.size)
        put("nextOffset", nextOffset)
    }
}

internal fun buildFallbackPatchSummary(operations: List<SettingsPatchOperation>): String {
    val sections = operations.mapNotNull { formatSnapshotSectionName(it.path) }.distinct()
    return when {
        sections.isEmpty() -> "修改 ${operations.size} 项设置"
        sections.size == 1 -> "修改${sections.single()}（${operations.size} 项）"
        else -> "修改${sections.take(2).joinToString("、")}${if (sections.size > 2) "等" else ""}（${operations.size} 项）"
    }
}

private fun type(name: String) = buildJsonObject { put("type", name) }
private val string = type("string")
private val integer = type("integer")
private val bool = type("boolean")
private val obj = type("object")
private val array = type("array")
private val stringArray = buildJsonObject {
    put("type", "array")
    put("items", string)
}
private val skillProperties = mapOf("name" to string, "relativePath" to string)
internal val manifestProperties = mapOf(
    "id" to string, "name" to string, "version" to string, "description" to string, "author" to string,
    "entry" to string, "capabilities" to array, "permissions" to obj, "tools" to array, "commands" to array,
)
private val operationArray = buildJsonObject {
    put("type", "array")
    putJsonObject("items") {
        put("type", "object")
        putJsonObject("properties") {
            put("op", buildJsonObject {
                put("type", "string")
                put("enum", JsonArray(listOf("add", "remove", "replace", "merge").map(::JsonPrimitive)))
            })
            put("path", string)
            put("value", buildJsonObject { put("description", "Any JSON value. Required except for remove.") })
        }
        put("required", JsonArray(listOf(JsonPrimitive("op"), JsonPrimitive("path"))))
    }
}
private const val MAX_SKILL_BYTES = 256 * 1024
