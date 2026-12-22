package me.rerere.rikkahub.enhancement.cards

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

private const val MAX_STATE_BYTES = 64 * 1024
internal const val MAX_VARS_BYTES = 128 * 1024
private const val MAX_STORE_BYTES = 512 * 1024
private const val MAX_CARDS = 64
private const val MAX_DEPTH = 16
private val conversationIdPattern = Regex("[A-Za-z0-9_-]{1,128}")
private val forbiddenKeys = setOf("__proto__", "constructor", "prototype")
private val emptyObject = JsonObject(emptyMap())

class CardStateStore(private val dir: File) {
    private val mutex = Mutex()

    companion object {
        private val instances = mutableMapOf<File, CardStateStore>()

        fun forContext(context: Context): CardStateStore {
            val dir = context.applicationContext.filesDir.resolve("card_states")
            return synchronized(instances) { instances.getOrPut(dir) { CardStateStore(dir) } }
        }
    }

    suspend fun getCardState(conversationId: String, cardStateId: String): JsonObject =
        access(conversationId) { file, store ->
            validateCardId(cardStateId)
            val state = store.cards[cardStateId] as? JsonObject ?: return@access emptyObject
            if (store.cards.keys.last() != cardStateId) {
                store.cards.remove(cardStateId)
                store.cards[cardStateId] = state
                write(file, store)
            }
            state
        }

    suspend fun setCardState(conversationId: String, cardStateId: String, state: JsonObject): JsonObject =
        access(conversationId) { file, store ->
            validateCardId(cardStateId)
            val clean = sanitize(state, 0) as JsonObject
            checkSize(clean, MAX_STATE_BYTES, "Card state exceeds 64 KB")
            store.cards.remove(cardStateId)
            store.cards[cardStateId] = clean
            write(file, store)
            clean
        }

    suspend fun getVars(conversationId: String): JsonObject = access(conversationId) { _, store -> store.vars }

    suspend fun deleteConversation(conversationId: String): Unit = withContext(Dispatchers.IO) {
        val file = safeConversationFile(conversationId)
        mutex.withLock {
            val temp = dir.resolve("${file.name}.tmp")
            Files.deleteIfExists(quarantineFile(file).toPath())
            val deleted = file.delete() || !file.exists()
            val tempDeleted = temp.delete() || !temp.exists()
            if (!deleted || !tempDeleted) throw IOException("Cannot delete conversation card state")
        }
    }

    suspend fun setVars(conversationId: String, patch: JsonObject, replace: Boolean = false): JsonObject =
        access(conversationId) { file, store ->
            val clean = sanitize(patch, 0) as JsonObject
            saveVars(file, store, if (replace) clean else merge(store.vars, clean))
        }

    internal suspend fun addVar(conversationId: String, key: String, delta: Double): JsonPrimitive =
        access(conversationId) { file, store ->
            require(key !in forbiddenKeys) { "Invalid variable key" }
            val current = store.vars[key]
            val base = if (current == null) {
                0.0
            } else {
                (current as? JsonPrimitive)?.doubleOrNull
                    ?: throw IllegalArgumentException("Variable must be numeric")
            }
            val sum = base + delta
            require(sum.isFinite()) { "Variable must be finite" }
            val value = JsonPrimitive(sum)
            saveVars(file, store, JsonObject(store.vars + (key to value)))
            value
        }

    private fun saveVars(file: File, store: ConversationStore, vars: JsonObject): JsonObject {
        checkSize(vars, MAX_VARS_BYTES, "Conversation variables exceed 128 KB")
        store.vars = vars
        write(file, store)
        return vars
    }

    private suspend fun <T> access(conversationId: String, action: (File, ConversationStore) -> T): T =
        withContext(Dispatchers.IO) {
            val file = safeConversationFile(conversationId)
            mutex.withLock { action(file, read(file)) }
        }

    private fun safeConversationFile(conversationId: String): File {
        require(conversationIdPattern.matches(conversationId)) { "Invalid conversation ID" }
        return dir.resolve("$conversationId.json")
    }

    private fun validateCardId(cardStateId: String) {
        require(cardStateId.isNotBlank() && cardStateId.length <= 256 && cardStateId !in forbiddenKeys) {
            "Invalid card ID"
        }
    }

    private fun read(file: File): ConversationStore {
        val path = file.toPath()
        if (Files.notExists(path)) return ConversationStore()
        if (Files.size(path) > MAX_STORE_BYTES) return quarantine(file)
        val text = file.readText()
        val json = try {
            Json.parseToJsonElement(text) as? JsonObject
        } catch (_: SerializationException) {
            null
        } ?: return quarantine(file)
        val cards = json["cards"]
        val vars = json["vars"]
        if (cards != null && cards !is JsonObject || vars != null && vars !is JsonObject) return quarantine(file)
        return ConversationStore(
            cards = LinkedHashMap(cards.orEmpty()),
            vars = vars ?: emptyObject,
        )
    }

    private fun quarantine(file: File): ConversationStore {
        Files.move(file.toPath(), quarantineFile(file).toPath(), StandardCopyOption.REPLACE_EXISTING)
        return ConversationStore()
    }

    private fun quarantineFile(file: File): File = dir.resolve("${file.name}.corrupt")

    private fun write(file: File, store: ConversationStore) {
        while (store.cards.size > MAX_CARDS) store.cards.remove(store.cards.keys.first())
        var bytes = store.encode()
        while (bytes.size > MAX_STORE_BYTES && store.cards.isNotEmpty()) {
            store.cards.remove(store.cards.keys.first())
            bytes = store.encode()
        }
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Cannot create card store directory")
        val temp = dir.resolve("${file.name}.tmp")
        temp.writeBytes(bytes)
        if (!temp.renameTo(file)) {
            if (System.getProperty("os.name")?.startsWith("Windows") != true ||
                !file.delete() || !temp.renameTo(file)
            ) {
                throw IOException("Cannot replace card store")
            }
        }
    }

    private class ConversationStore(
        val cards: LinkedHashMap<String, JsonElement> = LinkedHashMap(),
        var vars: JsonObject = emptyObject,
    ) {
        fun encode() = Json.encodeToString(JsonObject(mapOf("cards" to JsonObject(cards), "vars" to vars)))
            .encodeToByteArray()
    }
}

private fun checkSize(value: JsonObject, maxBytes: Int, message: String) {
    require(Json.encodeToString(value).encodeToByteArray().size <= maxBytes) { message }
}

private fun sanitize(value: JsonElement, depth: Int): JsonElement {
    require(depth <= MAX_DEPTH || value is JsonPrimitive) { "JSON nesting exceeds 16 levels" }
    return when (value) {
        is JsonObject -> JsonObject(
            value.filterKeys { it !in forbiddenKeys }.mapValues { sanitize(it.value, depth + 1) }
        )
        is JsonArray -> JsonArray(value.map { sanitize(it, depth + 1) })
        is JsonPrimitive -> value
    }
}

private fun merge(current: JsonObject, patch: JsonObject): JsonObject {
    val result = current.toMutableMap()
    for ((key, value) in patch) {
        val previous = result[key]
        result[key] = if (previous is JsonObject && value is JsonObject) merge(previous, value) else value
    }
    return JsonObject(result)
}
