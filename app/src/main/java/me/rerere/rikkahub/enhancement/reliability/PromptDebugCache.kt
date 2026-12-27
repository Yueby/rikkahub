package me.rerere.rikkahub.enhancement.reliability

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import me.rerere.ai.core.MessageRole
import me.rerere.ai.provider.ToolDeclarationMetrics
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.enhancement.context.maskInlineBinary
import me.rerere.rikkahub.enhancement.settingsagent.redactToolArguments
import kotlin.math.ceil
import kotlin.time.Clock
import kotlin.time.Instant

data class PromptMessageSnapshot(
    val role: String,
    val preview: String,
    val fullText: String,
    val charCount: Int,
    val estimatedTokens: Int,
)

data class PromptDebugSnapshot(
    val conversationId: String,
    val modelId: String,
    val timestamp: Instant,
    val messages: List<PromptMessageSnapshot>,
)

enum class PrefixDivergenceKind { FIRST_REQUEST, APPEND_ONLY, PREFIX_APPENDED, CONTENT_CHANGED, INSERTED_OR_REMOVED }

data class DiagnosedMessage(
    val index: Int,
    val message: PromptMessageSnapshot,
    val matchesPrefix: Boolean,
)

data class PromptTokenBreakdown(
    val systemTokens: Int,
    val memoryTokens: Int,
    val documentTokens: Int,
    val toolTokens: Int,
    val historyTokens: Int,
    val lorebookTokens: Int = 0,
    val extensionTokens: Int = 0,
) {
    val totalTokens: Int
        get() = systemTokens + memoryTokens + lorebookTokens + extensionTokens + documentTokens + toolTokens +
            historyTokens
}

data class PromptCacheTrendPoint(
    val recordedAt: Instant,
    val modelId: String,
    val hitRatePercent: Int,
    val estimatedPrefixTokens: Int,
    val estimatedTotalTokens: Int,
    val divergenceKind: PrefixDivergenceKind,
)

data class PromptCacheDiagnosis(
    val conversationId: String,
    val modelId: String,
    val recordedAt: Instant,
    val currentCount: Int,
    val previousCount: Int,
    val commonPrefixMessages: Int,
    val estimatedPrefixTokens: Int,
    val estimatedTotalTokens: Int,
    val hitRatePercent: Int,
    val divergenceKind: PrefixDivergenceKind,
    val divergenceIndex: Int?,
    val divergenceSummary: String,
    val beforeSnippet: String?,
    val afterSnippet: String?,
    val messages: List<DiagnosedMessage>,
    val tokenBreakdown: PromptTokenBreakdown,
    val trend: List<PromptCacheTrendPoint>,
    val cumulativeSavedTokens: Long,
    val toolDeclarations: ToolDeclarationMetrics? = null,
)

object PromptDebugCache {
    private const val MAX_MESSAGE_CHARS = 16_000
    private const val MAX_SNAPSHOT_CHARS = 128_000
    private const val MAX_HISTORY_ROUNDS = 12
    private const val TRUNCATED = "… [truncated]"

    private data class RecordedPrompt(
        val snapshot: PromptDebugSnapshot,
        val fingerprints: List<List<List<Int>>>,
        val tokenBreakdown: PromptTokenBreakdown,
        val toolsFingerprint: String = "",
    )
    private data class Entry(val current: RecordedPrompt, val diagnosis: PromptCacheDiagnosis, val requestId: Any)

    private val entries = object : LinkedHashMap<String, Entry>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 8
    }
    private var generation = 0L

    internal fun generation(): Long = synchronized(entries) { generation }

    internal fun record(
        conversationId: String,
        modelId: String,
        messages: List<UIMessage>,
        expectedGeneration: Long = generation(),
        enabled: () -> Boolean = { true },
        toolsFingerprint: String = "",
    ): ((ToolDeclarationMetrics) -> Unit)? {
        val fingerprints = messages.map { message -> message.parts.map { it.fingerprint() } }
        var remaining = MAX_SNAPSHOT_CHARS
        val snapshots = messages.map { message ->
            val text = maskInlineBinary(message.parts.joinToString("\n") { it.debugText() })
            val limit = minOf(MAX_MESSAGE_CHARS, remaining)
            val retained = when {
                text.length <= limit -> text
                limit < TRUNCATED.length -> ""
                else -> text.take(limit - TRUNCATED.length) + TRUNCATED
            }
            remaining -= retained.length
            val preview = retained.take(minOf(160, remaining))
            remaining -= preview.length
            PromptMessageSnapshot(message.role.name, preview, retained, text.length, estimateTokens(text))
        }
        val tokenBreakdown = breakdown(messages, snapshots)
        val requestId = Any()
        synchronized(entries) {
            if (generation != expectedGeneration || !enabled()) return null
            val snapshot = PromptDebugSnapshot(conversationId, modelId, Clock.System.now(), snapshots)
            val current = RecordedPrompt(snapshot, fingerprints, tokenBreakdown, toolsFingerprint)
            val previous = entries[conversationId]
            entries[conversationId] = Entry(current, compare(current, previous), requestId)
        }
        // A delayed provider or retry must only update the snapshot it recorded.
        return { metrics ->
            synchronized(entries) {
                val entry = entries[conversationId]
                if (entry != null && entry.requestId === requestId && enabled()) {
                    entries[conversationId] = entry.copy(diagnosis = entry.diagnosis.copy(toolDeclarations = metrics))
                }
            }
        }
    }

    fun clear(conversationId: String? = null) {
        synchronized(entries) {
            if (conversationId == null) {
                generation++
                entries.clear()
            } else {
                entries.remove(conversationId)
            }
        }
    }

    fun diagnose(conversationId: String): PromptCacheDiagnosis? =
        synchronized(entries) { entries[conversationId]?.diagnosis }

    private fun compare(prompt: RecordedPrompt, previousEntry: Entry?): PromptCacheDiagnosis {
        val current = prompt.snapshot
        val previousPrompt = previousEntry?.current
        val previous = previousPrompt?.snapshot
        val old = previous?.messages.orEmpty()
        val new = current.messages
        val sameModel = previous?.modelId == current.modelId
        val sameTools = previousPrompt == null || previousPrompt.toolsFingerprint == prompt.toolsFingerprint
        val limit = minOf(old.size, new.size)
        val prefix = if (sameModel && sameTools) {
            val previousFingerprints = checkNotNull(previousPrompt).fingerprints
            (0 until limit).firstOrNull {
                old[it] != new[it] || previousFingerprints[it] != prompt.fingerprints[it]
            } ?: limit
        } else {
            0
        }
        val before = old.getOrNull(prefix)
        val after = new.getOrNull(prefix)
        val beforeTruncated = before != null && before.fullText.length < before.charCount
        val beforeFingerprints = previousPrompt?.fingerprints?.getOrNull(prefix).orEmpty()
        val afterFingerprints = prompt.fingerprints.getOrNull(prefix).orEmpty()
        val beforeText = before?.fullText.orEmpty()
        val afterText = after?.fullText.orEmpty()
        val retainedBefore = if (beforeTruncated) beforeText.removeSuffix(TRUNCATED) else beforeText
        val retainedAfter = if (after != null && after.fullText.length < after.charCount) {
            afterText.removeSuffix(TRUNCATED)
        } else {
            afterText
        }
        val retainedPrefixLength = minOf(retainedBefore.length, retainedAfter.length)
        val appendedParts = beforeFingerprints.size < afterFingerprints.size &&
            afterFingerprints.take(beforeFingerprints.size) == beforeFingerprints &&
            retainedAfter.regionMatches(0, retainedBefore, 0, retainedPrefixLength)
        val textType = UIMessagePart.Text::class.java.hashCode()
        val trailingTextGrew = !beforeTruncated &&
            beforeFingerprints.size == afterFingerprints.size &&
            beforeFingerprints.lastOrNull()?.firstOrNull() == textType &&
            afterFingerprints.lastOrNull()?.firstOrNull() == textType &&
            beforeFingerprints.dropLast(1) == afterFingerprints.dropLast(1) &&
            retainedAfter.startsWith(beforeText)
        val kind = when {
            previous == null -> PrefixDivergenceKind.FIRST_REQUEST
            !sameModel || !sameTools -> PrefixDivergenceKind.CONTENT_CHANGED
            prefix == old.size -> PrefixDivergenceKind.APPEND_ONLY
            before != null && after != null && before.role == after.role && after.charCount > before.charCount &&
                (appendedParts || trailingTextGrew) ->
                PrefixDivergenceKind.PREFIX_APPENDED
            old.size != new.size && (after == null ||
                new.drop(prefix + 1).contains(before) || old.drop(prefix + 1).contains(after)) ->
                PrefixDivergenceKind.INSERTED_OR_REMOVED
            else -> PrefixDivergenceKind.CONTENT_CHANGED
        }
        val changedAt = if (sameModel && sameTools && before?.role == after?.role) {
            (0 until minOf(beforeText.length, afterText.length)).firstOrNull { beforeText[it] != afterText[it] }
                ?: minOf(beforeText.length, afterText.length)
        } else {
            0
        }
        val snippetStart = (changedAt - 40).coerceAtLeast(0)
        val prefixTokens = new.take(prefix).sumOf { it.estimatedTokens } +
            if (kind == PrefixDivergenceKind.PREFIX_APPENDED) (before?.estimatedTokens ?: 0) else 0
        val previousTokens = old.sumOf { it.estimatedTokens }
        val totalTokens = prompt.tokenBreakdown.totalTokens
        val hitRate = if (previousTokens == 0) {
            if (kind == PrefixDivergenceKind.APPEND_ONLY) 100 else 0
        } else {
            (prefixTokens.toLong() * 100 / previousTokens).toInt()
        }
        val point = PromptCacheTrendPoint(current.timestamp, current.modelId, hitRate, prefixTokens, totalTokens, kind)
        val divergenceIndex = prefix.takeUnless {
            kind == PrefixDivergenceKind.FIRST_REQUEST || kind == PrefixDivergenceKind.APPEND_ONLY
        }
        val showSnippets = sameModel && sameTools && divergenceIndex != null &&
            !(kind == PrefixDivergenceKind.PREFIX_APPENDED && beforeTruncated)
        return PromptCacheDiagnosis(
            conversationId = current.conversationId,
            modelId = current.modelId,
            recordedAt = current.timestamp,
            currentCount = new.size,
            previousCount = old.size,
            commonPrefixMessages = prefix,
            estimatedPrefixTokens = prefixTokens,
            estimatedTotalTokens = totalTokens,
            hitRatePercent = hitRate,
            divergenceKind = kind,
            divergenceIndex = divergenceIndex,
            divergenceSummary = when (kind) {
                PrefixDivergenceKind.FIRST_REQUEST -> "首轮请求，已记录基准前缀"
                PrefixDivergenceKind.APPEND_ONLY -> "上一轮请求作为完整前缀命中"
                PrefixDivergenceKind.PREFIX_APPENDED -> if (beforeTruncated) {
                    "第 ${prefix + 1} 条消息在原前缀（${before?.charCount} 字）后追加了新内容"
                } else {
                    "第 ${prefix + 1} 条消息从第 $changedAt 字起尾部追加"
                }
                PrefixDivergenceKind.CONTENT_CHANGED -> when {
                    !sameModel -> "切换了模型，前缀缓存重新计算"
                    !sameTools -> "工具定义发生变化，前缀缓存重新计算"
                    else -> "第 ${prefix + 1} 条消息在第 $changedAt 字处发生内容变化"
                }
                PrefixDivergenceKind.INSERTED_OR_REMOVED -> "第 ${prefix + 1} 条位置发生消息增删"
            },
            beforeSnippet = beforeText.drop(snippetStart).take(120).takeIf { showSnippets && before != null },
            afterSnippet = afterText.drop(snippetStart).take(120).takeIf { showSnippets && after != null },
            messages = new.mapIndexed { index, message -> DiagnosedMessage(index, message, index < prefix) },
            tokenBreakdown = prompt.tokenBreakdown,
            trend = (previousEntry?.diagnosis?.trend.orEmpty() + point).takeLast(MAX_HISTORY_ROUNDS),
            cumulativeSavedTokens = (previousEntry?.diagnosis?.cumulativeSavedTokens ?: 0L) + prefixTokens,
        )
    }

    private val attributedBlock = Regex(
        """<(memory_system|memory_format|memory_pre_recall|lorebook_context|extension_context|UploadFile|image_file_ocr)\b[^>]*>.*?</\1>""",
        RegexOption.DOT_MATCHES_ALL,
    )

    private enum class TokenCategory { SYSTEM, MEMORY, LOREBOOK, EXTENSION, DOCUMENT, TOOL, HISTORY }

    private fun breakdown(
        messages: List<UIMessage>,
        snapshots: List<PromptMessageSnapshot>,
    ): PromptTokenBreakdown {
        val totals = IntArray(TokenCategory.entries.size)
        for ((index, message) in messages.withIndex()) {
            val weights = DoubleArray(totals.size)
            val ordinaryCategory = if (message.role ==
                MessageRole.SYSTEM) {
                TokenCategory.SYSTEM
            } else {
                TokenCategory.HISTORY
            }
            for (part in message.parts) {
                val text = maskInlineBinary(part.debugText())
                when (part) {
                    is UIMessagePart.Tool, is UIMessagePart.ServerTool -> weights[TokenCategory.TOOL.ordinal] +=
                        tokenWeight(text)
                    is UIMessagePart.Document, is UIMessagePart.Image,
                    is UIMessagePart.Video, is UIMessagePart.Audio -> weights[TokenCategory.DOCUMENT.ordinal] +=
                        tokenWeight(text)
                    is UIMessagePart.Reasoning -> weights[TokenCategory.HISTORY.ordinal] += tokenWeight(text)
                    is UIMessagePart.Text -> {
                        var start = 0
                        var ordinary = 0.0
                        for (match in attributedBlock.findAll(text)) {
                            ordinary += tokenWeight(text.substring(start, match.range.first))
                            val category = when (match.groupValues[1]) {
                                "memory_system", "memory_format", "memory_pre_recall" -> TokenCategory.MEMORY
                                "lorebook_context" -> TokenCategory.LOREBOOK
                                "extension_context" -> TokenCategory.EXTENSION
                                else -> TokenCategory.DOCUMENT
                            }
                            weights[category.ordinal] += tokenWeight(match.value)
                            start = match.range.last + 1
                        }
                        ordinary += tokenWeight(text.substring(start))
                        weights[ordinaryCategory.ordinal] += ordinary
                    }
                    else -> Unit
                }
            }
            val estimatedTokens = snapshots[index].estimatedTokens
            val totalWeight = weights.sum()
            val dominant = if (totalWeight == 0.0) ordinaryCategory.ordinal else weights.indices.maxBy { weights[it] }
            var allocated = 0
            for (category in weights.indices) {
                val tokens = if (totalWeight == 0.0) 0 else (weights[category] / totalWeight * estimatedTokens).toInt()
                totals[category] += tokens
                allocated += tokens
            }
            totals[dominant] += estimatedTokens - allocated
        }
        return PromptTokenBreakdown(
            systemTokens = totals[TokenCategory.SYSTEM.ordinal],
            memoryTokens = totals[TokenCategory.MEMORY.ordinal],
            lorebookTokens = totals[TokenCategory.LOREBOOK.ordinal],
            extensionTokens = totals[TokenCategory.EXTENSION.ordinal],
            documentTokens = totals[TokenCategory.DOCUMENT.ordinal],
            toolTokens = totals[TokenCategory.TOOL.ordinal],
            historyTokens = totals[TokenCategory.HISTORY.ordinal],
        )
    }

    // The snapshot redacts binary content. Fingerprints still let replacements break the prefix.
    private fun UIMessagePart.fingerprint(): List<Int> = listOf(javaClass.hashCode()) + when (this) {
        is UIMessagePart.Image -> listOf(url.hashCode())
        is UIMessagePart.Video -> listOf(url.hashCode())
        is UIMessagePart.Audio -> listOf(url.hashCode())
        is UIMessagePart.Document -> listOf(url.hashCode(), mime.hashCode(), fileName.hashCode())
        is UIMessagePart.Tool -> listOf(toolName.hashCode(), toolCallId.hashCode(), input.hashCode()) +
            output.map { it.fingerprint().hashCode() }
        is UIMessagePart.ServerTool -> listOf(
            toolName.hashCode(),
            toolCallId.hashCode(),
            input.hashCode(),
            output.hashCode()
        )
        else -> listOf(debugText().hashCode())
    }

    private fun estimateTokens(text: String): Int = ceil(tokenWeight(text)).toInt()

    private fun tokenWeight(text: String): Double {
        val cjk = text.codePoints().filter {
            when (Character.UnicodeScript.of(it)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
                else -> false
            }
        }.count()
        return cjk / 1.5 + (text.codePointCount(0, text.length) - cjk) / 4.0
    }

    private fun UIMessagePart.debugText(): String = when (this) {
        is UIMessagePart.Text -> text
        is UIMessagePart.Reasoning -> reasoning
        is UIMessagePart.Image -> "[image]"
        is UIMessagePart.Video, is UIMessagePart.Audio -> "[binary]"
        is UIMessagePart.Document -> "[document: $fileName]"
        is UIMessagePart.Tool -> {
            val args = runCatching { Json.parseToJsonElement(input) }.getOrNull()
            val safeInput = args?.let { safeToolArguments(toolName, it) } ?: "[unavailable]"
            "[$toolName:$toolCallId] $safeInput\n" + output.joinToString("\n") { it.debugText() }
        }
        is UIMessagePart.ServerTool -> "[$toolName:$toolCallId] ${input?.let {
            safeToolArguments(
                toolName,
                it
            )
        }}\n$output"
        else -> ""
    }

    private fun safeToolArguments(toolName: String, input: JsonElement): String =
        redactToolArguments(toolName, input).toString()
}
