package me.rerere.rikkahub.enhancement.cards

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardStateStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun quarantinesCorruptAndOversizedFilesAndRecoversOnWrite() = runTest {
        val dir = folder.newFolder()
        val store = CardStateStore(dir)
        val file = dir.resolve("chat.json")
        val quarantine = dir.resolve("chat.json.corrupt")
        val state = obj("""{"count":1}""")
        for (bad in listOf("{", "[]", """{"vars":[]}""", "x".repeat(512 * 1024 + 1))) {
            file.writeText(bad)
            assertTrue(store.getVars("chat").isEmpty())
            assertFalse(file.exists())
            assertEquals(bad, quarantine.readText())
            store.setVars("chat", state)
            assertEquals(state, store.getVars("chat"))
        }
        store.deleteConversation("chat")
        assertFalse(quarantine.exists())
    }

    @Test
    fun persistsAndIsolatesConversationsAndCards() = runTest {
        val dir = folder.newFolder()
        val first = CardStateStore(dir)
        val state = obj("""{"count":1}""")
        first.setCardState("chat-one", "card-one", state)
        first.setVars("chat-one", state)
        val reopened = CardStateStore(dir)
        assertEquals(state, reopened.getCardState("chat-one", "card-one"))
        assertEquals(state, reopened.getVars("chat-one"))
        assertTrue(reopened.getCardState("chat-one", "card-two").isEmpty())
        assertTrue(reopened.getCardState("chat-two", "card-one").isEmpty())
        assertTrue(reopened.getVars("chat-two").isEmpty())
        assertFalse(dir.resolve("chat-one.json.tmp").exists())
        for (id in listOf("", " ", "../escape", "a/b", """a\b""", "a.json")) {
            assertRejected { reopened.getVars(id) }
        }
    }

    @Test
    fun deletesConversationStateAndTemporaryFile() = runTest {
        val dir = folder.newFolder()
        val store = CardStateStore(dir)
        val state = obj("""{"count":1}""")
        store.setCardState("chat", "card", state)
        store.setVars("chat", state)
        store.setVars("other-chat", state)
        val file = dir.resolve("chat.json")
        val temp = dir.resolve("chat.json.tmp")
        file.copyTo(temp)

        store.deleteConversation("chat")
        store.deleteConversation("chat")

        assertFalse(file.exists())
        assertFalse(temp.exists())
        assertEquals(obj("{}"), store.getVars("chat"))
        assertEquals(obj("{}"), store.getCardState("chat", "card"))
        assertEquals(state, store.getVars("other-chat"))
    }

    @Test
    fun deepMergesAndReplacesWhileRemovingUnsafeKeys() = runTest {
        val store = CardStateStore(folder.newFolder())
        store.setVars("chat", obj("""{"nested":{"keep":1,"change":0},"array":[1]}"""))
        assertEquals(
            obj("""{"nested":{"keep":1,"change":2},"array":[{}]}"""),
            store.setVars(
                "chat",
                obj("""{"nested":{"change":2,"prototype":true},"array":[{"constructor":0}],"__proto__":1}"""),
            ),
        )
        val replacement = obj("""{"replacement":true}""")
        assertEquals(replacement, store.setVars("chat", replacement, replace = true))
        assertEquals(replacement, store.getVars("chat"))
        assertEquals(
            obj("""{"items":[{"safe":0}]}"""),
            store.setCardState("chat", "card", obj("""{"items":[{"safe":0,"__proto__":1}]}""")),
        )
    }

    @Test
    fun rejectsOversizedUtf8AndDeepWritesWithoutChangingStoredValues() = runTest {
        val store = CardStateStore(folder.newFolder())
        val previous = obj("""{"count":1}""")
        store.setCardState("chat", "card", previous)
        store.setVars("chat", previous)
        assertRejected {
            store.setCardState("chat", "card", buildJsonObject { put("data", "界".repeat(22_000)) })
        }
        assertRejected {
            store.setVars("chat", buildJsonObject { put("data", "界".repeat(44_000)) })
        }
        val nested = obj("""{"nested":""".repeat(18) + "0" + "}".repeat(18))
        assertRejected { store.setVars("chat", nested) }
        assertEquals(previous, store.getVars("chat"))
        assertEquals(previous, store.getCardState("chat", "card"))
    }

    @Test
    fun evictsLeastRecentlyUsedCardsForBothLimits() = runTest {
        val dir = folder.newFolder()
        val store = CardStateStore(dir)
        val state = obj("""{"saved":true}""")
        repeat(64) { store.setCardState("count", "card$it", state) }
        store.getCardState("count", "card0")
        store.setCardState("count", "extra", state)
        assertEquals(state, store.getCardState("count", "card0"))
        assertTrue(store.getCardState("count", "card1").isEmpty())

        val large = buildJsonObject { put("data", "a".repeat(64_000)) }
        repeat(8) { store.setCardState("bytes", "card$it", large) }
        store.getCardState("bytes", "card0")
        store.setVars("bytes", buildJsonObject { put("data", "b".repeat(128_000)) })
        assertTrue(dir.resolve("bytes.json").length() <= 512 * 1024)
        assertEquals(large, store.getCardState("bytes", "card0"))
        assertTrue(store.getCardState("bytes", "card1").isEmpty())
        assertEquals(large, store.getCardState("bytes", "card7"))
    }

    @Test
    fun concurrentIncrementsAreAtomic() = runTest {
        val store = CardStateStore(folder.newFolder())
        List(30) { async { store.addVar("chat", "score", 1.0) } }.awaitAll()
        assertEquals(JsonPrimitive(30.0), store.getVars("chat")["score"])
    }

    private fun obj(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private suspend fun assertRejected(block: suspend () -> Unit) {
        assertTrue(runCatching { block() }.exceptionOrNull() is IllegalArgumentException)
    }
}
