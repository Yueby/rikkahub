package me.rerere.ai.provider.stream

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.StreamChunk
import me.rerere.ai.util.HttpException
import me.rerere.ai.util.json
import java.util.concurrent.ConcurrentHashMap

/** 只对自动添加的可选字段降级。用户显式设置的字段原样保留，已开始输出时绝不重放。 */
internal class ToolArgumentStreaming(field: String) {
    private val unsupported = ConcurrentHashMap.newKeySet<String>()
    private val fieldName: Regex
    private val rejection: Regex

    init {
        // 兼容 snake_case 和 camelCase。拒绝原因必须紧邻字段名或字段路径。
        val option = field.split(Regex("_|(?=[A-Z])")).joinToString("_?") { Regex.escape(it) }
        fieldName = Regex(option, RegexOption.IGNORE_CASE)
        val extra = "extra inputs are not permitted|extra_?forbidden"
        val unknown = "(?:unknown|unrecognized|unsupported|unexpected)(?: (?:field|name|parameter|argument|property))?"
        val before = """\b(?:$unknown|cannot find field|$extra)\b\s*:?\s*["'`]?(?:[\w\[\]]+\.)*\b$option\b"""
        val after = """\b$option\b["'`]?\s*:?\s*(?:is\s+)?(?:not supported|not allowed|not permitted|unsupported|$extra)\b"""
        rejection = Regex("$before|$after", RegexOption.IGNORE_CASE)
    }

    fun stream(
        endpoint: String,
        body: () -> JsonObject,
        enable: (JsonObject) -> JsonObject,
        request: (JsonObject) -> Flow<StreamChunk>,
    ): Flow<StreamChunk> = flow {
        val original = body()
        val enhanced = if (endpoint in unsupported) original else enable(original)
        var emitted = false
        request(enhanced).onEach { emitted = true }.catch { error ->
            if (emitted || enhanced === original || !isUnsupportedField(error)) throw error
            emitAll(request(original))
            unsupported.add(endpoint)
        }.collect { emit(it) }
    }.flowOn(Dispatchers.IO)

    private fun isUnsupportedField(error: Throwable): Boolean {
        if (error !is HttpException || error.statusCode !in listOf(400, 422)) return false
        val message = error.message.orEmpty().trim()
        if (!message.startsWith('{')) return rejection.containsMatchIn(message)

        // Pydantic 的校验错误还会回显整个 input，只检查出错字段的 loc。
        val detail = runCatching { json.parseToJsonElement(message) as? JsonObject }.getOrNull() ?: return false
        val location = detail["loc"] as? JsonArray ?: return false
        val name = location.lastOrNull() as? JsonPrimitive ?: return false
        return fieldName.matches(name.content) &&
            ((detail["type"] as? JsonPrimitive)?.content == "extra_forbidden" ||
                (detail["msg"] as? JsonPrimitive)?.content == "Extra inputs are not permitted")
    }
}
