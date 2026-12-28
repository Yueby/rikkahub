package me.rerere.rikkahub.enhancement.settingsagent

import androidx.annotation.StringRes
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import kotlin.uuid.Uuid

internal data class SettingsReadTarget(
    @StringRes val action: Int,
    @StringRes val label: Int?,
    val name: String?,
    val position: String?,
    val query: String?,
    val matches: Int?,
    val total: Int?,
    val length: Int?,
    val injectionNumber: Int? = null,
    @StringRes val valueLabel: Int? = null,
    val modelId: Uuid? = null,
    val collection: String? = null,
    val bookKey: String? = null,
    val entityKey: String? = null,
)

internal fun SettingsReadTarget.toContextScope(): ToolContextScope? {
    val displayName = name ?: position ?: return null
    val key = entityKey ?: return null
    return when (collection) {
        "lorebooks" -> ToolContextScope.LorebookBook(bookKey = key, bookName = displayName)
        "entries" -> ToolContextScope.LorebookEntry(bookKey = bookKey, entryKey = key, entryName = displayName)
        null -> null
        else -> ToolContextScope.SettingsEntity(collection = collection, entityKey = key, displayName = displayName)
    }
}

internal fun isEntitySettingsReadPath(rawPath: String?): Boolean {
    val path = rawPath?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (isSensitiveSettingsPath(path)) return false
    val segments = runCatching { parseSettingsPath(path) }.getOrNull() ?: return false
    if (segments.size < 2) return false
    val root = (segments.firstOrNull() as? PathSegment.Key)?.name ?: return false
    return root in setOf("lorebooks", "assistants", "modeInjections", "quickMessages", "assistantTags", "customThemes")
}

private val settingsReadUuid = Regex("""(?i)[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}|[0-9a-f]{32}""")

internal fun safeAgentLabel(raw: String?): String? {
    val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    if ("[id=" in text || settingsReadUuid.containsMatchIn(text) || '\\' in text ||
        text.startsWith('/') || text.startsWith('{') || text.startsWith('[') && text.endsWith(']') ||
        text.startsWith("../") || text.startsWith("./") || "://" in text
    ) return null
    return redactFreeTextSecrets(text).replace(Regex("\\s+"), " ")
}

internal val promptLabels = mapOf(
    "titlePrompt" to R.string.setting_model_page_prompt_title,
    "translatePrompt" to R.string.setting_model_page_prompt_translation,
    "suggestionPrompt" to R.string.setting_model_page_prompt_suggestion,
    "ocrPrompt" to R.string.setting_model_page_prompt_ocr,
)

private val injectionLabels = mapOf(
    "priority" to R.string.prompt_page_priority_label,
    "position" to R.string.prompt_page_injection_position,
    "role" to R.string.prompt_page_injection_role,
    "injectDepth" to R.string.prompt_page_inject_depth,
)

private val entryLabels = mapOf(
    "keywords" to R.string.ex_agent_path_keys,
    "keys" to R.string.ex_agent_path_keys,
    "secondaryKeywords" to R.string.ex_agent_path_secondary_keywords,
    "selectiveLogic" to R.string.ex_agent_path_selective_logic,
    "useRegex" to R.string.prompt_page_use_regex,
    "caseSensitive" to R.string.prompt_page_case_sensitive,
    "scanDepth" to R.string.prompt_page_scan_depth,
    "constantActive" to R.string.prompt_page_constant_active,
)

private val settingsLabels = mapOf(
    "dynamicColor" to R.string.setting_page_dynamic_color,
    "themeId" to R.string.setting_page_theme_setting,
    "networkSetting" to R.string.setting_page_preferences_network,
    "chatGPTRegistrations" to R.string.setting_provider_page_account,
    "favoriteModels" to R.string.model_list_favorite,
    "chatModelId" to R.string.ex_agent_path_chat_model_id,
    "fastModelId" to R.string.setting_model_page_fast_model,
    "fastModelReasoningLevel" to R.string.setting_model_page_fast_model,
    "memoryModelId" to R.string.setting_model_page_memory_model,
    "memoryModelReasoningLevel" to R.string.setting_model_page_memory_model,
    "autoMemoryFollowChatModel" to R.string.setting_model_page_memory_model_auto_follow_chat,
    "autoMemoryModelId" to R.string.setting_model_page_memory_model_auto,
    "autoMemoryModelReasoningLevel" to R.string.setting_model_page_memory_model_auto,
    "imageGenerationModelId" to R.string.imggen_page_title,
    "enableAutoTitle" to R.string.setting_model_page_enable_auto_title,
    "translateModeId" to R.string.setting_model_page_translate_model,
    "translateTargetLanguage" to R.string.translation_language_selection_title,
    "translateThinkingBudget" to R.string.assistant_page_thinking_budget,
    "enableSuggestion" to R.string.setting_model_page_enable_suggestion,
    "enableAutoCompress" to R.string.setting_display_page_auto_compress_title,
    "autoCompressThreshold" to R.string.setting_display_page_auto_compress_threshold_title,
    "ocrModelId" to R.string.setting_model_page_ocr_model,
    "assistantId" to R.string.assistant_page_current_assistant,
    "assistantTags" to R.string.assistant_page_tags,
    "searchCommonOptions" to R.string.search_picker_title,
    "searchServiceSelected" to R.string.setting_page_search_service,
    "uploadS3Config" to R.string.setting_files_page_folder_upload,
    "selectedTTSProviderId" to R.string.ex_agent_path_tts_providers,
    "selectedASRProviderId" to R.string.ex_agent_path_asr_providers,
    "defaultTTSPlaybackSpeed" to R.string.setting_tts_page_speed,
    "webServerEnabled" to R.string.setting_page_web_server,
    "webServerPort" to R.string.setting_page_web_server_port,
    "webServerJwtEnabled" to R.string.setting_page_web_server_jwt_enable,
    "webServerLocalhostOnly" to R.string.setting_page_web_server_localhost_only,
    "webServerAccessPassword" to R.string.setting_page_web_server_password,
    "backupReminderConfig" to R.string.backup_page_reminder_title,
    "sponsorAlertDismissedAt" to R.string.setting_page_donate,
    "messageTemplate" to R.string.assistant_page_message_template,
    "compressPrompt" to R.string.assistant_page_compress_prompt,
    "findRegex" to R.string.assistant_page_regex_find_regex,
    "replaceString" to R.string.assistant_page_regex_replace_string,
    "userNickname" to R.string.placeholder_nickname,
    "fontSizeRatio" to R.string.setting_display_page_font_size_title,
    "chainOfThoughtStyle" to R.string.setting_display_page_chain_of_thought_style_title,
    "bubbleOpacity" to R.string.setting_display_page_bubble_opacity_title,
    "showAssistantBubble" to R.string.setting_display_page_show_assistant_bubble_title,
    "showUserAvatar" to R.string.setting_display_page_show_user_avatar_title,
    "showModelName" to R.string.setting_display_page_show_model_name_title,
    "showTokenUsage" to R.string.setting_display_page_show_token_usage_title,
    "showThinkingContent" to R.string.setting_display_page_show_thinking_content_title,
    "enableHtmlCards" to R.string.ex_card_render_in_chat,
    "enableHtmlCardInteraction" to R.string.ex_card_interaction,
    "enableMessageGenerationHapticEffect" to R.string.setting_display_page_enable_message_generation_haptic_effect_title,
    "showDateTimeInMessage" to R.string.setting_display_page_show_datetime_in_message_title,
    "codeBlockAutoWrap" to R.string.setting_display_page_code_block_auto_wrap_title,
    "codeBlockAutoCollapse" to R.string.setting_display_page_code_block_auto_collapse_title,
    "showLineNumbers" to R.string.setting_display_page_show_line_numbers_title,
    "enableLatexRendering" to R.string.setting_display_page_enable_latex_rendering_title,
    "enableBlurEffect" to R.string.setting_display_page_enable_blur_effect_title,
    "enableQuoteHighlight" to R.string.setting_display_page_enable_quote_highlight_title,
    "autoCloseThinking" to R.string.setting_display_page_auto_collapse_thinking_title,
    "chatFontFamily" to R.string.setting_display_page_chat_font_family_title,
    "sendOnEnter" to R.string.setting_display_page_send_on_enter_title,
    "enableAutoRetry" to R.string.setting_page_preferences_network_auto_retry,
    "proxyUrl" to R.string.setting_page_preferences_network_proxy,
    "password" to R.string.backup_page_password,
    "username" to R.string.backup_page_username,
)

private val wordBoundary = Regex("(?<=[a-z])(?=[A-Z])")

// Only use localized categories. A path may contain IDs, private keys or user-entered names.
@StringRes
internal fun settingsTargetCategory(path: String): Int {
    val root = runCatching { parseSettingsPath(path).firstOrNull() as? PathSegment.Key }.getOrNull()?.name
        ?: return R.string.ex_agent_path_global
    if (root in promptLabels) return R.string.setting_model_page_prompt
    return knownSettingsReadLabel("/$root") ?: settingsLabels[root] ?: R.string.ex_agent_path_global
}

internal fun settingsSchemaTitle(path: String, includeIds: Boolean = false, string: (Int) -> String): String? {
    val selectors = mutableMapOf<Int, String>()
    val fields = settingsSchemaFields(path) { index, segment ->
        // Only a schema-confirmed list position is safe to show. Map keys and arbitrary IDs are private.
        val suffix = when (segment) {
            is PathSegment.Key -> if (segment.name == "-") string(R.string.ex_agent_path_new_item) else segment.ordinal()
            is PathSegment.Id -> if (includeIds) Uuid.parseOrNull(segment.value)?.let { "#${it.toString().take(8)}" } else null
        }
        if (suffix != null) selectors[index] = suffix
    }
    val root = fields.firstOrNull() ?: return null
    val key = fields.last()
    fun label(key: String, rootField: Boolean): String {
        val injectionLabel = when (root) {
            "lorebooks" -> injectionLabels[key] ?: entryLabels[key]
            "modeInjections" -> injectionLabels[key]
            else -> null
        }
        val id = injectionLabel ?: settingsLabels[key] ?: promptLabels[key] ?:
            knownSettingsReadLabel(if (rootField) "/$key" else "/$root/$key")
        return id?.let(string) ?: key.replace(wordBoundary, " ").replaceFirstChar { it.uppercase() }
    }
    return when {
        key in promptLabels -> "${label(key, true)} · ${string(R.string.setting_model_page_prompt)}"
        key.endsWith("ModelReasoningLevel") -> "${label(key, true)} · ${string(R.string.ex_agent_path_reasoning_level)}"
        selectors.isNotEmpty() -> fields.indices.filter { it == 0 || it in selectors || it == fields.lastIndex }
            .joinToString(" · ") { index ->
                listOfNotNull(label(fields[index], index == 0), selectors[index]).joinToString(" ")
            }
        fields.size == 1 -> label(root, true)
        else -> "${label(root, true)} · ${label(key, false)}"
    }
}

internal fun JsonObject?.stringValue(key: String) =
    (this?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content

private const val READ_EXCERPT_MAX_CHARS = 80
private val readExcerptWhitespace = Regex("[\\s\\p{Z}]+")
private val readExcerptPath = Regex("""(?:[A-Za-z]:[\\/]|~?[\\/]|\.{1,2}[\\/])[^\s\\/][^\s]*|(?:[\w.-]+[\\/])+[\w.-]+""")

internal fun settingsReadExcerpt(path: String, result: JsonObject?): String? {
    if (result == null) return null
    val value = result["value"] as? JsonPrimitive ?: return null
    if (!value.isString || isSensitiveSettingsLeaf(path, value) || !isSettingsReadExcerptPath(path)) return null
    // A settings page can omit the redaction marker if it falls beyond the page. An edit path certifies the full text.
    if (result.booleanValue("hasMore") == true && result.stringValue("editPath") == null) return null
    return result.readExcerpt("value")
}

internal fun agentPageExcerpt(result: JsonObject?, pageKey: String): String? {
    if (result == null || result.booleanValue("redacted") == true || pageKey !in setOf("source", "content")) return null
    return (result[pageKey] as? JsonObject)?.readExcerpt("text")
}

private fun isSettingsReadExcerptPath(path: String): Boolean {
    val segments = runCatching { parseSettingsPath(path.trim()) }.getOrNull() ?: return false
    val root = (segments.firstOrNull() as? PathSegment.Key)?.name ?: return false
    val field = (segments.lastOrNull() as? PathSegment.Key)?.name ?: return false
    return when (segments.size) {
        1 -> root in promptLabels
        3 -> segments[1].isReadSelector() && when (root) {
            "assistants" -> field in setOf("systemPrompt", "messageTemplate", "compressPrompt")
            "modeInjections", "quickMessages" -> field == "content"
            else -> false
        }
        5 -> root == "lorebooks" && segments[1].isReadSelector() && segments[2] == PathSegment.Key("entries") &&
            segments[3].isReadSelector() && field == "content"
        else -> false
    }
}

private fun JsonObject.booleanValue(key: String): Boolean? = (get(key) as? JsonPrimitive)?.booleanOrNull

private fun JsonObject.readExcerpt(textKey: String): String? {
    if (booleanValue("redacted") == true || countTextPageMatches(this) != null) return null
    val offset = (get("offset") as? JsonPrimitive)?.intOrNull
    if ("offset" in this && offset != 0) return null
    val raw = stringValue(textKey)?.takeIf { it.isNotBlank() && it.isEditableText() } ?: return null
    val text = raw.replace(readExcerptWhitespace, " ").trim()
    if (text.isEmpty() || !text.isEditableText() || isStructuralPatchSummary(text) ||
        "://" in text || "[id=" in text || settingsReadUuid.containsMatchIn(text) || readExcerptPath.matches(text)
    ) return null
    val hasMore = booleanValue("hasMore") == true
    if (!hasMore && text.length <= READ_EXCERPT_MAX_CHARS) return text
    val end = text.safeTextBoundary(minOf(text.length, READ_EXCERPT_MAX_CHARS - 1))
    return text.substring(0, end).trimEnd() + "…"
}

private fun PathSegment.isReadSelector(): Boolean = when (this) {
    is PathSegment.Id -> value.isNotBlank()
    is PathSegment.Key -> name.toIntOrNull()?.let { it >= 0 && it.toString() == name } == true
}

private fun PathSegment.Key.ordinal() = name.toIntOrNull()?.let { "#${it.toLong() + 1}" }

// Only display known enum values. Unknown strings must never be treated as user-facing labels.
@StringRes
private fun readScalarLabel(label: Int, value: JsonPrimitive): Int? {
    if (!value.isString) return value.booleanOrNull?.let {
        if (it) R.string.media_creation_page_param_on else R.string.media_creation_page_param_off
    }
    return when (label) {
        R.string.ex_agent_path_reasoning_level -> reasoningLabels[value.content]
        R.string.prompt_page_injection_position -> when (value.content.lowercase()) {
            "before_system_prompt" -> R.string.prompt_page_position_before_system
            "after_system_prompt" -> R.string.prompt_page_position_after_system
            "top_of_chat" -> R.string.prompt_page_position_top_of_chat
            "bottom_of_chat" -> R.string.prompt_page_position_bottom_of_chat
            "at_depth" -> R.string.prompt_page_position_at_depth
            else -> null
        }
        R.string.prompt_page_injection_role -> when (value.content.lowercase()) {
            "system" -> R.string.chat_page_branch_tree_role_system
            "assistant" -> R.string.chat_page_branch_tree_role_assistant
            "user" -> R.string.chat_page_branch_tree_role_user
            else -> null
        }
        else -> null
    }
}

internal fun resolveSettingsReadTarget(
    path: String,
    result: JsonObject?,
    query: String?,
    settings: Settings? = null,
): SettingsReadTarget? {
    if (isSensitiveSettingsPath(path)) return null
    val segments = runCatching { parseSettingsPath(path) }.getOrNull() ?: return null
    val root = (segments.firstOrNull() as? PathSegment.Key)?.name ?: return null
    val rootLabel = when (root) {
        "lorebooks" -> R.string.ex_agent_path_lorebooks
        "assistants" -> R.string.ex_agent_path_assistants
        "modeInjections" -> R.string.ex_agent_path_mode_injections
        "quickMessages" -> R.string.ex_agent_path_quick_messages
        "assistantTags" -> R.string.assistant_page_tags
        "customThemes" -> R.string.ex_agent_path_custom_themes
        else -> {
            if (segments.size != 1) return null
            promptLabels[root] ?: when (root) {
                "chatModelId", "dynamicColor" -> settingsLabels[root]
                else -> knownSettingsReadLabel(path)
            }
        }
    } ?: return null
    if (segments.size > 5 || segments.size >= 2 && !segments[1].isReadSelector()) return null
    val nested = segments.size >= 4
    val collection = if (nested) {
        if (!segments[3].isReadSelector()) return null
        when {
            root == "lorebooks" && segments[2] == PathSegment.Key("entries") -> "entries"
            root == "assistants" && segments[2] == PathSegment.Key("regexes") -> "regexes"
            else -> return null
        }
    } else {
        root
    }
    val item = segments.size == 2 || segments.size == 4
    val label = when {
        segments.size == 3 || segments.size == 5 -> {
            val field = (segments.last() as? PathSegment.Key)?.name ?: return null
            readFieldLabel(collection, field, path) ?: return null
        }
        collection == "entries" -> R.string.ex_agent_path_entries
        collection == "regexes" -> R.string.ex_agent_path_regexes
        else -> rootLabel
    }

    val value = result?.get("value")
    val obj = (value as? JsonObject)?.takeIf { item }
    fun safeText(raw: String?): String? {
        val text = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (text == obj.stringValue("id") ||
            segments.any { it is PathSegment.Id && it.value == text }
        ) return null
        return compactRedactedQuery(text)
    }

    // 历史记录只按稳定 ID 回查。列表可能已重排，不能用旧索引取当前名称。
    val stable = result.stringValue("editPath")?.let { runCatching { parseSettingsPath(it) }.getOrNull() }
        ?.takeIf { edit ->
            edit.size == segments.size && segments.indices.all { index ->
                segments[index] == edit[index] ||
                    (index == 1 || index == 3) && segments[index] is PathSegment.Key && edit[index] is PathSegment.Id
            }
        } ?: segments
    val id = (stable.getOrNull(1) as? PathSegment.Id)?.value
    val childId = (stable.getOrNull(3) as? PathSegment.Id)?.value
    fun localName(): String? {
        if (settings == null || id == null || nested && childId == null) return null
        return when (collection) {
            "lorebooks" -> settings.lorebooks.singleOrNull { it.id.toString() == id }?.name
            "entries" -> settings.lorebooks.singleOrNull { it.id.toString() == id }
                ?.entries?.singleOrNull { it.id.toString() == childId }?.name
            "assistants" -> settings.assistants.singleOrNull { it.id.toString() == id }?.name
            "regexes" -> settings.assistants.singleOrNull { it.id.toString() == id }
                ?.regexes?.singleOrNull { it.id.toString() == childId }?.name
            "modeInjections" -> settings.modeInjections.singleOrNull { it.id.toString() == id }?.name
            "quickMessages" -> settings.quickMessages.singleOrNull { it.id.toString() == id }?.title
            "assistantTags" -> settings.assistantTags.singleOrNull { it.id.toString() == id }?.name
            "customThemes" -> settings.customThemes.singleOrNull { it.id == id }?.name
            else -> null
        }
    }
    fun selectorKey(segment: PathSegment?): String? = when (segment) {
        is PathSegment.Id -> "id:${segment.value}"
        is PathSegment.Key -> segment.ordinal()?.let { "pos:$it" }
        null -> null
    }
    val parentKey = selectorKey(stable.getOrNull(1))
    val childKey = selectorKey(stable.getOrNull(3))
    val resolvedEntityKey = when {
        segments.size < 2 -> null
        collection == "entries" -> childKey
        nested -> if (parentKey != null && childKey != null) "$parentKey/$childKey" else null
        else -> parentKey
    }
    fun count(key: String) = (result?.get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
    val nameKey = if (collection == "quickMessages") "title" else "name"
    val scalar = (value as? JsonPrimitive)?.takeIf {
        query == null && result?.booleanValue("redacted") != true && result?.booleanValue("hasMore") != true &&
            !isSensitiveSettingsLeaf(path, it)
    }
    return SettingsReadTarget(
        action = if (root == "lorebooks") R.string.ex_agent_read_lorebook else R.string.ex_agent_read_settings,
        label = label.takeUnless { it == R.string.ex_agent_path_lorebooks },
        name = safeText(obj.stringValue(nameKey)) ?: safeText(localName()),
        position = segments.filterIsInstance<PathSegment.Key>().mapNotNull { it.ordinal() }
            .joinToString(" / ").ifEmpty { null },
        query = safeText(query),
        matches = countTextPageMatches(result),
        total = count("total") ?: (value as? JsonArray)?.size,
        length = count("length"),
        injectionNumber = when (label) {
            R.string.prompt_page_inject_depth, R.string.prompt_page_scan_depth, R.string.prompt_page_priority_label ->
                scalar?.takeUnless { it.isString }?.intOrNull
            else -> null
        },
        valueLabel = scalar?.let { readScalarLabel(label, it) },
        modelId = if (label == R.string.ex_agent_path_chat_model_id && scalar?.isString == true) {
            Uuid.parseOrNull(scalar.content)
        } else null,
        collection = collection.takeIf { segments.size >= 2 },
        bookKey = parentKey.takeIf { root == "lorebooks" && segments.size >= 2 },
        entityKey = resolvedEntityKey,
    )
}

private fun readFieldLabel(collection: String, field: String, path: String): Int? = when {
    (collection == "modeInjections" || collection == "entries") && field in injectionLabels -> injectionLabels[field]
    field == "name" && collection != "quickMessages" -> R.string.ex_agent_path_name
    field == "enabled" && collection in setOf("lorebooks", "entries", "regexes", "modeInjections") ->
        R.string.ex_agent_path_enabled
    field == "content" && collection in setOf("entries", "modeInjections", "quickMessages") ->
        R.string.ex_agent_path_content
    collection == "lorebooks" && field == "entries" -> R.string.ex_agent_path_entries
    collection == "lorebooks" && field == "description" -> R.string.prompt_page_description
    collection == "entries" -> entryLabels[field]
    collection == "quickMessages" && field == "title" -> R.string.assistant_page_quick_message_title
    collection == "regexes" && field == "findRegex" -> R.string.assistant_page_regex_find_regex
    collection == "regexes" && field == "replaceString" -> R.string.assistant_page_regex_replace_string
    collection == "assistants" -> when (field) {
        "systemPrompt" -> R.string.ex_agent_path_system_prompt
        "messageTemplate" -> R.string.assistant_page_message_template
        "compressPrompt" -> R.string.assistant_page_compress_prompt
        "contextMessageLimit", "contextMessageSize" -> R.string.ex_agent_path_context_message_size
        "maxTokens" -> R.string.assistant_page_max_tokens
        "quickMessageIds" -> R.string.ex_agent_path_quick_messages
        "streamOutput" -> R.string.assistant_page_stream_output
        "enableMemory" -> R.string.assistant_page_memory
        "useGlobalMemory" -> R.string.assistant_page_global_memory
        "enableWebSearch" -> R.string.quick_start_page_search_title
        "temperature", "topP", "reasoningLevel", "chatModelId", "regexes", "localTools",
        "enabledExtensionIds", "lorebookIds", "modeInjectionIds" -> knownSettingsReadLabel(path)
        else -> null
    }
    else -> null
}
