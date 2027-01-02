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
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.ExtensionModuleMode
import me.rerere.rikkahub.enhancement.extensions.ExtensionPermissions
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.ExtensionRevisionMismatch
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension
import me.rerere.rikkahub.enhancement.extensions.addsGrantsComparedTo
import me.rerere.rikkahub.enhancement.extensions.readBounded
import me.rerere.rikkahub.enhancement.extensions.writeAtomically
import me.rerere.rikkahub.utils.JsonInstant
import java.io.File
import java.nio.file.Files
import kotlin.uuid.Uuid

object SettingsAgentToolNames {
    const val SETTINGS_OVERVIEW = "settings_overview"
    const val SETTINGS_SCHEMA = "settings_schema"
    const val SETTINGS_GET = "settings_get"
    const val SETTINGS_EDIT = "settings_edit"
    const val SETTINGS_PATCH = "settings_patch"
    const val SETTINGS_ROLLBACK = "settings_rollback"
    const val ASSISTANT_DELETE = "assistant_delete"
    const val AUTOMATION_LIST = "automation_list"
    const val AUTOMATION_UPSERT = "automation_upsert"
    const val AUTOMATION_TOGGLE = "automation_toggle"
    const val AUTOMATION_DELETE = "automation_delete"
    const val LOREBOOK_SEARCH = "lorebook_search"
    const val LOREBOOK_UPSERT_ENTRY = "lorebook_upsert_entry"
    const val LOREBOOK_TOGGLE_ENTRY = "lorebook_toggle_entry"
    const val EXTENSION_GET = "extension_get"
    const val EXTENSION_UPSERT = "extension_upsert"
    const val EXTENSION_EDIT = "extension_edit"
    const val EXTENSION_FILES = "extension_files"
    const val EXTENSION_DELETE = "extension_delete"
    const val EXTENSION_BIND = "extension_bind"
    const val SKILL_GET = "skill_get"
    const val SKILL_EDIT = "skill_edit"
    const val SKILL_WRITE = "skill_write"
    const val SKILL_DELETE = "skill_delete"

    val ALL = setOf(
        SETTINGS_OVERVIEW, SETTINGS_SCHEMA, SETTINGS_GET, SETTINGS_EDIT, SETTINGS_PATCH, SETTINGS_ROLLBACK,
        ASSISTANT_DELETE,
        AUTOMATION_LIST, AUTOMATION_UPSERT, AUTOMATION_TOGGLE, AUTOMATION_DELETE,
        LOREBOOK_SEARCH, LOREBOOK_UPSERT_ENTRY, LOREBOOK_TOGGLE_ENTRY,
        EXTENSION_GET, EXTENSION_UPSERT, EXTENSION_EDIT, EXTENSION_FILES, EXTENSION_DELETE, EXTENSION_BIND,
        SKILL_GET, SKILL_EDIT, SKILL_WRITE, SKILL_DELETE,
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
        automation: AutomationAgentAdapter? = null,
        isAutomationRun: suspend () -> Boolean = { false },
    ): List<Tool> {
        val baseTools = listOf(
            tool(SettingsAgentToolNames.SETTINGS_OVERVIEW, "List settings sections, scheduled task count, extensions, skills and recent snapshots.") {
                SettingsPathEngine.buildOverview(
                    settingsStore.awaitLoaded(), extensions.listInstalled(), skills.listSkills(), snapshots.listSnapshots(),
                    automationTaskCount = automation?.listTasks()?.size,
                )
            },
            tool(
                SettingsAgentToolNames.SETTINGS_SCHEMA, "Describe the settings schema at a JSON Pointer. Use an empty path for the root.",
                properties = mapOf("path" to string),
            ) { SettingsPathEngine.describeSchema(it.text("path") ?: "") },
            tool(
                SettingsAgentToolNames.SETTINGS_GET, "Read redacted settings by JSON Pointer or [id=…] selector. Use query on a text field for literal hits with context and absolute UTF-16 hits[].matchOffsets, then pass editPath and revision to settings_edit. Paginate arrays and strings with offset and limit.",
                properties = mapOf("path" to string, "maxDepth" to integer, "offset" to integer, "limit" to integer, "query" to string),
                required = listOf("path"),
            ) {
                SettingsPathEngine.readPath(
                    settingsStore.awaitLoaded(), it.requireText("path"),
                    it.number("maxDepth", 4), it.number("offset", 0), it.optionalNumber("limit"), it.text("query"),
                )
            },
            createSettingsEditTool(settingsStore, policy, snapshots, mutationLock),
            createSettingsPatchTool(settingsStore, policy, snapshots, mutationLock, extensions),
            tool(
                SettingsAgentToolNames.SETTINGS_ROLLBACK, "Restore the entire settings snapshot and save the current settings first.",
                mutationLock, mapOf("snapshotId" to string), listOf("snapshotId"),
            ) {
                val restored = snapshots.restore(it.requireText("snapshotId"), settingsStore, isAgentRollback = true) {
                    policy.isAllowSensitiveWrites()
                }.getOrThrow()
                buildJsonObject { put("snapshotId", restored.id) }
            },
            createExtensionGetTool(extensions),
            createExtensionEditTool(extensions, policy, mutationLock),
            createExtensionFilesTool(extensions, policy, mutationLock),
            createExtensionUpsertTool(extensions, policy, mutationLock),
            createExtensionDeleteTool(extensions, policy, mutationLock),
            tool(
                SettingsAgentToolNames.SKILL_GET, "List skills or read SKILL.md or a relative file. Use name and query for literal hits with context and absolute UTF-16 content.hits[].matchOffsets, then skill_edit with revision. Set limit=0 for metadata only, or paginate with offset and limit.",
                properties = skillProperties + mapOf("offset" to integer, "limit" to integer, "query" to string),
            ) { input ->
                val name = input.text("name")
                if (name == null) {
                    require("query" !in input) { "Provide name to search a skill file" }
                    listPage("skills", skills.listSkills().map(::skillSummary), input)
                } else {
                    val skill = skills.resolveAgentSkill(name)
                    val path = input.text("relativePath") ?: "SKILL.md"
                    val root = if (skill.builtin) skills.getBuiltinSkillsDir() else skills.getSkillsDir()
                    readAgentSkill(root, skill, path, input)
                }
            },
            createSkillEditTool(skills::resolveAgentSkill, skills::getSkillsDir, mutationLock),
            tool(
                SettingsAgentToolNames.SKILL_WRITE, "Create or fully replace a user skill or relative file. Prefer skill_edit for local changes. Write a valid SKILL.md before adding supporting files.",
                mutationLock, skillProperties + ("content" to string), listOf("name", "content"),
            ) { input ->
                val name = validateSkillName(input.requireText("name"))
                val path = input.text("relativePath") ?: "SKILL.md"
                val content = input.requireText("content").encodeToByteArray()
                val existing = skills.findSkill(name)
                val userRoot = skills.getSkillsDir()
                val nominalDir = requireNotNull(SkillPaths.resolveSkillDir(userRoot, name)) { "Invalid skill directory" }
                val directory = existing?.takeUnless { it.builtin }?.let {
                    requireNotNull(SkillPaths.resolveSkillDir(userRoot, it.skillDir.name)) { "Invalid user skill directory" }
                } ?: nominalDir
                checkSkillDirectoryCollision(directory, name)
                val file = resolveAgentSkillFile(directory, path)
                validateAgentSkillWrite(directory, file, name, content, existing)
                val overridesBuiltin = existing?.builtin == true || skills.getBuiltinSkillsDir().listFiles().orEmpty().any {
                    resolveAgentSkillFile(it, "SKILL.md").takeIf(File::isFile)?.let { file ->
                        SkillValidator.validate(file.readText()).getOrNull() == name
                    } == true
                }
                file.writeAtomically(content, preservePermissions = true)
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
                deletionResult(skill.name)
            },
        ) + createLorebookAgentTools(settingsStore, policy, snapshots, mutationLock) + automation?.let {
            createAutomationAgentTools(it, settingsStore::awaitLoaded, currentAssistantId, mutationLock, isAutomationRun)
        }.orEmpty()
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

internal const val MAX_EXTENSION_EDITS = 32
internal const val MAX_EDIT_CHARS = 64 * 1024
private const val EDIT_RULES = "Supply revision and 1..$MAX_EXTENSION_EDITS literal edits ($MAX_EDIT_CHARS characters total). " +
    "Each non-empty oldText must be unique in the original unless you supply matchOffset, its zero-based absolute " +
    "UTF-16 start. With matchOffset, copy oldText exactly at that offset, including line endings. Without it, " +
    "a unique CRLF/LF-only match is allowed after zero exact matches. Edits must not overlap and apply atomically. " +
    "Use empty newText to delete. On a matching error, follow retry using a fresh read with query and revision."

internal fun createSettingsPatchTool(
    settingsStore: SettingsStore,
    policy: SettingsAgentPolicyStore,
    snapshots: SettingsSnapshotStore,
    mutationLock: Mutex = Mutex(),
    extensions: ExtensionRepository? = null,
) = toolWithMetadata(
    SettingsAgentToolNames.SETTINGS_PATCH,
    "Apply replace, add, remove or merge operations atomically. Prefer settings_edit for local text changes. Use /- to append to an array. To delete an assistant along with its conversations and memories, use assistant_delete instead. Provide a concise Chinese reason describing what changed so it appears clearly in the snapshot history UI.",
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
    suspend fun applyChanges(installed: List<InstalledExtension>) = snapshots.updateWithSnapshot(
        settingsStore, "pre_patch", summary,
        allowRetryOnConflict = !hasNumericArrayIndex(operations),
    ) { before ->
        val patch = SettingsPathEngine.applyPatch(before, operations, policy.isAllowSensitiveWrites())
        checkNewExtensionBindings(before, patch.settings, installed, policy.isAllowSensitiveWrites())
        SnapshotUpdate(patch.settings, operations.map { it.path }, patch)
    }
    val mayChangeBindings = operations.any { it.path.isEmpty() || it.path.startsWith("/assistants") }
    val (snapshot, result) = if (extensions != null && mayChangeBindings) {
        extensions.withBindingSnapshot(::applyChanges)
    } else {
        applyChanges(emptyList())
    }
    val json = buildJsonObject {
        put("snapshotId", snapshot.id)
        put("summary", snapshot.summary)
        put("diff", JsonInstant.encodeToJsonElement(result.diff))
        if (result.affectsConversationDefaults) {
            put("note", "Existing persisted conversations keep their saved configuration. New conversations inherit the changed defaults.")
        }
    }
    SettingsAgentToolResult(json, result.patchDisplayMetadata())
}

internal fun createSettingsEditTool(
    settingsStore: SettingsStore,
    policy: SettingsAgentPolicyStore,
    snapshots: SettingsSnapshotStore,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.SETTINGS_EDIT,
    "Use editPath as path from settings_get or lorebook_search for local edits to prompts, assistant regexes, " +
        "quick messages, mode injections and lorebook entries. Use [id=UUID], never indexes. Optional Chinese reason. $EDIT_RULES",
    mutationLock, settingsEditProperties, listOf("path", "revision", "edits"),
) { input ->
    require(input.keys.all { it in settingsEditProperties }) { "Unexpected settings_edit parameter" }
    val path = input.requireText("path")
    val revision = input.requireText("revision")
    val reason = input.lorebookSummary("局部修改设置文本")
    val (snapshot, edit) = snapshots.updateWithSnapshot(settingsStore, "pre_patch", reason) { before ->
        prepareSettingsEdit(before, path, revision, input["edits"], policy.isAllowSensitiveWrites())
    }
    val target = snapshot.changedPaths.single()
    edit.result(SettingsAgentToolNames.SETTINGS_EDIT, textRevision(target, edit.text), buildJsonObject {
        put("path", target)
        put("snapshotId", snapshot.id)
        put("summary", snapshot.summary)
    })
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
            "Set include_content for matching context. Continue entries with offset=nextOffset if needed. " +
            "Pass editPath as path and revision directly to settings_edit for local content changes.",
        properties = mapOf(
            "lorebook_id" to string, "query" to string, "enabled_only" to bool, "include_content" to bool,
            "max_content_chars" to integer, "limit" to integer, "offset" to integer,
        ),
    ) { searchLorebooks(settingsStore.awaitLoaded().lorebooks, it) },
    tool(
        SettingsAgentToolNames.LOREBOOK_UPSERT_ENTRY,
        "Append a lorebook entry or update supplied fields. content replaces the entire body. " +
            "For local text changes prefer lorebook_search with include_content then settings_edit. " +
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
    val offset = input.number("offset", 0)
    require(offset >= 0) { "offset must be non-negative" }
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
    }.drop(offset).take(limit + 1).toList()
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
            val path = "/lorebooks[id=${book.id}]/entries[id=${entry.id}]/content"
            val content = entry.content.redactedLorebookText()
            if (entry.content.isEditableText(content)) {
                put("editPath", path)
                put("revision", textRevision(path, content))
            }
            if (includeContent) {
                put("contentPreview", content.take(content.safeTextBoundary(minOf(content.length, maxContentChars))))
                if (query.isNotEmpty()) put("hits", textHits(content, query, 0, maxContentChars, ignoreCase = true))
            }
        }
    }
    var bookCount = bookMetadata.size
    var entryCount = entries.size
    var page = entries
    while (true) {
        val result = buildJsonObject {
            put("lorebooks", JsonArray(bookMetadata.take(bookCount)))
            put("entries", JsonArray(page.take(entryCount)))
            put("hasMoreLorebooks", bookCount < bookMetadata.size)
            put("hasMore", entryCount < matches.size)
            if (entryCount in 1 until matches.size) put("nextOffset", offset + entryCount)
        }
        if (boundedSettingsResult(result) == result) return result
        // 大型书库优先保留可直接修改的命中结果，不能只返回空列表和 hasMore。
        when {
            entryCount > 1 -> entryCount--
            bookCount > 0 -> bookCount /= 2
            entryCount == 1 && page === entries -> {
                val first = entries.first()
                page = listOf(buildJsonObject {
                    for (key in listOf("lorebookId", "entryId", "editPath", "revision", "contentChars", "hits")) {
                        first[key]?.let { put(key, it) }
                    }
                    put("truncated", true)
                })
            }
            else -> return boundedSettingsResult(result)
        }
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
        // settings_get returns the lowercase serial name, while this tool advertises the enum name.
        requireNotNull(InjectionPosition.entries.find { it.name.equals(name, ignoreCase = true) }) {
            "Invalid position: $name"
        }
    }
    val keywords = input.stringList("keywords")
    require(keywords.orEmpty().none { it.isBlank() }) { "Keywords must not be blank" }
    val depth = input.optionalNumber("depth")
    val scanDepth = input.optionalNumber("scan_depth")
    require(depth == null || depth >= 0) { "depth must be non-negative" }
    require(scanDepth == null || scanDepth >= 0) { "scan_depth must be non-negative" }
    return copy(
        name = input.text("name") ?: name,
        content = input.text("content")?.also { requireUnmaskedReplacement(content, it) } ?: content,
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

internal fun createExtensionGetTool(extensions: ExtensionRepository) = tool(
    SettingsAgentToolNames.EXTENSION_GET,
    "List QuickJS projects or read one by id or name. relativePath selects a file (default entry). " +
        "Without relativePath, query also searches all project files in searchResults; use nextSearchOffset for more files. " +
        "Use id, relativePath, revision, grants and absolute UTF-16 hits[].matchOffsets within that file for exact edits. " +
        "Set limit=0 for the installed configuration, including default values, grants and enabled state, without source text. " +
        "For oversized manifests, join manifestPage.text chunks in order and use manifestPage.nextOffset as manifestOffset " +
        "until hasMore is false. Paginate source with offset, fileTree with treeOffset and lockedLibraries with libraryOffset.",
    properties = mapOf(
        "id" to type("string", "Installed extension ID. Omit both id and name to list extensions."),
        "name" to type("string", "Alternative selector matching an installed extension's display name."),
        "relativePath" to type("string", "Project-relative file path. Defaults to the entry file."),
        "offset" to type("integer", "Zero-based UTF-16 source offset, or extension list offset when listing."),
        "limit" to type("integer", "Maximum source characters or extension list items. Use 0 with id or name for configuration only."),
        "query" to type("string", "Literal search text, up to 240 UTF-16 characters."),
        "searchOffset" to type("integer", "Continue project search using nextSearchOffset."),
        "treeOffset" to type("integer", "Continue the project file tree using nextTreeOffset."),
        "libraryOffset" to type("integer", "Continue the locked library list using nextLibraryOffset."),
        "manifestOffset" to type("integer", "Read only a page of the redacted manifest JSON. Use manifestPage.nextOffset to continue."),
    ),
) { input ->
    val id = input.text("id")
    val name = input.text("name")
    val query = input.text("query")
    val relativePath = input.text("relativePath")
    val manifestOffset = input.optionalNumber("manifestOffset")
    require(id == null || name == null) { "Provide either id or name" }
    require((query == null && relativePath == null && manifestOffset == null) || id != null || name != null) { "Provide id or name" }
    require(query == null || query.length in 1..240) { "Provide a query of 1..240 UTF-16 characters" }
    val installed = extensions.listInstalled()
    if (id == null && name == null) {
        listPage("extensions", installed.map(::extensionSummary), input)
    } else {
        val matches = if (id != null) {
            installed.filter { it.manifest.id == id }
        } else {
            val selector = requireNotNull(name).trim()
            require(selector.isNotEmpty()) { "Provide a non-blank script name" }
            installed.filter { it.manifest.name.equals(selector, true) }.ifEmpty {
                installed.filter { it.manifest.name.contains(selector, ignoreCase = true) }
            }
        }
        require(matches.size <= 1) { "Ambiguous extension name. List extensions and pass id." }
        val extension = requireNotNull(matches.singleOrNull()) { "Extension does not exist" }
        val manifest = redactExtensionJson(JsonInstant.encodeToJsonElement(extension.manifest)).jsonObject
        val manifestJson = manifest.toString()
        if (manifestOffset != null) {
            return@tool buildJsonObject {
                put("id", extension.manifest.id)
                put("revision", extension.revision)
                put("enabled", extension.enabled)
                put("manifestPage", textPage(manifestJson, manifestOffset, 8_000, null))
            }
        }
        val path = relativePath ?: extension.manifest.entry
        validateAgentProjectPath(path)
        val source = requireNotNull(extension.readFile(path)) { "Project file does not exist" }
        val limit = input.optionalNumber("limit")
        val searching = query != null && limit != 0
        val keys = if (searching) null else extensions.storage.listEntries(extension.manifest.id).keys.filterNot(::isCredentialName)
        val sourcePage = extensionSourcePage(source, input.number("offset", 0), limit, query)
        val projectMeta = extensionProjectMetadata(extension, input, query?.takeIf { searching && relativePath == null })
        buildJsonObject {
            val manifestBudget = if (limit == 0) 12_000 else 3_000
            val compactManifest = manifestJson.encodeToByteArray().size > manifestBudget
            val visible = if (searching || compactManifest) {
                val grants = JsonObject(manifest.filterKeys { it == "id" || it in extensionGrantProperties })
                val grantsFit = grants.toString().encodeToByteArray().size <= 3_000
                if (!searching || !grantsFit) put("manifestTruncated", true)
                if (limit == 0) put("manifestPage", textPage(manifestJson, 0, 4_000, null))
                if (grantsFit) grants else JsonObject(mapOf("id" to manifest.getValue("id")))
            } else {
                manifest
            }
            put("id", extension.manifest.id)
            if (searching || compactManifest) put("name", extensionPreviewText(extension.manifest.name, 120))
            put("manifest", visible)
            put("revision", extension.revision)
            put("contentDigest", extension.contentDigest)
            put("enabled", extension.enabled)
            put("installedAt", extension.installedAt)
            put("relativePath", extensionPreviewText(path))
            put("entry", extensionPreviewText(extension.manifest.entry))
            if ("redacted" in sourcePage) put("redacted", true)
            put("source", sourcePage)
            projectMeta.forEach { (key, value) -> put(key, value) }
            if (keys != null) put("kvKeys", JsonArray(keys.take(12).map { JsonPrimitive(extensionPreviewText(it, 70)) }))
        }
    }
}

internal fun createExtensionEditTool(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.EXTENSION_EDIT,
    "Edit one QuickJS project file. Pass id and optional relativePath (default entry) from extension_get. $EDIT_RULES " +
        "If any capability or permission is granted, copy both capabilities and permissions from the manifest to the top level. " +
        "Network permissions require sensitive writes. Manifest, enabled state and KV are preserved.",
    mutationLock, extensionEditProperties, listOf("id", "revision", "edits"),
) { input ->
    require(input.keys.all { it in extensionEditProperties }) { "Only file edits are supported" }
    val id = input.requireText("id")
    val revision = input.requireText("revision")
    val existing = extensions.project(id)
    existing.checkAgentProjectRevision(revision)
    val path = input.text("relativePath") ?: existing.manifest.entry
    validateAgentProjectPath(path)
    lateinit var edit: AgentTextEdit
    var beforeLength = 0
    val updated = extensions.mutateProject(id, revision) {
        requireAgentExtensionGrants(id, existing, input, policy)
        val source = requireNotNull(readFile(path)) { "Project file does not exist" }
        beforeLength = source.length
        edit = applyExtensionFileEdits(path, source, input["edits"])
        writeFile(path, edit.text)
    }
    edit.result(SettingsAgentToolNames.EXTENSION_EDIT, updated.revision, buildJsonObject {
        put("id", id)
        put("name", extensionPreviewText(updated.manifest.name, 120))
        put("relativePath", extensionPreviewText(path))
        put("contentDigest", updated.contentDigest)
        put("diff", extensionEditDetails(edit, beforeLength))
    })
}

internal fun createExtensionUpsertTool(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.EXTENSION_UPSERT,
    "Create a QuickJS script or ESM library with id, name and source. " +
        "To change an installed extension's configuration, read extension_get with limit=0, then pass id, revision " +
        "and the fields to update. Omit source to preserve every project file and any omitted settings. " +
        "Tools and commands replace their entire lists when provided. If replacing source, declare every permission to retain. " +
        "To change a granted extension or add grants, " +
        "explicitly supply both capabilities and permissions. Adding grants always requires the current revision. " +
        "Network permissions require sensitive writes. Libraries, ESM scripts and multi-file projects always require " +
        "a revision when updating. Use extension_files for project layout and dependencies and extension_edit for exact source edits. " +
        "Use extension_bind for the current conversation and settings_patch for assistant defaults.",
    mutationLock, extensionUpsertProperties,
) { input ->
    val request = parseExtensionUpsert(input)
    val installed = upsertAgentExtension(
        extensions, policy, request.id, request.manifest, request.source, request.enabled, request.revision,
    )
    JsonObject(extensionSummary(installed) + mapOf(
        "revision" to JsonPrimitive(installed.revision),
        "contentDigest" to JsonPrimitive(installed.contentDigest),
    ))
}

internal fun createExtensionDeleteTool(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.EXTENSION_DELETE,
    "Delete a QuickJS extension, all its project files, and its KV storage. " +
        "Supply the current revision for a library, ESM extension, or multi-file project. Repeat any installed grants.",
    mutationLock, extensionGrantProperties + mapOf("id" to string, "revision" to string), listOf("id"),
) { input ->
    val id = input.requireText("id")
    lateinit var existing: InstalledExtension
    extensions.delete(id) { current ->
        existing = requireNotNull(current) { "Extension does not exist" }
        existing.checkAgentMutationRevision(input.text("revision"))
        requireAgentExtensionGrants(id, existing, input, policy)
    }
    deletionResult(existing.manifest.name)
}

internal fun InstalledExtension.checkAgentMutationRevision(revision: String?, required: Boolean = false) =
    checkAgentProjectRevision(
        revision,
        required = required || requiresZip || manifest.kind == ExtensionKind.LIBRARY ||
            manifest.moduleMode == ExtensionModuleMode.ESM,
    )

internal fun extensionStructureError(
    existing: InstalledExtension?,
    manifest: ExtensionManifest,
    replacingSource: Boolean,
): String? = when {
    existing == null -> if (manifest.dependencies.isEmpty()) null else "Use extension_files to add dependencies"
    manifest.kind != existing.manifest.kind -> "The kind of an installed extension cannot change"
    manifest.dependencies != existing.manifest.dependencies -> "Use extension_files to change dependencies"
    existing.requiresZip && (replacingSource || manifest.entry != existing.manifest.entry ||
        manifest.moduleMode != existing.manifest.moduleMode) ->
        "Use extension_edit or extension_files to change project files, entry, or module mode"
    else -> null
}

internal suspend fun upsertAgentExtension(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    id: String,
    provided: JsonObject,
    source: String?,
    enabled: Boolean?,
    revision: String? = null,
): InstalledExtension = extensions.upsertExtension(id, enabled, confirmedGrantChanges = true) { existing ->
    val replacingSource = existing != null && source != null && existing.scriptSource != source
    if (existing == null && revision != null) throw ExtensionRevisionMismatch()
    val entrySource = source ?: requireNotNull(existing) { "Supply source to create an extension" }.scriptSource
    val manifest = effectiveExtensionManifest(id, provided, existing, replacingSource)
    extensionStructureError(existing, manifest, replacingSource)?.let { throw IllegalArgumentException(it) }
    if (existing != null) {
        existing.checkAgentMutationRevision(
            revision, required = source == null || manifest.addsGrantsComparedTo(existing.manifest),
        )
        if (source != null) requireUnmaskedReplacement(existing.scriptSource, source)
        if (existing.differsFromAgentUpsert(manifest, replacingSource, enabled)) {
            require(!existing.manifest.missingGrants(provided)) {
                "修改扩展时必须显式声明 capabilities 和 permissions"
            }
            checkExtensionPermissions(existing.manifest, policy.isAllowSensitiveWrites())
        }
    }
    require(!manifest.missingGrants(provided)) { "Explicitly supply both capabilities and permissions" }
    if (existing == null || replacingSource) {
        require(entrySource.isEditableText()) { "Cannot write credentials or redaction markers into project files" }
    }
    checkExtensionPermissions(manifest, policy.isAllowSensitiveWrites())
    manifest to entrySource
}

internal data class ExtensionUpsertArguments(
    val id: String,
    val manifest: JsonObject,
    val source: String?,
    val enabled: Boolean?,
    val revision: String?,
)

internal fun parseExtensionUpsert(input: JsonObject): ExtensionUpsertArguments {
    require(input.keys.all { it in extensionUpsertProperties }) { "Unknown extension upsert argument" }
    val flat = input.filterKeys { it in manifestProperties }
    val nested = input["manifest"]?.let {
        require(it is JsonObject) { "Invalid extension manifest" }
        it
    }.orEmpty()
    require(flat.all { (key, value) -> key !in nested || nested[key] == value }) {
        "Top-level extension fields conflict with manifest"
    }
    val manifest = JsonObject(flat + nested)
    require(manifest.keys.all { it in manifestProperties }) { "Unknown extension manifest field" }
    return ExtensionUpsertArguments(
        manifest.requireText("id"), manifest, input.text("source"), input.flag("enabled"), input.text("revision"),
    )
}

internal fun missingExtensionPermissionDeclaration(
    existing: InstalledExtension?,
    provided: JsonObject,
    source: String?,
    enabled: Boolean? = null,
): Boolean {
    if (extensionGrantProperties.keys.all { it in provided }) return false
    val replacingSource = existing != null && source != null && source != existing.scriptSource
    val manifest = try {
        effectiveExtensionManifest(existing?.manifest?.id ?: provided.requireText("id"), provided, existing, replacingSource)
    } catch (_: IllegalArgumentException) {
        return false
    }
    return manifest.missingGrants(provided) ||
        (existing != null && existing.manifest.missingGrants(provided) &&
            existing.differsFromAgentUpsert(manifest, replacingSource, enabled))
}

private fun InstalledExtension.differsFromAgentUpsert(
    candidate: ExtensionManifest,
    replacingSource: Boolean,
    enabled: Boolean?,
): Boolean = replacingSource || candidate != manifest || (enabled != null && enabled != this.enabled)

internal fun ExtensionManifest.missingGrants(provided: JsonObject): Boolean =
    (capabilities.isNotEmpty() || permissions != ExtensionPermissions()) &&
        ("capabilities" !in provided || "permissions" !in provided)

internal fun effectiveExtensionManifest(
    id: String,
    provided: JsonObject,
    existing: InstalledExtension?,
    replacingSource: Boolean = false,
): ExtensionManifest {
    require(!provided.toString().containsRedactionMarker()) { "Omit redacted manifest fields to retain their values" }
    val defaults = existing?.let { JsonInstant.encodeToJsonElement(it.manifest).jsonObject }.orEmpty()
    val fields = (defaults + provided + ("id" to JsonPrimitive(id))).toMutableMap()
    val permissions = provided["permissions"] as? JsonObject
    permissions?.flag("allowBackgroundHttp")
    permissions?.stringList("allowedImageDomains")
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

private fun SkillManager.resolveAgentSkill(name: String): SkillMetadata {
    validateSkillName(name)
    val matches = listSkills().filter { it.name == name }
    require(matches.size <= 1) { "Ambiguous skill name. Resolve duplicate names first." }
    return requireNotNull(matches.singleOrNull()) { "Skill does not exist" }
}

internal fun validateAgentSkillWrite(directory: File, file: File, name: String, content: ByteArray, existing: SkillMetadata?) {
    require(content.size <= MAX_SKILL_BYTES) { "Skill file is too large" }
    val text = content.decodeToString()
    if (text.containsRedactionMarker() && existing != null) {
        requireUnmaskedReplacement(if (file.isFile) file.readSkillText() else "", text)
    }
    if (file == directory.resolve("SKILL.md")) {
        require(SkillValidator.validate(text).getOrNull() == name) {
            "Invalid SKILL.md or frontmatter name does not match"
        }
    } else {
        require(existing != null && !existing.builtin) { "Create a user SKILL.md before editing supporting files" }
    }
}

private fun SkillMetadata.fileRevision(path: String, content: String) =
    textRevision("$builtin/$name/${skillDir.name}/$path", content)

private fun existingSkillFile(root: File, skill: SkillMetadata, path: String): File {
    val directory = requireNotNull(SkillPaths.resolveSkillDir(root, skill.skillDir.name)) { "Invalid skill directory" }
    val file = resolveAgentSkillFile(directory, path)
    require(!Files.isSymbolicLink(root.toPath()) && directory == root.canonicalFile.resolve(skill.skillDir.name) &&
        file == directory.resolve(path) && !Files.isSymbolicLink(directory.resolve("SKILL.md").toPath())
    ) { "Symbolic links are not supported in skill paths" }
    require(file.isFile) { "Skill file does not exist" }
    return file
}

private fun File.readSkillText(): String {
    val bytes = inputStream().use { it.readBounded(MAX_SKILL_BYTES) }
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true).also {
            require('\u0000' !in it) { "Expected a UTF-8 text file" }
        }
    } catch (_: java.nio.charset.CharacterCodingException) {
        throw IllegalArgumentException("Expected a UTF-8 text file")
    }
}

internal fun readAgentSkill(root: File, skill: SkillMetadata, path: String, input: JsonObject): JsonObject {
    val content = existingSkillFile(root, skill, path).readSkillText()
    return buildJsonObject {
        put("name", skill.name)
        put("skill", skillSummary(skill))
        put("relativePath", path)
        put("revision", skill.fileRevision(path, content))
        val visible = redactFreeTextSecrets(content)
        if (!content.isEditableText(visible)) put("redacted", true)
        put("content", textPage(visible, input, input.text("query")))
    }
}

internal fun createSkillEditTool(
    resolveSkill: (String) -> SkillMetadata,
    skillsRoot: () -> File,
    mutationLock: Mutex = Mutex(),
) = tool(
    SettingsAgentToolNames.SKILL_EDIT, "Edit an existing UTF-8 user skill file. Omit relativePath for SKILL.md. $EDIT_RULES",
    mutationLock, skillEditProperties, listOf("name", "revision", "edits"),
) { input ->
    require(input.keys.all { it in skillEditProperties }) { "Unexpected skill_edit parameter" }
    val skill = resolveSkill(input.requireText("name"))
    editAgentSkill(skillsRoot(), skill, input.text("relativePath") ?: "SKILL.md", input)
}

internal fun editAgentSkill(root: File, skill: SkillMetadata, path: String, input: JsonObject): JsonObject {
    requireUserSkill(skill)
    val file = existingSkillFile(root, skill, path)
    val directory = skill.skillDir.canonicalFile
    val content = file.readSkillText()
    if (skill.fileRevision(path, content) != input.requireText("revision")) {
        throw AgentTextEditFailure(AgentTextEditErrorCode.STALE_REVISION, SettingsAgentToolNames.SKILL_GET)
    }
    val edit = applyAgentTextEdits(content, input["edits"], SettingsAgentToolNames.SKILL_GET)
    require('\u0000' !in edit.text) { "Expected a UTF-8 text file" }
    val bytes = edit.text.encodeToByteArray()
    validateAgentSkillWrite(directory, file, skill.name, bytes, skill)
    if (SkillValidator.validate(directory.resolve("SKILL.md").readSkillText()).getOrNull() != skill.name ||
        existingSkillFile(root, skill, path) != file || file.readSkillText() != content
    ) {
        throw AgentTextEditFailure(AgentTextEditErrorCode.STALE_REVISION, SettingsAgentToolNames.SKILL_GET)
    }
    file.writeAtomically(bytes, preservePermissions = true)
    return edit.result(SettingsAgentToolNames.SKILL_EDIT, skill.fileRevision(path, edit.text), buildJsonObject {
        put("name", skill.name)
        put("relativePath", path)
    })
}

internal fun checkSkillDirectoryCollision(directory: File, name: String) {
    val skillFile = resolveAgentSkillFile(directory, "SKILL.md")
    if (!skillFile.isFile) return
    val content = skillFile.inputStream().use { it.readBounded(MAX_SKILL_BYTES) }.decodeToString()
    val existingName = SkillFrontmatterParser.parse(content)["name"]
    require(existingName == null || existingName == name) { "Skill directory collision: SKILL.md belongs to another skill" }
}

internal fun checkExtensionPermissions(manifest: ExtensionManifest, allowSensitiveWrites: Boolean) {
    val permissions = manifest.permissions
    if (!allowSensitiveWrites && (permissions.allowedDomains.isNotEmpty() ||
            permissions.allowedImageDomains.isNotEmpty() || permissions.allowBackgroundHttp)) {
        throw sensitiveWriteError()
    }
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
    put("name", extensionPreviewText(extension.manifest.name, 120))
    put("version", extensionPreviewText(extension.manifest.version, 40))
    put("enabled", extension.enabled)
    put("kind", Json.encodeToJsonElement(extension.manifest.kind))
    put("moduleMode", Json.encodeToJsonElement(extension.manifest.moduleMode))
}

internal fun skillSummary(skill: SkillMetadata) = buildJsonObject {
    put("name", skill.name.take(120))
    put("description", redactFreeTextSecrets(skill.description).take(180))
    put("builtin", skill.builtin)
}

internal fun deletionResult(name: String) = buildJsonObject {
    put("success", true)
    safeAgentLabel(name)?.let { put("name", it.take(it.safeTextBoundary(120))) }
}

internal fun tool(
    name: String,
    description: String,
    mutationLock: Mutex? = null,
    properties: Map<String, JsonElement> = emptyMap(),
    required: List<String> = emptyList(),
    execute: suspend (JsonObject) -> JsonObject,
) = toolWithMetadata(name, description, mutationLock, properties, required) { input ->
    SettingsAgentToolResult(execute(input))
}

private data class SettingsAgentToolResult(val json: JsonObject, val metadata: JsonObject? = null)

private fun toolWithMetadata(
    name: String,
    description: String,
    mutationLock: Mutex?,
    properties: Map<String, JsonElement>,
    required: List<String>,
    execute: suspend (JsonObject) -> SettingsAgentToolResult,
) = Tool(
    name = name,
    description = description,
    parameters = { InputSchema.Obj(JsonObject(properties), required) },
    needsApproval = { settingsAgentToolNeedsApproval(name) },
    parallelRead = when (name) {
        SettingsAgentToolNames.SETTINGS_SCHEMA,
        SettingsAgentToolNames.AUTOMATION_LIST,
        SettingsAgentToolNames.SETTINGS_GET,
        SettingsAgentToolNames.LOREBOOK_SEARCH -> true
        else -> false
    },
    execute = { input ->
        withContext(Dispatchers.IO) {
            val result = try {
                val args = input as? JsonObject ?: throw IllegalArgumentException("Expected a JSON object")
                if (mutationLock == null) execute(args) else mutationLock.withLock { execute(args) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: AgentTextEditFailure) {
                SettingsAgentToolResult(e.result)
            } catch (e: ExtensionAgentOperationFailure) {
                SettingsAgentToolResult(e.result)
            } catch (_: ExtensionRevisionMismatch) {
                SettingsAgentToolResult(AgentTextEditFailure(
                    AgentTextEditErrorCode.STALE_REVISION, SettingsAgentToolNames.EXTENSION_GET,
                ).result)
            } catch (e: IllegalArgumentException) {
                SettingsAgentToolResult(buildJsonObject {
                    // Raw serialization errors can contain user data.
                    val message = if (e is kotlinx.serialization.SerializationException) "Invalid tool input" else e.message
                    val visible = if (name.startsWith("extension_")) message?.let(::redactFreeTextSecrets) else message
                    put("error", visible?.take(300) ?: "Invalid tool input")
                })
            } catch (e: Exception) {
                val safeError = e.message?.takeIf { it == AUTOMATION_MUTATION_BLOCKED }
                SettingsAgentToolResult(buildJsonObject { put("error", safeError ?: "Could not complete the operation") })
            }
            listOf(UIMessagePart.Text(boundedSettingsResult(result.json).toString(), metadata = result.metadata))
        }
    },
)

internal fun JsonObject.text(key: String): String? = get(key)?.let {
    require(it is JsonPrimitive && it.isString) { "Expected a string for $key" }
    it.content
}

internal fun JsonObject.requireText(key: String): String = requireNotNull(text(key)) { "Missing $key" }
internal fun JsonObject.number(key: String, default: Int): Int = optionalNumber(key) ?: default
private fun JsonObject.optionalNumber(key: String): Int? = get(key)?.let {
    requireNotNull((it as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull) { "Expected an integer for $key" }
}
internal fun JsonObject.flag(key: String): Boolean? = get(key)?.let {
    requireNotNull((it as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull) { "Expected a boolean for $key" }
}

internal fun JsonObject.stringList(key: String): List<String>? = get(key)?.let {
    require(it is JsonArray) { "Expected a string array for $key" }
    it.map { element ->
        require(element is JsonPrimitive && element.isString) { "Expected a string array for $key" }
        element.content
    }
}

private fun textPage(text: String, input: JsonObject, query: String? = null): JsonObject =
    textPage(text, input.number("offset", 0), input.optionalNumber("limit"), query)

internal fun textPage(text: String, offset: Int, requestedLimit: Int?, query: String?): JsonObject {
    require(query == null || query.isNotEmpty()) { "Provide a non-empty query" }
    val rawLimit = requestedLimit ?: if (query == null) 4000 else 600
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
    var limit = rawLimit.coerceIn(1, 8000)
    // Leave room for the target, revision and manifest when a page contains multibyte or escaped text.
    while (true) {
        val page = buildTextPage(text, offset, limit, query)
        if (limit == 1 || page.toString().encodeToByteArray().size < 16_000) return page
        limit /= 2
    }
}

private fun buildTextPage(text: String, offset: Int, limit: Int, query: String?): JsonObject {
    val safeOffset = offset.coerceAtMost(text.length)
    if (query != null) {
        val match = text.nextAgentTextMatch(query, safeOffset)
        val next = if (match < 0) -1 else text.nextAgentTextMatch(query, match + 1)
        val before = (limit - query.length).coerceAtLeast(0) / 2
        val start = if (match < 0) text.length else text.editBoundary((match - before).coerceIn(0, (text.length - limit).coerceAtLeast(0)))
        val hits = textHits(text, query, safeOffset, limit)
        val lastHit = hits.lastOrNull()?.jsonObject?.getValue("matchOffsets")?.jsonArray?.lastOrNull()?.jsonPrimitive?.int
        return buildJsonObject {
            put("length", text.length)
            put("offset", start)
            put("matchOffset", match.takeIf { it >= 0 })
            put("hits", hits)
            if (lastHit != null) {
                val nextHit = text.nextAgentTextMatch(query, lastHit + 1)
                if (nextHit >= 0) put("nextHitsOffset", nextHit)
            }
            put("text", text.substring(start, text.editBoundary((start + limit).coerceAtMost(text.length), forward = true)))
            put("hasMore", next >= 0)
            put("nextOffset", if (next < 0) text.length else next)
        }
    }
    val start = text.editBoundary(safeOffset)
    val nextOffset = text.editBoundary((start + limit).coerceAtMost(text.length), forward = true)
    val chunk = text.substring(start, nextOffset)
    return buildJsonObject {
        put("length", text.length)
        put("offset", start)
        put("text", chunk)
        put("hasMore", nextOffset < text.length)
        put("nextOffset", nextOffset)
    }
}

private fun textHits(text: String, query: String, offset: Int, limit: Int, ignoreCase: Boolean = false): JsonArray {
    val windows = mutableListOf<IntRange>()
    val matches = mutableListOf<Int>()
    val width = minOf(limit, 240)
    var cursor = offset
    while (matches.size < 8) {
        val match = text.nextAgentTextMatch(query, cursor, ignoreCase)
        if (match < 0) break
        matches.add(match)
        val start = text.editBoundary((match - (width - query.length).coerceAtLeast(0) / 2).coerceAtLeast(0))
        val end = text.editBoundary(minOf(text.length, start + width), forward = true)
        val previous = windows.lastOrNull()
        if (previous != null && start <= previous.last + 1) {
            windows[windows.lastIndex] = previous.first until end
        } else {
            windows.add(start until end)
        }
        cursor = match + 1
    }
    return JsonArray(windows.map { window ->
        buildJsonObject {
            put("offset", window.first)
            put("matchOffsets", JsonArray(matches.filter { it in window }.map(::JsonPrimitive)))
            put("text", text.substring(window))
        }
    })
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

internal fun type(name: String, description: String? = null) = buildJsonObject {
    put("type", name)
    if (description != null) put("description", description)
}
private val string = type("string")
private val integer = type("integer")
private val bool = type("boolean")
private val stringArray = buildJsonObject {
    put("type", "array")
    put("items", string)
}
private val skillProperties = mapOf("name" to string, "relativePath" to string)
internal val editProperties = mapOf(
    "revision" to string,
    "edits" to buildJsonObject {
        put("type", "array")
        put("minItems", 1)
        put("maxItems", MAX_EXTENSION_EDITS)
        putJsonObject("items") {
            put("type", "object")
            putJsonObject("properties") {
                put("oldText", string)
                put("newText", string)
                putJsonObject("matchOffset") {
                    put("type", "integer")
                    put("minimum", 0)
                    put("description", "Zero-based absolute UTF-16 start of this exact oldText in the original revision.")
                }
            }
            put("required", JsonArray(listOf(JsonPrimitive("oldText"), JsonPrimitive("newText"))))
        }
    },
)
private val settingsEditProperties = editProperties + mapOf("path" to string, "reason" to string)
private val skillEditProperties = skillProperties + editProperties
private fun extensionEnum(description: String, vararg values: String) = buildJsonObject {
    put("type", "string")
    put("description", "$description Allowed values: ${values.joinToString()}.")
    put("enum", JsonArray(values.map(::JsonPrimitive)))
}

private fun extensionObject(
    description: String,
    properties: Map<String, JsonElement>,
    required: List<String> = emptyList(),
) = buildJsonObject {
    put("type", "object")
    put("description", description)
    put("properties", JsonObject(properties))
    put("additionalProperties", false)
    if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
}

private fun extensionArray(description: String, items: JsonObject) = buildJsonObject {
    put("type", "array")
    put("description", description)
    put("items", items)
}

internal val extensionGrantProperties = mapOf(
    "capabilities" to extensionArray(
        "Complete capability list. Pass [] to remove all capabilities.",
        extensionEnum(
            "Capability to grant.",
            "render", "tools", "prompt", "after_response", "card_actions", "commands",
        ),
    ),
    "permissions" to extensionObject(
        "Key-value storage, network and external card image grants.",
        mapOf(
            "kv" to type("boolean", "Allow this extension to use its key-value storage."),
            "allowedDomains" to extensionArray(
                "Complete network allowlist of exact lowercase hostnames. Pass [] to clear it.",
                type("string", "Hostname such as example.com. Use no scheme, port, path or wildcard."),
            ),
            "allowedImageDomains" to extensionArray(
                "Domains whose HTTPS URLs stored in extension KV may be loaded as card images. Pass [] to clear it.",
                type("string", "Public lowercase hostname such as cdn.example.com or a leading wildcard like *.example.com."),
            ),
            "allowBackgroundHttp" to type(
                "boolean", "Allow onAfterResponse to make up to two HTTP requests to allowedDomains per turn, including redirects.",
            ),
        ),
    ),
)
private val extensionEditProperties = editProperties + extensionGrantProperties + mapOf("id" to string, "relativePath" to string)
private val manifestProperties = extensionGrantProperties + mapOf(
    "id" to type("string", "Stable extension ID. Required here or inside manifest."),
    "name" to type("string", "Display name. Required when creating an extension."),
    "version" to type("string", "Version shown in the extension manager. Defaults to 1.0.0."),
    "description" to type("string", "Extension description. Pass an empty string to clear it."),
    "author" to type("string", "Extension author. Pass an empty string to clear it."),
    "homepage" to type("string", "Homepage URL. Pass an empty string to clear it."),
    "updateUrl" to type("string", "URL of the distributable extension update. Pass an empty string to clear it."),
    "entry" to type("string", "Project-relative JavaScript entry path. Defaults to main.js. Use extension_files for multi-file entry changes."),
    "kind" to extensionEnum("Extension kind at creation. Libraries must be ESM and cannot be enabled.", "script", "library"),
    "moduleMode" to extensionEnum("JavaScript module mode. Use extension_files to convert a multi-file project.", "classic", "esm"),
    "dependencies" to buildJsonObject {
        put("type", "object")
        put("description", "Map of locked library IDs to versions. May repeat the installed map verbatim. Use extension_files to change it.")
        put("additionalProperties", string)
    },
    "tools" to extensionArray(
        "Complete tool list. Pass [] to remove all tools. Grant the tools capability to expose them.",
        extensionObject(
            "Tool specification for the extension's runTool hook.",
            mapOf(
                "name" to type("string", "Unique tool name using lowercase letters, digits or underscores."),
                "description" to type("string", "Describe what the tool does and when the model should call it."),
                "parameters" to type(
                    "object",
                    """Map input names directly to JSON Schema property definitions, e.g. {"query":{"type":"string","description":"Search query"}}.""",
                ),
                "required" to extensionArray("Names of required inputs from parameters.", string),
            ),
            required = listOf("name", "description"),
        ),
    ),
    "commands" to extensionArray(
        "Complete slash command list. Pass [] to remove all commands. Grant the commands capability to expose them.",
        extensionObject(
            "Slash command specification.",
            mapOf(
                "name" to type("string", "Unique lowercase command name without the leading slash."),
                "description" to type("string", "Short description shown in the command picker."),
                "usage" to type("string", "Usage hint shown after the command name, e.g. <query>."),
            ),
            required = listOf("name"),
        ),
    ),
)
private val extensionUpsertProperties = manifestProperties + mapOf(
    "manifest" to extensionObject("Alternative to top-level manifest fields. Omitted fields use installed values or defaults.", manifestProperties),
    "source" to type("string", "Entry JavaScript. Required for creation. Omit for configuration changes to preserve the source."),
    "enabled" to type("boolean", "Set whether the script is enabled globally. Omit to retain its current state."),
    "revision" to type("string", "Current extension_get revision. Required when omitting source, adding grants or updating a library, ESM or multi-file project."),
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
