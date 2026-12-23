package me.rerere.rikkahub.enhancement.context

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.transformers.InputMessageTransformer
import me.rerere.rikkahub.data.ai.transformers.MISSING_OCR_MODEL
import me.rerere.rikkahub.data.ai.transformers.TransformerContext
import kotlin.uuid.Uuid

internal const val HYSTERESIS_FOLD_CHARS_THRESHOLD = 12_000L
internal const val HYSTERESIS_FOLD_MEDIA_THRESHOLD = 2
internal const val HYSTERESIS_FOLD_TURNS_THRESHOLD = 6

internal class SteppedPruningWatermarks(
    private val maxConversations: Int = 64,
    private val charsThreshold: Long = HYSTERESIS_FOLD_CHARS_THRESHOLD,
    private val mediaThreshold: Int = HYSTERESIS_FOLD_MEDIA_THRESHOLD,
    private val turnsThreshold: Int = HYSTERESIS_FOLD_TURNS_THRESHOLD,
    private val persistence: ContextStatePersistence? = null,
) {
    private val watermarks = object : LinkedHashMap<String, Uuid>(maxConversations, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Uuid>?): Boolean =
            size > maxConversations
    }
    private val lock = persistence ?: watermarks

    /**
     * 计算本次实际应当折叠的前缀长度 [0, effectiveCutoff)。
     *
     * 为避免每轮滑动折叠 1 条消息导致刚建立的服务端 KV 缓存被逐轮打穿，
     * 仅当「旧水位线之后、最近两轮之前」的待折叠瞬态内容累积超过阈值时，
     * 才一次性把水位线推进到当前 [cutoff] - 1；否则保持旧水位线不动，前缀维持只增不改。
     */
    fun resolveEffectiveCutoff(
        conversationId: String,
        messages: List<UIMessage>,
        cutoff: Int,
    ): Int = synchronized(lock) {
        if (cutoff <= 0) return@synchronized 0
        val snapshot = persistence?.load(conversationId)
        val existingId = if (snapshot == null) watermarks[conversationId] else snapshot.pruningWatermark
        val existingIndex = existingId
            ?.let { id -> messages.indexOfFirst { it.id == id } }
            ?.takeIf { it in 0 until cutoff }
        val pendingStart = (existingIndex?.plus(1)) ?: 0
        var foldableChars = 0L
        var foldableMedia = 0
        var foldableMessages = 0
        for (i in pendingStart until cutoff) {
            val stats = TransientContextPruner.measureFoldable(messages[i])
            if (stats.hasFoldableContent) {
                foldableMessages++
                foldableChars += stats.chars
                foldableMedia += stats.mediaCount
            }
        }

        val shouldAdvance = foldableChars >= charsThreshold ||
            foldableMedia >= mediaThreshold ||
            foldableMessages >= turnsThreshold

        // 水位线消息离开窗口且本轮未达到推进阈值时，重置水位。
        val nextId = if (shouldAdvance) messages[cutoff - 1].id else existingId.takeIf { existingIndex != null }
        if (nextId != existingId) {
            when {
                snapshot != null -> persistence?.save(conversationId, snapshot.copy(pruningWatermark = nextId))
                nextId != null -> watermarks[conversationId] = nextId
                else -> watermarks.remove(conversationId)
            }
        }
        if (shouldAdvance) cutoff else pendingStart
    }

    fun snapshotCopy(conversationId: String): SteppedPruningWatermarks = synchronized(lock) {
        val copy = SteppedPruningWatermarks(
            maxConversations = 4,
            charsThreshold = charsThreshold,
            mediaThreshold = mediaThreshold,
            turnsThreshold = turnsThreshold,
        )
        val snapshot = persistence?.load(conversationId)
        val id = if (snapshot == null) watermarks[conversationId] else snapshot.pruningWatermark
        if (id != null) copy.watermarks[conversationId] = id
        copy
    }

    fun clear(conversationId: String? = null) {
        synchronized(lock) {
            persistence?.clear(conversationId)
            if (conversationId == null) {
                watermarks.clear()
            } else {
                watermarks.remove(conversationId)
            }
        }
    }
}

object TransientContextPruner : InputMessageTransformer {
    internal val defaultWatermarks = SteppedPruningWatermarks(persistence = ContextStatePersistence.app)

    internal data class FoldableStats(
        val chars: Long,
        val mediaCount: Int,
    ) {
        val hasFoldableContent: Boolean get() = chars > 0L || mediaCount > 0
    }

    override suspend fun transform(ctx: TransformerContext, messages: List<UIMessage>): List<UIMessage> =
        pruneWithHysteresis(
            conversationId = ctx.conversationId?.toString(),
            messages = messages,
            enabled = ctx.settings.enhancementSetting.enableTransientContextPruning,
            model = ctx.model,
            useHysteresis = ctx.settings.enhancementSetting.enablePrefixStabilization,
        )

    fun clear(conversationId: String? = null) = defaultWatermarks.clear(conversationId)

    internal fun snapshotCopy(conversationId: String): SteppedPruningWatermarks =
        defaultWatermarks.snapshotCopy(conversationId)

    /**
     * 在原始上下文消息上一次性计算本步折叠边界消息 ID（含该边界消息及之前全部折叠），
     * 供 Phase A（附件预折叠）与 Phase B（工具结果折叠）共用同一边界，
     * 彻底杜绝同一文档在两阶段被重复计数或连续两轮生成不同占位文本。
     */
    internal fun resolveStepBoundaryMessageId(
        conversationId: String?,
        messages: List<UIMessage>,
        enabled: Boolean,
        model: Model,
        useHysteresis: Boolean = true,
        store: SteppedPruningWatermarks = defaultWatermarks,
    ): Uuid? {
        val cutoff = cutoff(messages, enabled, model) ?: return null
        val effectiveCutoff = if (useHysteresis && conversationId != null) {
            store.resolveEffectiveCutoff(conversationId, messages, cutoff)
        } else {
            cutoff
        }
        return if (effectiveCutoff > 0) messages[effectiveCutoff - 1].id else null
    }

    internal fun foldAttachmentsUpTo(
        messages: List<UIMessage>,
        boundaryMessageId: Uuid?,
    ): List<UIMessage> {
        if (boundaryMessageId == null) return messages
        val boundaryIndex = messages.indexOfFirst { it.id == boundaryMessageId }
        if (boundaryIndex < 0) return messages
        return messages.mapIndexed { index, message ->
            if (index > boundaryIndex) message else foldAttachmentParts(message)
        }
    }

    internal fun pruneUpTo(
        messages: List<UIMessage>,
        boundaryMessageId: Uuid?,
    ): List<UIMessage> {
        if (boundaryMessageId == null) return messages
        val boundaryIndex = messages.indexOfFirst { it.id == boundaryMessageId }
        if (boundaryIndex < 0) return messages
        return messages.mapIndexed { index, message ->
            if (index > boundaryIndex) message else fold(message)
        }
    }

    internal fun pruneWithHysteresis(
        conversationId: String?,
        messages: List<UIMessage>,
        enabled: Boolean,
        model: Model,
        useHysteresis: Boolean = true,
        store: SteppedPruningWatermarks = defaultWatermarks,
    ): List<UIMessage> {
        val boundaryId = resolveStepBoundaryMessageId(conversationId, messages, enabled, model, useHysteresis, store)
        return pruneUpTo(messages, boundaryId)
    }

    internal fun foldAttachmentsWithHysteresis(
        conversationId: String?,
        messages: List<UIMessage>,
        enabled: Boolean,
        model: Model,
        useHysteresis: Boolean = true,
        store: SteppedPruningWatermarks = defaultWatermarks,
    ): List<UIMessage> {
        val boundaryId = resolveStepBoundaryMessageId(conversationId, messages, enabled, model, useHysteresis, store)
        return foldAttachmentsUpTo(messages, boundaryId)
    }

    internal fun prune(messages: List<UIMessage>, enabled: Boolean, model: Model): List<UIMessage> {
        val cutoff = cutoff(messages, enabled, model) ?: return messages
        return messages.mapIndexed { index, message ->
            if (index >= cutoff) message else fold(message)
        }
    }

    internal fun foldAttachments(messages: List<UIMessage>, enabled: Boolean, model: Model): List<UIMessage> {
        val cutoff = cutoff(messages, enabled, model) ?: return messages
        return messages.mapIndexed { index, message ->
            if (index >= cutoff) message else foldAttachmentParts(message)
        }
    }

    internal fun measureFoldable(message: UIMessage): FoldableStats {
        var chars = 0L
        var media = 0
        val hasRawDocument = message.parts.any { it is UIMessagePart.Document }
        val hasRawImage = message.parts.any { it is UIMessagePart.Image }
        for (part in message.parts) {
            when (part) {
                is UIMessagePart.Document -> {
                    media++
                    chars += cachedDocumentChars(part.url, part.mime)
                }

                is UIMessagePart.Image -> media++
                is UIMessagePart.Text -> {
                    val trimmed = part.text.trimStart()
                    when {
                        trimmed.startsWith("<UploadFile name=\"") && part.text.length > 4_000 -> {
                            if (!hasRawDocument) {
                                chars += part.text.length
                                media++
                            }
                        }

                        trimmed.startsWith("<image_file_ocr>") || trimmed == MISSING_OCR_MODEL -> {
                            chars += part.text.length
                            if (!hasRawImage) media++
                        }
                    }
                }

                is UIMessagePart.Tool -> {
                    val toolChars = part.output.filterIsInstance<UIMessagePart.Text>().sumOf { it.text.length.toLong() }
                    val hasImage = part.output.any { it is UIMessagePart.Image }
                    if (toolChars > 1_500 || hasImage) {
                        chars += toolChars
                        if (hasImage) media++
                    }
                }

                else -> Unit
            }
        }
        return FoldableStats(chars, media)
    }

    private fun cutoff(messages: List<UIMessage>, enabled: Boolean, model: Model): Int? {
        if (!enabled || ModelAbility.TOOL !in model.abilities) return null
        return messages.indices.reversed().asSequence()
            .filter {
                val message = messages[it]
                message.role == MessageRole.USER && !message.isSynthetic && !message.isContextCheckpoint
            }
            .drop(1).firstOrNull()
    }

    private fun foldAttachmentParts(message: UIMessage): UIMessage {
        val suffix = suffix(message)
        val parts = message.parts.map { part ->
            when (part) {
                is UIMessagePart.Document -> UIMessagePart.Text(
                    "[已折叠历史上传文档: ${part.fileName}$suffix",
                    metadata = preserveTurnPositionMetadata(part.metadata),
                )
                is UIMessagePart.Image -> UIMessagePart.Text(
                    "[已折叠历史媒体附件$suffix",
                    metadata = preserveTurnPositionMetadata(part.metadata),
                )
                else -> part
            }
        }
        return if (parts == message.parts) message else message.copy(parts = parts)
    }

    private fun preserveTurnPositionMetadata(metadata: kotlinx.serialization.json.JsonObject?) =
        metadata?.filterKeys { it == "google_response_id" || it == "google_part_index" }
            ?.takeIf { it.isNotEmpty() }
            ?.let { kotlinx.serialization.json.JsonObject(it) }

    private fun suffix(message: UIMessage): String =
        " | messageId=${message.id} | 如需原文请调用 $READ_HISTORY_MESSAGE_TOOL_NAME；图片可用 mediaOffset 分页]"

    private fun fold(original: UIMessage): UIMessage {
        val message = foldAttachmentParts(original)
        val suffix = suffix(message)
        val media = UIMessagePart.Text("[已折叠历史媒体附件$suffix")
        val parts = message.parts.map { part ->
            when (part) {
                is UIMessagePart.Text -> {
                    val text = part.text.trimStart()
                    when {
                        text.startsWith("<UploadFile name=\"") && part.text.length > 4_000 -> {
                            val name = text.substringAfter("<UploadFile name=\"").substringBefore('"')
                            UIMessagePart.Text("[已折叠历史上传文档: $name (${part.text.length} 字)$suffix")
                        }

                        text.startsWith("<image_file_ocr>") || text == MISSING_OCR_MODEL -> media
                        else -> part
                    }
                }

                is UIMessagePart.Tool -> foldTool(part, suffix)
                else -> part
            }
        }
        return if (parts == message.parts) message else message.copy(parts = parts)
    }

    private fun foldTool(part: UIMessagePart.Tool, suffix: String): UIMessagePart.Tool {
        val chars = part.output.filterIsInstance<UIMessagePart.Text>().sumOf { it.text.length.toLong() }
        if (chars <= 1_500 && part.output.none { it is UIMessagePart.Image }) return part
        val input = part.inputAsJson() as? JsonObject
        val hint = listOf("query", "keywords", "url").firstNotNullOfOrNull { key ->
            (input?.get(key) as? JsonPrimitive)?.contentOrNull?.take(120)?.takeIf { it.isNotBlank() }
        }?.let { "，$it" }.orEmpty()
        val text = "[已折叠历史工具结果(${part.toolName}, 原长 $chars 字$hint)$suffix"
        return part.copy(output = listOf(UIMessagePart.Text(text)) + part.output.filterNot {
            it is UIMessagePart.Text || it is UIMessagePart.Image
        })
    }
}
