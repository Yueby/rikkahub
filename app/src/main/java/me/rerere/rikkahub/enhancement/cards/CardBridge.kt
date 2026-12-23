package me.rerere.rikkahub.enhancement.cards

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.enhancement.extensions.extensionIdPattern
import me.rerere.rikkahub.enhancement.extensions.extensionToolNamePattern

data class CardChatMessageSummary(val index: Int, val role: String, val text: String)
data class PendingCardSend(val text: String, val cardTitle: String)

data class CardHostActions(
    val conversationId: String,
    val isGenerating: () -> Boolean,
    val onCompose: (text: String, replace: Boolean) -> Unit,
    val onRequestSend: (text: String, cardTitle: String) -> Unit,
    val onToast: (message: String) -> Unit,
    val getRecentMessages: (limit: Int) -> List<CardChatMessageSummary>,
    val onCallExtension: suspend (extensionId: String, action: String, payload: JsonObject) -> JsonElement =
        { _, _, _ -> throw IllegalArgumentException("Extension actions are unavailable") },
)

val LocalCardHostActions = staticCompositionLocalOf<CardHostActions?> { null }

private const val MAX_TEXT_LENGTH = 8_000
private const val MAX_TOAST_LENGTH = 200
private const val MAX_MESSAGE_LENGTH = 2_000
private const val MAX_MESSAGES = 20
internal const val MAX_RPC_PAYLOAD = MAX_VARS_BYTES + 1024

internal fun recentCardChatMessages(nodes: List<MessageNode>, limit: Int): List<CardChatMessageSummary> =
    ((nodes.size - limit.coerceIn(1, MAX_MESSAGES)).coerceAtLeast(0) until nodes.size).mapNotNull { index ->
        val message = nodes[index].currentMessage
        if (message.isContextCheckpoint || message.isSynthetic || message.isNoticeOnly ||
            (message.role != MessageRole.USER && message.role != MessageRole.ASSISTANT)
        ) {
            null
        } else {
            CardChatMessageSummary(index, message.role.name.lowercase(), message.toText().take(MAX_MESSAGE_LENGTH))
        }
    }

internal sealed interface SlashAction {
    data class Send(val text: String) : SlashAction
    data class SetInput(val text: String) : SlashAction
    data class Echo(val text: String) : SlashAction
    data class GetVar(val key: String) : SlashAction
    data class SetVar(val key: String, val value: String) : SlashAction
    data class AddVar(val key: String, val delta: Double) : SlashAction
}

internal object CardSlashParser {
    private val variable = Regex("""key=("(?:[^"\\]|\\.){0,128}"|'(?:[^'\\]|\\.){0,128}'|\S{1,128})(?:\s+([\s\S]+))?""")
    private val safeKey = Regex("[A-Za-z0-9_.-]{1,128}")
    private val forbiddenKeys = setOf("__proto__", "constructor", "prototype")

    fun parse(command: String): List<SlashAction> {
        require(command.length <= MAX_TEXT_LENGTH) { "Slash command is too long" }
        return split(command).map { segment ->
            val trimmed = segment.trim()
            val separator = trimmed.indexOfFirst(Char::isWhitespace)
            val name = if (separator < 0) trimmed else trimmed.take(separator)
            val args = if (separator < 0) "" else trimmed.substring(separator).trim()
            when (name) {
                "/send" -> SlashAction.Send(unquote(args))
                "/setinput" -> SlashAction.SetInput(unquote(args))
                "/echo" -> SlashAction.Echo(unquote(args))
                "/getvar" -> SlashAction.GetVar(key(unquote(args.removePrefix("key="))))
                "/setvar", "/addvar" -> {
                    val match = variable.matchEntire(args)
                    require(match != null && match.groups[2] != null) { "Expected key=<key> and a value" }
                    val key = key(unquote(match.groupValues[1]))
                    val value = unquote(match.groupValues[2])
                    if (name == "/setvar") {
                        SlashAction.SetVar(key, value)
                    } else {
                        val delta = value.toDoubleOrNull()
                        require(delta != null && delta.isFinite()) { "Expected a finite numeric delta" }
                        SlashAction.AddVar(key, delta)
                    }
                }
                else -> throw IllegalArgumentException("Unsupported slash command")
            }
        }
    }

    private fun split(command: String): List<String> {
        val segments = mutableListOf<String>()
        var quote: Char? = null
        var escaped = false
        var start = 0
        for ((index, char) in command.withIndex()) {
            when {
                escaped -> escaped = false
                quote != null && char == '\\' -> escaped = true
                quote != null && char == quote -> quote = null
                quote == null && (char == '"' || char == '\'') &&
                    (index == start || command[index - 1].isWhitespace() || command[index - 1] == '=') -> quote = char
                quote == null && char == '|' -> {
                    require(segments.size < 4) { "At most five slash commands are allowed" }
                    segments += command.substring(start, index)
                    start = index + 1
                }
            }
        }
        require(quote == null) { "Unclosed slash command quote" }
        return segments + command.substring(start)
    }

    private fun key(value: String): String {
        require(safeKey.matches(value) && value !in forbiddenKeys) { "Invalid variable key" }
        return value
    }

    private fun unquote(value: String): String {
        val quote = value.firstOrNull()
        if (value.length < 2 || value.last() != quote || (quote != '"' && quote != '\'')) return value
        return Regex("""\\(["'\\])""").replace(value.substring(1, value.lastIndex)) { it.groupValues[1] }
    }
}

internal data class CardBridgeResult(val ok: Boolean, val payload: JsonElement) {
    companion object {
        fun error(message: String) = CardBridgeResult(false, JsonPrimitive(message))
    }
}

internal interface CardBridgeHandler {
    fun tryAcquire(): Boolean
    suspend fun handle(method: String, payloadJson: String): CardBridgeResult
}

internal class CardBridgeDispatcher(
    private val store: CardStateStore,
    cardStateId: String,
    private val cardTitle: () -> String,
    private val enableCommunityCompat: Boolean,
    private val actions: () -> CardHostActions,
    private val onExpand: () -> Unit,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000 },
    private val allowExternalResources: Boolean = false,
    private val consumeRecentUserInteraction: () -> Boolean,
    private val isAttached: () -> Boolean = { true },
) : CardBridgeHandler {
    private val cardStateId = if (allowExternalResources) "ext:$cardStateId" else cardStateId
    private val calls = ArrayDeque<Long>()
    private var lastUiActionMs: Long? = null

    @Synchronized
    override fun tryAcquire(): Boolean {
        val now = nowMillis()
        while (calls.isNotEmpty() && now - calls.first() >= 1000) calls.removeFirst()
        if (calls.size >= 20) return false
        calls.addLast(now)
        return true
    }

    override suspend fun handle(method: String, payloadJson: String): CardBridgeResult {
        if (payloadJson.length > MAX_RPC_PAYLOAD || payloadJson.encodeToByteArray().size > MAX_RPC_PAYLOAD) {
            return CardBridgeResult.error("Payload is too large")
        }
        if (!hasBoundedNesting(payloadJson)) return CardBridgeResult.error("Payload is nested too deeply")
        val payload = try {
            Json.parseToJsonElement(payloadJson) as? JsonObject
        } catch (_: IllegalArgumentException) {
            null
        } ?: return CardBridgeResult.error("Expected a JSON object")
        return try {
            CardBridgeResult(true, dispatch(method, payload, actions()))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: IllegalArgumentException) {
            CardBridgeResult.error(invalid.message ?: "Invalid card request")
        } catch (_: Exception) {
            CardBridgeResult.error("Card request failed")
        }
    }

    private suspend fun dispatch(method: String, payload: JsonObject, host: CardHostActions): JsonElement {
        requireAttached()
        val id = host.conversationId
        return when (method) {
            "getState" -> store.getCardState(id, cardStateId)
            "setState" -> store.setCardState(id, cardStateId, payload.objectField("data"))
            "getVars" -> {
                requireSharedVars()
                store.getVars(id)
            }
            "setVars" -> {
                requireSharedVars()
                store.setVars(id, payload.objectField("data"), payload.replace())
            }
            "compose" -> {
                val text = payload.text("text", MAX_TEXT_LENGTH)
                val replace = payload.replace()
                requireAttached()
                requireUiAction()
                host.onCompose(text, replace)
                JsonNull
            }
            "requestSend" -> {
                val text = payload.text("text", MAX_TEXT_LENGTH)
                requireAttached()
                requireUiAction()
                requestSend(host, text)
                JsonNull
            }
            "toast" -> {
                val message = payload.text("message", MAX_TOAST_LENGTH)
                requireAttached()
                host.onToast(message)
                JsonNull
            }
            "expand" -> {
                requireAttached()
                requireUiAction()
                onExpand()
                JsonNull
            }
            "callExtension" -> {
                requireAttached()
                requireUiAction()
                val extensionId = payload.text("extensionId", 64)
                val action = payload.text("action", 64)
                val data = payload["payload"] as? JsonObject ?: JsonObject(emptyMap())
                require(extensionIdPattern.matches(extensionId)) { "Invalid extension ID" }
                require(extensionToolNamePattern.matches(action)) { "Invalid extension action" }
                host.onCallExtension(extensionId, action, data)
            }
            "getChatMessages" -> {
                require(enableCommunityCompat) { "开启社区前端卡兼容 API 后才允许卡片读取聊天记录" }
                require(!allowExternalResources) { "开启外部网络资源时禁止卡片读取聊天记录，以防隐私泄露" }
                val rawLimit = payload["limit"]
                val limit = if (rawLimit == null) {
                    10
                } else {
                    (rawLimit as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                        ?: throw IllegalArgumentException("limit must be an integer")
                }
                val count = limit.coerceIn(1, MAX_MESSAGES)
                JsonArray(host.getRecentMessages(count).takeLast(count).map { message ->
                    buildJsonObject {
                        put("index", message.index)
                        put("role", message.role)
                        put("text", message.text.take(MAX_MESSAGE_LENGTH))
                    }
                })
            }
            "triggerSlash" -> {
                require(enableCommunityCompat) { "Community compatibility is disabled" }
                val commands = CardSlashParser.parse(payload.text("command", MAX_TEXT_LENGTH))
                if (commands.any { it is SlashAction.GetVar || it is SlashAction.SetVar || it is SlashAction.AddVar }) {
                    requireSharedVars()
                }
                val uiActions = commands.count { it is SlashAction.Send || it is SlashAction.SetInput }
                if (uiActions > 0) requireUiAction(uiActions)
                if (commands.any { it is SlashAction.Send }) requireCanSend(host)
                var result: JsonElement = JsonNull
                for (action in commands) result = runSlash(action, host)
                result
            }
            else -> throw IllegalArgumentException("Unsupported card method")
        }
    }

    private fun requireAttached() {
        require(isAttached()) { "Card interaction is unavailable" }
    }

    private fun requireSharedVars() {
        require(!allowExternalResources) { "开启外部资源时已禁止访问共享会话变量以保护隐私" }
    }

    private suspend fun runSlash(action: SlashAction, host: CardHostActions): JsonElement {
        requireAttached()
        val id = host.conversationId
        return when (action) {
            is SlashAction.Send -> {
                requestSend(host, action.text)
                JsonNull
            }
            is SlashAction.SetInput -> {
                requireAttached()
                host.onCompose(action.text, true)
                JsonNull
            }
            is SlashAction.Echo -> {
                require(action.text.length <= MAX_TOAST_LENGTH) { "message is too long" }
                requireAttached()
                host.onToast(action.text)
                JsonPrimitive(action.text)
            }
            is SlashAction.GetVar -> store.getVars(id)[action.key] ?: JsonNull
            is SlashAction.SetVar -> {
                val value = JsonPrimitive(action.value)
                store.setVars(id, buildJsonObject { put(action.key, value) })
                value
            }
            is SlashAction.AddVar -> store.addVar(id, action.key, action.delta)
        }
    }

    @Synchronized
    private fun requireUiAction(count: Int = 1) {
        require(consumeRecentUserInteraction()) { "仅允许在用户点击卡片后触发此操作" }
        val now = nowMillis()
        val previous = lastUiActionMs
        require(count == 1 && (previous == null || now - previous >= 500L)) { "操作过于频繁，请稍候" }
        lastUiActionMs = now
    }

    private fun requireCanSend(host: CardHostActions) {
        require(!host.isGenerating()) { "AI 正在回复中，请稍候" }
    }

    private fun requestSend(host: CardHostActions, text: String) {
        require(text.isNotBlank() && text.length <= MAX_TEXT_LENGTH) { "Invalid send text" }
        requireCanSend(host)
        host.onRequestSend(text, cardTitle())
    }
}

private fun JsonObject.objectField(key: String): JsonObject =
    this[key] as? JsonObject ?: throw IllegalArgumentException("$key must be an object")

private fun JsonObject.text(key: String, maxLength: Int): String {
    val value = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        ?: throw IllegalArgumentException("$key must be a string")
    require(value.length <= maxLength) { "$key is too long" }
    return value
}

private fun JsonObject.replace(): Boolean {
    val flag = this["replace"] ?: return false
    return (flag as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull
        ?: throw IllegalArgumentException("replace must be a boolean")
}

// Bound nesting before handing untrusted input to the JSON parser.
private fun hasBoundedNesting(json: String): Boolean {
    var depth = 0
    var inString = false
    var escaped = false
    for (char in json) {
        when {
            escaped -> escaped = false
            inString && char == '\\' -> escaped = true
            char == '"' -> inString = !inString
            !inString && (char == '[' || char == '{') -> if (++depth > 18) return false
            !inString && (char == ']' || char == '}') -> if (--depth < 0) return false
        }
    }
    return depth == 0 && !inString
}
