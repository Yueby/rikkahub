package me.rerere.rikkahub.ui.hooks

import android.net.Uri
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.focus.FocusRequester
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.normalizedQuote
import me.rerere.rikkahub.data.ai.transformers.quotedText
import me.rerere.rikkahub.data.ai.transformers.withQuotedText
import me.rerere.rikkahub.data.model.ChatDraft
import kotlin.uuid.Uuid

class ChatInputState {
    val textContent = TextFieldState()
    var messageContent by mutableStateOf(listOf<UIMessagePart>())
    var editingMessage by mutableStateOf<Uuid?>(null)
        private set
    private var draftVersion = 0
    private var pendingAttachmentImports by mutableIntStateOf(0)
    val isImportingAttachments: Boolean get() = pendingAttachmentImports > 0

    /** 新引用拼进 Markdown 正文，旧消息的引用仍保留在元数据中。输入框只显示一条。 */
    private var markdownQuote by mutableStateOf<String?>(null)
    var quotedText by mutableStateOf<String?>(null)
    val quote: String? get() = markdownQuote ?: quotedText

    /** 聊天页输入框的焦点 */
    val focusRequester = FocusRequester()

    /** 编辑中的消息允许改思考内容时不为 null，见 [setContents] */
    var editingReasoning by mutableStateOf<TextFieldState?>(null)
        private set
    private var editingParts by mutableStateOf<List<UIMessagePart>?>(null)
    private var editingAttachmentUrls: Set<String> = emptySet()

    fun clearInput() {
        resetAttachmentImports()
        textContent.setTextAndPlaceCursorAtEnd("")
        messageContent = emptyList()
        clearQuote()
        editingMessage = null
        editingReasoning = null
        editingParts = null
        editingAttachmentUrls = emptySet()
    }

    fun isEditing() = editingMessage != null

    fun beginEditing(messageId: Uuid, contents: List<UIMessagePart>) {
        editingMessage = messageId
        setContents(contents)
    }

    fun quoteText(text: String) {
        quotedText = null
        markdownQuote = text.trim().ifEmpty { null }
    }

    fun clearQuote() {
        markdownQuote = null
        quotedText = null
    }

    /** 退出编辑，保留输入的文字和新加的附件；原消息的附件仍归原消息 */
    fun exitEditing() {
        if (isEditing()) resetAttachmentImports()
        val original = editingParts.orEmpty()
        messageContent = messageContent.filter { it !in original }
        editingMessage = null
        editingReasoning = null
        editingParts = null
        editingAttachmentUrls = emptySet()
    }

    fun toDraft(): ChatDraft = ChatDraft(
        text = textContent.text.toString(),
        parts = messageContent,
        editingMessageId = editingMessage,
        editingParts = editingParts.takeIf { editingMessage != null },
        editingReasoning = editingReasoning?.text?.toString(),
        quotedText = quotedText,
        quote = markdownQuote,
    )

    fun restoreDraft(draft: ChatDraft) {
        resetAttachmentImports()
        textContent.setTextAndPlaceCursorAtEnd(draft.text)
        messageContent = draft.parts
        markdownQuote = draft.quote?.takeIf { it.isNotBlank() }
        quotedText = draft.quotedText?.takeIf { markdownQuote == null }?.normalizedQuote()
        editingMessage = draft.editingMessageId
        editingParts = draft.editingParts
        editingAttachmentUrls = draft.editingParts.orEmpty().mapNotNull { it.attachmentUrlOrNull() }.toSet()
        editingReasoning = draft.editingReasoning?.let { TextFieldState(it) }
    }

    fun setMessageText(text: String) {
        textContent.setTextAndPlaceCursorAtEnd(text)
    }

    // 追加到已有文本之后；已有内容且不以换行结尾时自动补一个换行
    fun appendText(content: String) {
        val current = textContent.text.toString()
        val text = when {
            current.isBlank() -> content
            current.endsWith('\n') -> current + content
            else -> current + "\n" + content
        }
        textContent.setTextAndPlaceCursorAtEnd(text)
    }

    fun setContents(contents: List<UIMessagePart>) {
        resetAttachmentImports()
        quotedText = contents.filterIsInstance<UIMessagePart.Text>().firstNotNullOfOrNull { it.quotedText() }
        val lastTextIndex = contents.indexOfLast { it is UIMessagePart.Text }
        val text = if (lastTextIndex >= 0) {
            (contents[lastTextIndex] as UIMessagePart.Text).text
        } else {
            ""
        }
        textContent.setTextAndPlaceCursorAtEnd(text)
        markdownQuote = null
        val reasoning = contents.editableReasoningOrNull()
        editingReasoning = reasoning?.let { TextFieldState(it.reasoning) }
        messageContent =
            contents.filter { it !is UIMessagePart.Text && (reasoning == null || it !is UIMessagePart.Reasoning) }
        editingParts = contents
        editingAttachmentUrls = contents.mapNotNull { it.attachmentUrlOrNull() }.toSet()
    }

    fun getContents(): List<UIMessagePart> {
        // 只有引用、没写别的内容不算一条消息
        val quoteBlock = markdownQuote?.takeUnless { isEmpty() }?.toMarkdownQuote()
        val text = listOfNotNull(quoteBlock, textContent.text.toString().ifBlank { null }).joinToString("\n\n")
        if (isEditing()) {
            val originalParts = editingParts
            if (originalParts != null) {
                val editedTextIndex = originalParts.indexOfLast { it is UIMessagePart.Text }
                val remainingAttachments = messageContent.toMutableList()
                val merged = mutableListOf<UIMessagePart>()

                originalParts.forEachIndexed { index, part ->
                    when {
                        index == editedTextIndex -> {
                            if (text.isNotBlank()) {
                                merged.add((part as UIMessagePart.Text).copy(text = text))
                            }
                        }

                        part is UIMessagePart.Text -> {
                            if (part.text.isNotBlank()) {
                                merged.add(part)
                            }
                        }

                        part is UIMessagePart.Reasoning && editingReasoning != null -> {
                            val reasoning = editingReasoning!!.text.toString()
                            if (reasoning.isNotBlank()) {
                                merged.add(part.copy(reasoning = reasoning))
                            }
                        }

                        else -> {
                            val currentIndex = remainingAttachments.indexOf(part)
                            if (currentIndex >= 0) {
                                merged.add(remainingAttachments.removeAt(currentIndex))
                            }
                        }
                    }
                }
                if (editedTextIndex < 0 && text.isNotBlank()) {
                    merged.add(0, UIMessagePart.Text(text))
                }
                // Newly added attachments are appended in insertion order.
                merged.addAll(remainingAttachments)
                return merged.withQuotedText(quotedText)
            }
        }
        val parts = if (text.isBlank()) messageContent else listOf(UIMessagePart.Text(text)) + messageContent
        return parts.withQuotedText(quotedText)
    }

    fun isEmpty(): Boolean {
        return textContent.text.isBlank() && messageContent.isEmpty()
    }

    internal suspend fun importAttachments(
        discard: suspend (List<UIMessagePart>) -> Unit,
        load: suspend () -> List<UIMessagePart>,
    ) {
        val version = draftVersion
        pendingAttachmentImports++
        try {
            val parts = load()
            if (version == draftVersion) {
                messageContent = messageContent + parts
            } else {
                discard(parts)
            }
        } finally {
            if (version == draftVersion) pendingAttachmentImports--
        }
    }

    private fun resetAttachmentImports() {
        draftVersion++
        pendingAttachmentImports = 0
    }

    fun addImages(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Image(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addVideos(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Video(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addAudios(uris: List<Uri>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach { uri ->
            newMessage.add(UIMessagePart.Audio(uri.toString()))
        }
        messageContent = newMessage
    }

    fun addFiles(uris: List<UIMessagePart.Document>) {
        val newMessage = messageContent.toMutableList()
        uris.forEach {
            newMessage.add(it)
        }
        messageContent = newMessage
    }

    /**
     * 仅删除当前输入组件临时新增的本地文件。
     * 编辑历史消息时，原有附件不在这里删除，由会话层统一做差异清理。
     */
    fun shouldDeleteFileOnRemove(part: UIMessagePart): Boolean {
        val url = part.attachmentUrlOrNull() ?: return false
        if (!url.startsWith("file:")) return false
        return !isEditing() || url !in editingAttachmentUrls
    }

    /**
     * 只有一段思考加正文的消息才允许改思考内容。
     * 带 metadata 的思考（Claude/Gemini 签名、OpenAI 加密内容等）回传时要和原文对得上，改了会失效或被拒，不允许编辑。
     */
    private fun List<UIMessagePart>.editableReasoningOrNull(): UIMessagePart.Reasoning? {
        if (!all { it is UIMessagePart.Text || it is UIMessagePart.Reasoning }) return null
        val reasoning = filterIsInstance<UIMessagePart.Reasoning>().singleOrNull() ?: return null
        return reasoning.takeIf { it.metadata.isNullOrEmpty() }
    }

    private fun String.toMarkdownQuote(): String =
        lines().joinToString("\n") { if (it.isBlank()) ">" else "> $it" }

    private fun UIMessagePart.attachmentUrlOrNull(): String? {
        return when (this) {
            is UIMessagePart.Image -> this.url
            is UIMessagePart.Video -> this.url
            is UIMessagePart.Audio -> this.url
            is UIMessagePart.Document -> this.url
            else -> null
        }
    }
}
