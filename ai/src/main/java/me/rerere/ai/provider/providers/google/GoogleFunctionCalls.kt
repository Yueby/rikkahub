package me.rerere.ai.provider.providers.google

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.ui.UIMessagePart
import me.rerere.common.http.stringOrNull

/** Gemini 的后续片段可省略名称和 ID。无法唯一匹配时丢弃候选调用，避免把参数交给错误的工具。 */
internal class GoogleFunctionCalls(private val responseId: String) {
    private enum class Phase { NAME_ONLY, RECEIVING, COMPLETE, INVALID }

    private class Call(val id: String, val name: String) {
        val arguments = PartialArguments()
        var phase = Phase.NAME_ONLY
        var input = ""
    }

    private var sequence = 0
    private val calls = linkedMapOf<String, Call>()

    // 旧式无参调用可以只有名称。流结束前仍允许补签名、参数或进入分片接收状态。
    fun completedIds(): List<String> = calls.values.filter {
        it.phase == Phase.NAME_ONLY || it.phase == Phase.COMPLETE
    }.map { it.id }

    fun append(frame: JsonObject, metadata: JsonObject): UIMessagePart.Tool? {
        fun identifier(key: String) = (frame[key] as? JsonPrimitive)
            ?.takeIf { it.isString && it.content.isNotBlank() }?.content
        val id = identifier("id")
        val name = identifier("name")
        // 协议允许省略标识，但畸形标识不能作为匿名续帧，也不能让残缺调用在下一帧被提交。
        if (("id" in frame && id == null) || ("name" in frame && name == null)) {
            if (id != null) {
                calls[id]?.phase = Phase.INVALID
            } else {
                calls.values.filter { it.phase == Phase.NAME_ONLY || it.phase == Phase.RECEIVING }
                    .forEach { it.phase = Phase.INVALID }
            }
            return null
        }
        val previous = if (id != null) {
            calls[id]
        } else {
            // 旧式协议中每个带名称的完整 part 都是单独调用，首个同名调用可能恰好没有参数。
            val legacyCall = name != null && "partialArgs" !in frame && "willContinue" !in frame
            val candidates = calls.values.filter {
                (it.phase == Phase.RECEIVING || it.phase == Phase.NAME_ONLY && !legacyCall) &&
                    (name == null || name == it.name)
            }
            if (candidates.size > 1) {
                candidates.forEach { it.phase = Phase.INVALID }
                return null
            }
            candidates.singleOrNull()
        }
        val call = previous ?: Call(id ?: nextId(), name ?: return null).also {
            calls[it.id] = it
        }
        if (name != null && call.name != name) call.phase = Phase.INVALID
        if (call.phase == Phase.INVALID) return null

        try {
            val more = frame.willContinue()
            val full = frame["args"]?.jsonObject
            val fragments = frame["partialArgs"]
            // 两个同名、无 ID 的起始帧无法区分，不能把后续参数误归给第一个调用。
            if (id == null && name != null && previous != null && more && fragments == null && full == null) {
                call.phase = Phase.INVALID
                return null
            }
            // 同一个 ID 可以补签名、补齐旧式首帧的 args，但不能提交两套不同的参数。
            if (call.phase == Phase.COMPLETE) {
                require(!more && fragments == null && (full == null || full.toString() == call.input))
                return UIMessagePart.Tool(call.id, call.name, "", metadata = metadata)
            }
            if (call.phase == Phase.NAME_ONLY && full == null && fragments == null && "willContinue" !in frame) {
                return UIMessagePart.Tool(call.id, call.name, "", metadata = metadata)
            }
            if (fragments != null) {
                require(fragments is JsonArray)
                fragments.forEach { call.arguments.add(it.jsonObject) }
            }
            if (more) {
                require(full.isNullOrEmpty())
                call.phase = Phase.RECEIVING
            } else {
                val assembled = call.arguments.finish()
                require(full.isNullOrEmpty() || assembled.isEmpty() || assembled == full)
                call.input = (full?.takeIf { it.isNotEmpty() } ?: assembled).toString()
                call.phase = Phase.COMPLETE
            }
        } catch (_: IllegalArgumentException) {
            call.phase = Phase.INVALID
            return null
        }
        return UIMessagePart.Tool(
            toolCallId = call.id,
            toolName = call.name,
            input = call.input,
            metadata = metadata,
            streamingInputChars = if (call.phase == Phase.RECEIVING) call.arguments.chars else null,
        )
    }

    private fun nextId(): String {
        var id: String
        do {
            id = "$responseId:tool-${++sequence}"
        } while (id in calls)
        return id
    }
}

private fun JsonObject.willContinue(): Boolean {
    val value = this["willContinue"] ?: return false
    require(value is JsonPrimitive && !value.isString)
    return requireNotNull(value.booleanOrNull)
}

/** 按路径暂存叶子值和容器标记，只在整次调用结束后构造一次 JSON。 */
private class PartialArguments {
    private val values = linkedMapOf<String, JsonElement>()
    private val strings = mutableMapOf<String, StringBuilder>()
    var chars = 0
        private set

    fun add(fragment: JsonObject) {
        val path = requireNotNull(fragment.stringOrNull("jsonPath"))
        val more = fragment.willContinue()
        // Gemini 在容器末尾发送无值的 [] / {}，空容器也只有这一帧。
        if (path.endsWith("[]") || path.endsWith("{}")) {
            require(!more && fragment.keys.all { it == "jsonPath" || it == "willContinue" })
            val parent = path.dropLast(2)
            require(parent !in values && parent !in strings)
            values[parent] = if (path.endsWith("[]")) JsonArray(emptyList()) else JsonObject(emptyMap())
            return
        }
        require(path !in values)
        val fields = fragment.keys.filter { it.endsWith("Value") }
        require(fields.size <= 1)
        val field = fields.singleOrNull()
        if (field == "stringValue" || field == null) {
            val buffer = if (field == null) {
                require(!more)
                requireNotNull(strings[path])
            } else {
                val value = fragment[field]
                require(value is JsonPrimitive && value.isString)
                chars += value.content.length
                strings.getOrPut(path) { StringBuilder() }.append(value.content)
            }
            if (!more) {
                values[path] = JsonPrimitive(buffer.toString())
                strings.remove(path)
            }
            return
        }
        require(!more && path !in strings)
        val value = fragment[field]
        require(value is JsonPrimitive)
        val primitive = when (field) {
            "numberValue" -> value.also { require(!it.isString && it.doubleOrNull?.isFinite() == true) }
            "boolValue" -> value.also { require(!it.isString && it.booleanOrNull != null) }
            "nullValue" -> JsonNull
            else -> throw IllegalArgumentException("Unsupported partial argument")
        }
        values[path] = primitive
        chars += primitive.content.length
    }

    fun finish(): JsonObject {
        require(strings.isEmpty())
        val root = Node()
        for ((path, value) in values) {
            require(path.startsWith("$."))
            var offset = 1
            var node = root
            var depth = 0
            while (offset < path.length) {
                require(++depth <= 64)
                val token = requireNotNull(segment.matchAt(path, offset))
                node = node.children.getOrPut(token.value) { Node() }
                offset += token.value.length
            }
            node.value = value
        }
        return root.build().jsonObject
    }

    private class Node {
        val children = linkedMapOf<String, Node>()
        var value: JsonElement? = null

        fun build(): JsonElement {
            if (children.isEmpty()) return value ?: JsonObject(emptyMap())
            if (children.keys.all { it.startsWith('.') }) {
                require(value == null || value is JsonObject)
                return JsonObject(children.mapKeys { it.key.drop(1) }.mapValues { it.value.build() })
            }
            require(value == null || value is JsonArray)
            // 数组可以乱序到达，但不能有空洞，分配大小不能由远端下标决定。
            return JsonArray(List(children.size) { requireNotNull(children["[$it]"]).build() })
        }
    }

    private companion object {
        val segment = Regex("""\.[^.\[\]*{}]+|\[(?:0|[1-9]\d*)]""")
    }
}
