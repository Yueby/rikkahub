package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.OcrTransformer
import me.rerere.rikkahub.data.files.DocumentContent
import me.rerere.rikkahub.data.files.DocumentReader
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.repository.ConversationRepository
import java.io.File
import java.net.URI
import kotlin.uuid.Uuid

const val READ_HISTORY_MESSAGE_TOOL_NAME = "read_history_message"
private const val IMAGE_PAGE_SIZE = 4

fun createReadHistoryMessageTool(
    conversationRepository: ConversationRepository,
    conversationId: Uuid,
    supportsImageInput: Boolean,
    filesDir: File,
    eligibleMessageIds: () -> Set<Uuid>,
    documentReader: DocumentReader,
): Tool = createReadHistoryMessageTool(
    conversationId,
    supportsImageInput,
    filesDir,
    eligibleMessageIds,
    documentReader,
    conversationRepository::getConversationById,
)

internal fun createReadHistoryMessageTool(
    conversationId: Uuid,
    supportsImageInput: Boolean,
    filesDir: File,
    eligibleMessageIds: () -> Set<Uuid>,
    documentReader: DocumentReader,
    loadConversation: suspend (Uuid) -> Conversation?,
): Tool = Tool(
    name = READ_HISTORY_MESSAGE_TOOL_NAME,
    description =
    "Read a folded message from the current conversation. Use offset and limit to page through its text, " +
        "and mediaOffset to page through its images (4 per page).",
    parameters = {
        InputSchema.Obj(
            buildJsonObject {
                put("messageId", buildJsonObject { put("type", "string") })
                put("offset", buildJsonObject {
                    put("type", "integer")
                    put("minimum", 0)
                })
                put("limit", buildJsonObject {
                    put("type", "integer")
                    put("minimum", 1)
                    put("maximum", 20_000)
                })
                put("mediaOffset", buildJsonObject {
                    put("type", "integer")
                    put("minimum", 0)
                })
            },
            required = listOf("messageId"),
        )
    },
    needsApproval = { false },
    execute = read@{ input ->
        val args = input as? JsonObject ?: return@read listOf(UIMessagePart.Text("[ERROR, messageId is required]"))
        val id = (args["messageId"] as? JsonPrimitive)?.contentOrNull
            ?: return@read listOf(UIMessagePart.Text("[ERROR, messageId is required]"))
        val message = loadConversation(conversationId)?.takeIf { it.id == conversationId }
            ?.messageNodes?.asSequence()?.map { it.currentMessage }
            ?.firstOrNull { it.id.toString() == id }
            ?.takeIf { it.id in eligibleMessageIds() }
            ?: return@read listOf(UIMessagePart.Text("[ERROR, message not found in this conversation]"))
        val offset = ((args["offset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
        val limit = ((args["limit"] as? JsonPrimitive)?.intOrNull ?: 12_000).coerceIn(1, 20_000)
        val mediaOffset = ((args["mediaOffset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceAtLeast(0)
        withContext(Dispatchers.IO) {
            val parts = message.parts.flatMap(::expandToolOutput).map { part ->
                when {
                    part is UIMessagePart.Document -> {
                        val file = managedAttachment(part.url, filesDir, FileFolders.UPLOAD)
                            ?: return@withContext listOf(UIMessagePart.Text(UNAUTHORIZED_ATTACHMENT))
                        part.copy(url = file.attachmentUrl())
                    }
                    part is UIMessagePart.Image && part.url.startsWith("file:", ignoreCase = true) -> {
                        val file = managedAttachment(part.url, filesDir, FileFolders.UPLOAD, FileFolders.MEDIA_CREATION)
                            ?: return@withContext listOf(UIMessagePart.Text(UNAUTHORIZED_ATTACHMENT))
                        part.copy(url = file.attachmentUrl())
                    }
                    else -> part
                }
            }
            val allImages = parts.filterIsInstance<UIMessagePart.Image>()
            val images = allImages.drop(mediaOffset).take(IMAGE_PAGE_SIZE)
            val text = parts.mapNotNull { part ->
                when (part) {
                    is UIMessagePart.Text -> part.text
                    is UIMessagePart.Document -> {
                        val text = when (val content = documentReader.read(part)) {
                            is DocumentContent.Text -> content.text
                            is DocumentContent.Unreadable -> content.reason
                        }
                        "<UploadFile name=\"${part.fileName}\">\n$text\n</UploadFile>"
                    }
                    is UIMessagePart.ServerTool -> "[${part.toolName}] ${part.input}\n${part.output}"
                    is UIMessagePart.Video -> "[video]"
                    is UIMessagePart.Audio -> "[audio]"
                    else -> null
                }
            }.toMutableList()
            if (!supportsImageInput) images.forEach { text.add(OcrTransformer.performOcr(it)) }
            val full = maskInlineBinary(text.joinToString("\n"))
            val start = offset.coerceAtMost(full.length)
            val end = start + limit.coerceAtMost(full.length - start)
            val next = if (end < full.length) "\n[Next offset: $end]" else ""
            val nextMediaOffset = mediaOffset + images.size
            val nextMedia = if (nextMediaOffset < allImages.size) {
                "\n[Next mediaOffset: $nextMediaOffset]"
            } else {
                ""
            }
            listOf(UIMessagePart.Text(full.substring(start, end) + next + nextMedia)) +
                if (supportsImageInput && (offset == 0 || "mediaOffset" in args)) images else emptyList()
        }
    },
)

private const val UNAUTHORIZED_ATTACHMENT = "[ERROR, unauthorized attachment path]"

private fun File.attachmentUrl(): String = "file://${toURI().rawPath}"

private fun expandToolOutput(part: UIMessagePart): List<UIMessagePart> =
    if (part is UIMessagePart.Tool) {
        listOf(UIMessagePart.Text("[${part.toolName}] ${part.input}")) + part.output.flatMap(::expandToolOutput)
    } else {
        listOf(part)
    }

internal fun managedAttachment(url: String, filesDir: File, vararg folders: String): File? = runCatching {
    val file = File(URI(url)).canonicalFile
    val root = filesDir.canonicalFile
    file.takeIf {
        folders.any { folder ->
            val managedRoot = root.resolve(folder)
            managedRoot.canonicalFile == managedRoot && file.path.startsWith(managedRoot.path + File.separator)
        }
    }
}.getOrNull()

private val inlineBinary = Regex("""data:[^,\s"<>]*;base64,[a-z0-9+/=_-]+""", RegexOption.IGNORE_CASE)

internal fun maskInlineBinary(text: String): String = inlineBinary.replace(text) {
    if (it.value.startsWith("data:image/", ignoreCase = true)) "[image]" else "[binary]"
}
