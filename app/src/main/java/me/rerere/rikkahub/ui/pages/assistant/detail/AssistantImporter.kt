package me.rerere.rikkahub.ui.pages.assistant.detail

import android.content.Context
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.drew.imaging.ImageMetadataReader
import com.drew.lang.KeyValuePair
import com.drew.metadata.png.PngDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.AssistantAffectScope
import me.rerere.rikkahub.data.model.AssistantRegex
import me.rerere.rikkahub.data.model.Avatar
import me.rerere.rikkahub.data.model.InjectionPosition
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.ui.components.ui.AutoAIIcon
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.ui.toast.ToastType
import me.rerere.ui.toast.ToasterState
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

@Composable
internal fun AssistantImporter(
    modifier: Modifier = Modifier,
    onImport: (TavernImportResult) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier,
    ) {
        SillyTavernImporter(onImport = onImport)
    }
}

@Composable
private fun SillyTavernImporter(
    onImport: (TavernImportResult) -> Unit
) {
    val context = LocalContext.current
    val filesManager: FilesManager = koinInject()
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    var isLoading by remember { mutableStateOf(false) }

    val jsonPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            isLoading = true
            scope.launch {
                try {
                    runCatching {
                        importAssistantFromUri(
                            context = context,
                            uri = uri,
                            onImport = onImport,
                            toaster = toaster,
                            filesManager = filesManager,
                        )
                    }.onFailure { exception ->
                        exception.printStackTrace()
                        toaster.show(exception.message ?: context.getString(R.string.assistant_importer_import_failed))
                    }
                } finally {
                    isLoading = false
                }
            }
        }
    }

    val pngPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        uri?.let {
            isLoading = true
            scope.launch {
                try {
                    runCatching {
                        importAssistantFromUri(
                            context = context,
                            uri = uri,
                            onImport = onImport,
                            toaster = toaster,
                            filesManager = filesManager,
                        )
                    }.onFailure { exception ->
                        exception.printStackTrace()
                        toaster.show(exception.message ?: context.getString(R.string.assistant_importer_import_failed))
                    }
                } finally {
                    isLoading = false
                }
            }
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = {
                pngPickerLauncher.launch(arrayOf("image/png"))
            },
            enabled = !isLoading
        ) {
            AutoAIIcon(name = "tavern", modifier = Modifier.padding(end = 8.dp))
            Text(text = if (isLoading) stringResource(R.string.assistant_importer_importing) else stringResource(R.string.assistant_importer_import_tavern_png))
        }

        OutlinedButton(
            onClick = {
                jsonPickerLauncher.launch(arrayOf("application/json"))
            },
            enabled = !isLoading
        ) {
            AutoAIIcon(name = "tavern", modifier = Modifier.padding(end = 8.dp))
            Text(text = if (isLoading) stringResource(R.string.assistant_importer_importing) else stringResource(R.string.assistant_importer_import_tavern_json))
        }
    }
}

internal data class TavernImportResult(val assistant: Assistant, val lorebook: Lorebook?)

private class TavernCardParseException(val resourceId: Int, vararg val arguments: String) :
    IllegalArgumentException(arguments.firstOrNull())

internal fun parseTavernCard(
    json: JsonObject,
    avatarUri: String? = null,
    backgroundUri: String? = null,
): TavernImportResult {
    val spec = json.string("spec") ?: throw TavernCardParseException(R.string.assistant_importer_missing_spec_field)
    if (spec != "chara_card_v2" && spec != "chara_card_v3") {
        throw TavernCardParseException(R.string.assistant_importer_unsupported_spec, spec)
    }
    val data = json["data"] as? JsonObject
        ?: throw TavernCardParseException(R.string.assistant_importer_missing_data_field)
    val name = data.string("name") ?: throw TavernCardParseException(R.string.assistant_importer_missing_name_field)
    val firstMessage = data.string("first_mes")

    val prompt = buildString {
        appendLine("You are roleplaying as $name.")
        appendLine()
        data.string("system_prompt")?.takeIf(String::isNotBlank)?.let {
            appendLine(it)
            appendLine()
        }
        appendLine("## Description of the character")
        appendLine(data.string("description") ?: "Empty")
        appendLine()
        appendLine("## Personality of the character")
        appendLine(data.string("personality") ?: "Empty")
        appendLine()
        appendLine("## Scenario")
        append(data.string("scenario") ?: "Empty")
        data.string("mes_example")?.takeIf(String::isNotBlank)?.let {
            append("\n\n## Example Dialogue\n")
            append(it)
        }
        data.string("post_history_instructions")?.takeIf(String::isNotBlank)?.let {
            append("\n\n## Post-History Instructions\n")
            append(it)
        }
    }

    val lorebook = (data["character_book"] as? JsonObject)?.let { parseLorebook(it, name) }
    val extensions = data["extensions"] as? JsonObject
    val regexes = (extensions?.get("regex_scripts") as? JsonArray)
        ?.filterIsInstance<JsonObject>()
        ?.mapNotNull(::parseAssistantRegex)
        .orEmpty()
    val assistant = Assistant(
        name = name,
        presetMessages = firstMessage?.let { listOf(UIMessage.assistant(it)) }.orEmpty(),
        alternateGreetings = data["alternate_greetings"].nonBlankStrings(),
        systemPrompt = prompt,
        lorebookIds = lorebook?.let { setOf(it.id) }.orEmpty(),
        regexes = regexes,
    )
    return TavernImportResult(assistant.withTavernCardImages(avatarUri, backgroundUri), lorebook)
}

private fun Assistant.withTavernCardImages(avatarUri: String?, backgroundUri: String?): Assistant = copy(
    avatar = avatarUri?.let { Avatar.Image(it) } ?: Avatar.Dummy,
    useAssistantAvatar = avatarUri != null,
    background = backgroundUri,
)

private fun parseLorebook(book: JsonObject, characterName: String): Lorebook? {
    val rawEntries = when (val entries = book["entries"]) {
        is JsonArray -> entries
        is JsonObject -> entries.values
        else -> return null
    }
    val scanDepth = book.int("scan_depth") ?: 4
    val entries = rawEntries.filterIsInstance<JsonObject>().mapNotNull { entry ->
        val content = entry.string("content")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
        val extensions = entry["extensions"] as? JsonObject
        val position = entry.primitive("position")?.contentOrNull
        val injectionPosition = when {
            position == "at_depth" || position == "4" || extensions?.int("position") == 4 ->
                InjectionPosition.AT_DEPTH
            position == "before_char" || position == "0" ||
                (position == null && extensions?.int("position") == 0) ->
                InjectionPosition.BEFORE_SYSTEM_PROMPT
            else -> InjectionPosition.AFTER_SYSTEM_PROMPT
        }
        val role = when (entry.primitive("role")?.contentOrNull ?: extensions?.primitive("role")?.contentOrNull) {
            "0", "system" -> MessageRole.SYSTEM
            "2", "assistant" -> MessageRole.ASSISTANT
            else -> MessageRole.USER
        }
        val keys = (entry["keys"] ?: entry["key"]).nonBlankStrings()
        val secondaryKeys = if (entry.primitive("selective")?.booleanOrNull == true) {
            (entry["secondary_keys"] ?: entry["keysecondary"]).nonBlankStrings().distinct()
        } else {
            emptyList()
        }
        PromptInjection.RegexInjection(
            name = entry.string("name").orEmpty().ifBlank { entry.string("comment").orEmpty() },
            enabled = entry.primitive("enabled")?.booleanOrNull ?: (entry.primitive("disable")?.booleanOrNull != true),
            priority = entry.int("priority") ?: entry.int("insertion_order") ?: entry.int("order") ?: 0,
            position = injectionPosition,
            content = content,
            injectDepth = entry.int("depth") ?: extensions?.int("depth") ?: 4,
            role = role,
            keywords = keys.distinct(),
            secondaryKeywords = secondaryKeys,
            selectiveLogic = entry.int("selectiveLogic") ?: extensions?.int("selectiveLogic") ?: 0,
            useRegex = entry.primitive("use_regex")?.booleanOrNull ?: false,
            caseSensitive = entry.primitive("case_sensitive")?.booleanOrNull ?: false,
            scanDepth = scanDepth.coerceAtLeast(0),
            constantActive = entry.primitive("constant")?.booleanOrNull ?: false,
        )
    }
    if (entries.isEmpty()) return null
    return Lorebook(
        name = book.string("name").orEmpty().ifBlank { "$characterName Lorebook" },
        description = book.string("description").orEmpty(),
        entries = entries,
    )
}

private fun parseAssistantRegex(script: JsonObject): AssistantRegex? {
    val rawPattern = script.string("findRegex")?.takeIf(String::isNotBlank) ?: return null
    val lastSlash = rawPattern.lastIndexOf('/')
    val flags = rawPattern.substring(lastSlash + 1)
    val isLiteral = rawPattern.startsWith('/') && lastSlash > 0 && flags.all { it in "dgimsuvy" }
    val pattern = if (isLiteral) {
        val body = rawPattern.substring(1, lastSlash).takeIf(String::isNotBlank) ?: return null
        val kotlinFlags = flags.filter { it in "ims" }.toList().distinct().joinToString("")
        if (kotlinFlags.isEmpty()) body else "(?$kotlinFlags)$body"
    } else {
        rawPattern
    }
    if (runCatching { Regex(pattern) }.isFailure) return null

    val placement = script["placement"] as? JsonArray
    val scopes = placement.orEmpty().mapNotNull {
        when ((it as? JsonPrimitive)?.intOrNull) {
            1 -> AssistantAffectScope.USER
            2 -> AssistantAffectScope.ASSISTANT
            else -> null
        }
    }.toSet()
    if (placement != null && scopes.isEmpty()) return null
    return AssistantRegex(
        id = Uuid.random(),
        name = script.string("scriptName").orEmpty(),
        findRegex = pattern,
        replaceString = script.string("replaceString").orEmpty(),
        enabled = script.primitive("disabled")?.booleanOrNull != true &&
            script.primitive("promptOnly")?.booleanOrNull != true,
        affectingScope = scopes.ifEmpty { setOf(AssistantAffectScope.ASSISTANT) },
        visualOnly = script.primitive("markdownOnly")?.booleanOrNull ?: false,
        minDepth = script.int("minDepth"),
        maxDepth = script.int("maxDepth"),
        replaceAll = !isLiteral || 'g' in flags,
    )
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = this[key] as? JsonPrimitive

private fun JsonObject.string(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull

private fun JsonObject.int(key: String): Int? = primitive(key)?.intOrNull

private fun JsonElement?.nonBlankStrings(): List<String> = (this as? JsonArray).orEmpty()
    .filterIsInstance<JsonPrimitive>()
    .filter { it.isString }
    .map { it.content }
    .filter(String::isNotBlank)

private suspend fun importAssistantFromUri(
    context: Context,
    uri: Uri,
    onImport: (TavernImportResult) -> Unit,
    toaster: ToasterState,
    filesManager: FilesManager,
) {
    try {
        val result = withContext(Dispatchers.IO) {
            val mime = filesManager.getFileMimeType(uri)
            when (mime) {
                "image/png" -> {
                    val encodedCard = readPngCard(context, uri)
                    val json = Base64.decode(encodedCard, Base64.DEFAULT).decodeToString()
                    val card = parseTavernCard(Json.parseToJsonElement(json).jsonObject)
                    // Avatar and background files are deleted independently when replaced.
                    val images = filesManager.createChatFilesByContents(listOf(uri, uri))
                    if (images.size != 2) {
                        if (images.isNotEmpty()) filesManager.deleteChatFiles(images)
                        error(context.getString(R.string.assistant_importer_import_failed))
                    }
                    val (avatarUri, backgroundUri) = images
                    card.copy(
                        assistant = card.assistant.withTavernCardImages(avatarUri.toString(), backgroundUri.toString()),
                    )
                }

                "application/json" -> {
                    val json = context.contentResolver.openInputStream(uri)?.bufferedReader()
                        .use { it?.readText() }
                        ?: error(context.getString(R.string.assistant_importer_read_json_failed))
                    parseTavernCard(Json.parseToJsonElement(json).jsonObject)
                }

                else -> error(context.getString(R.string.assistant_importer_unsupported_file_type, mime ?: "unknown"))
            }
        }
        onImport(result)
    } catch (exception: Exception) {
        exception.printStackTrace()
        toaster.show(
            message = if (exception is TavernCardParseException) {
                context.getString(exception.resourceId, *exception.arguments)
            } else {
                exception.message ?: context.getString(R.string.assistant_importer_import_failed)
            },
            type = ToastType.Error
        )
    }
}

private fun readPngCard(context: Context, uri: Uri): String {
    val metadata = context.contentResolver.openInputStream(uri)?.use { ImageMetadataReader.readMetadata(it) }
    val text = metadata?.getDirectoriesOfType(PngDirectory::class.java).orEmpty()
        .flatMap { (it.getObject(PngDirectory.TAG_TEXTUAL_DATA) as? List<*>).orEmpty() }
        .filterIsInstance<KeyValuePair>()
        .associate { it.key to it.value.toString() }
    return text["ccv3"] ?: text["chara"] ?: error("No character data found")
}
