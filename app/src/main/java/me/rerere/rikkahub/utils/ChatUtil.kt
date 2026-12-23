package me.rerere.rikkahub.utils

import android.content.Context
import android.net.Uri
import android.util.Log
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.enhancement.context.MAX_DOCUMENT_BYTES
import me.rerere.rikkahub.ui.context.Navigator
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import kotlin.uuid.Uuid

private const val TAG = "ChatUtil"

fun navigateToChatPage(
    navigator: Navigator,
    chatId: Uuid = Uuid.random(),
    initText: String? = null,
    initFiles: List<Uri> = emptyList(),
    nodeId: Uuid? = null,
    assistantId: Uuid? = null,
) {
    Log.i(TAG, "navigateToChatPage: navigate to $chatId")
    navigator.navigateToChat(
        Screen.Chat(
            id = chatId.toString(),
            text = initText,
            files = initFiles.map { it.toString() },
            nodeId = nodeId?.toString(),
            assistantId = assistantId?.toString(),
        )
    )
}

fun Context.copyMessageToClipboard(message: UIMessage) {
    this.writeClipboardText(message.toText())
}

private val ALLOWED_MIME_TYPES = setOf(
    "text/plain", "text/html", "text/css", "text/javascript", "text/csv", "text/xml",
    "application/json", "application/javascript", "application/pdf",
    "application/msword",
    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
    "application/vnd.ms-excel",
    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    "application/vnd.ms-powerpoint",
    "application/vnd.openxmlformats-officedocument.presentationml.presentation",
    "application/epub+zip"
)

private val ALLOWED_FILE_EXTENSIONS = setOf(
    "txt", "md", "csv", "json", "js", "jsx", "mjs", "cjs",
    "html", "css", "vue", "svelte", "xml", "agc",
    "py", "rb", "lua", "sql", "java", "kt", "ts", "tsx",
    "dart", "php", "swift", "go",
    "bat", "cmd", "ps1", "psm1", "sh", "bash", "zsh", "fish",
    "c", "h", "cpp", "cc", "cxx", "hpp", "hh", "hxx",
    "rs", "cs", "markdown", "mdx",
    "toml", "ini", "env", "gradle", "kts", "properties",
    "proto", "graphql", "gql", "yml", "yaml"
)

fun isAllowedFileType(fileName: String, mime: String): Boolean {
    if (mime in ALLOWED_MIME_TYPES || mime.startsWith("text/")) return true
    val extension = fileName.substringAfterLast('.', "").lowercase()
    return extension in ALLOWED_FILE_EXTENSIONS
}

private const val TEXT_SNIFF_BYTES = 8 * 1024

/** Validates a prefix, then reads at most the document limit plus one byte from the same stream. */
internal fun readUnknownTextAttachment(input: InputStream): ByteArray? {
    val buffer = ByteArray(TEXT_SNIFF_BYTES + 1)
    var prefixLength = 0
    while (prefixLength < buffer.size) {
        val count = input.read(buffer, prefixLength, buffer.size - prefixLength)
        if (count == -1) break
        prefixLength += count
    }

    val hasMore = prefixLength > TEXT_SNIFF_BYTES
    val sampleLength = minOf(prefixLength, TEXT_SNIFF_BYTES)
    val charset = if (sampleLength >= 2 && hasUtf16Bom(buffer[0].toInt() and 0xff, buffer[1].toInt() and 0xff)) {
        Charsets.UTF_16
    } else {
        Charsets.UTF_8
    }
    val text = CharBuffer.allocate(sampleLength)
    // A character may straddle the sample boundary. Reject malformed sequences within the sample.
    val decoded = charset.newDecoder().decode(ByteBuffer.wrap(buffer, 0, sampleLength), text, !hasMore)
    if (decoded.isError) return null
    text.flip()
    if (text.any { it.isISOControl() && it !in "\t\n\r\u000C" }) return null

    if (!hasMore) return buffer.copyOf(prefixLength)

    val output = ByteArrayOutputStream().apply { write(buffer, 0, prefixLength) }
    val maxBytes = MAX_DOCUMENT_BYTES.toInt()
    while (true) {
        val count = input.read(buffer, 0, minOf(buffer.size, maxBytes - output.size() + 1))
        if (count == -1) return output.toByteArray()
        if (output.size() + count > maxBytes) return null
        output.write(buffer, 0, count)
    }
}

internal fun hasUtf16Bom(first: Int, second: Int): Boolean =
    (first == 0xfe && second == 0xff) || (first == 0xff && second == 0xfe)
