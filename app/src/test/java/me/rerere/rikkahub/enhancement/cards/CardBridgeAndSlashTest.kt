package me.rerere.rikkahub.enhancement.cards

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.rikkahub.data.model.MessageNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CardBridgeAndSlashTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun parsesQuotedPipesKeysAndChainedCommands() {
        assertEquals(
            listOf(
                SlashAction.SetVar("score", "3"),
                SlashAction.AddVar("score", 2.0),
                SlashAction.GetVar("score"),
                SlashAction.SetInput("a | b"),
                SlashAction.Send("Don't stop"),
            ),
            CardSlashParser.parse(
                """/setvar key="score" 3 | /addvar key=score 2 | /getvar key=score | /setinput 'a | b' | /send Don't stop""",
            ),
        )
        assertEquals(listOf(SlashAction.Echo("""a "quote"""")), CardSlashParser.parse("""/echo "a \"quote\"""""))
    }

    @Test
    fun bothSendApisRequestNativeConfirmationAndRejectDuringGeneration() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.rpc("requestSend", """{"text":"direct"}""").ok)
        fixture.now += 500
        fixture.recentTouch = true
        assertTrue(fixture.rpc("triggerSlash", """{"command":"/send via slash"}""").ok)
        assertEquals(
            listOf(PendingCardSend("direct", "Test card"), PendingCardSend("via slash", "Test card")),
            fixture.sends
        )
        fixture.generating = true
        fixture.now += 500
        fixture.recentTouch = true
        val generatingError = CardBridgeResult.error("AI 正在回复中，请稍候")
        assertEquals(generatingError, fixture.rpc("requestSend", """{"text":"blocked"}"""))
        fixture.now += 500
        fixture.recentTouch = true
        assertEquals(generatingError, fixture.rpc("triggerSlash", """{"command":"/echo untouched | /send blocked"}"""))
        assertTrue(fixture.toasts.isEmpty())
        assertTrue(fixture.composed.isEmpty())
        assertEquals(2, fixture.sends.size)
    }

    @Test
    fun slashRunsOnlySupportedActionsAndHonorsCompatibilityFlag() = runTest {
        val fixture = Fixture()
        assertEquals(
            JsonPrimitive(5.0),
            fixture.rpc(
                "triggerSlash",
                """{"command":"/setvar key=score 3 | /addvar key=score 2 | /getvar score"}"""
            ).payload,
        )
        for (command in listOf(
            "/send hello | /unknown",
            "/echo a | /echo b | /echo c | /echo d | /echo e | /echo f",
            "/setvar key=__proto__ value",
            "/addvar key=score NaN",
        )) {
            assertFalse(fixture.rpc("triggerSlash", """{"command":"$command"}""").ok)
        }
        assertTrue(fixture.sends.isEmpty())
        assertTrue(fixture.toasts.isEmpty())
        val disabled = Fixture(compat = false)
        assertFalse(disabled.rpc("triggerSlash", """{"command":"/send blocked"}""").ok)
        assertTrue(disabled.sends.isEmpty())
        assertTrue(disabled.rpc("requestSend", """{"text":"direct"}""").ok)
    }

    @Test
    fun rejectsMalformedOversizedAndMistypedPayloads() = runTest {
        val fixture = Fixture()
        for ((method, payload) in listOf(
            "getState" to "[",
            "getState" to "[]",
            "setState" to """{"data":[]}""",
            "setVars" to """{"data":{},"replace":"true"}""",
            "setVars" to """{"data":{"nested":""" + "[".repeat(30) + "0" + "]".repeat(30) + "}}",
            "compose" to """{"text":123}""",
            "compose" to """{"text":"${"x".repeat(8_001)}"}""",
            "requestSend" to """{"text":"   "}""",
            "toast" to """{"message":"${"x".repeat(201)}"}""",
            "getChatMessages" to """{"limit":"10"}""",
            "setVars" to """{"data":{"value":"${"界".repeat(45_000)}"}}""",
            "unknown" to "{}",
        )) {
            assertFalse("$method should reject its payload", fixture.rpc(method, payload).ok)
        }
        assertTrue(fixture.composed.isEmpty())
        assertTrue(fixture.sends.isEmpty())
        assertTrue(fixture.toasts.isEmpty())
    }

    @Test
    fun forwardsComposeToastAndExpandAndBoundsMessageSummaries() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.rpc("compose", """{"text":"draft"}""").ok)
        fixture.now += 500
        fixture.recentTouch = true
        assertTrue(fixture.rpc("triggerSlash", """{"command":"/setinput new | /echo hello"}""").ok)
        fixture.now += 500
        fixture.recentTouch = true
        assertTrue(fixture.rpc("expand", "{}").ok)
        assertEquals(listOf("draft" to false, "new" to true), fixture.composed)
        assertEquals(listOf("hello"), fixture.toasts)
        assertEquals(1, fixture.expansions)
        val messages = fixture.rpc("getChatMessages", """{"limit":200}""").payload.jsonArray
        assertEquals(20, fixture.requestedLimit)
        assertEquals(20, messages.size)
        assertEquals(
            mapOf(
                "index" to JsonPrimitive(10),
                "role" to JsonPrimitive("user"),
                "text" to JsonPrimitive("x".repeat(2_000))
            ),
            messages.first().jsonObject,
        )
    }

    @Test
    fun blocksHistoryReadsWhenExternalResourcesAreEnabled() = runTest {
        val fixture = Fixture(allowExternalResources = true)
        assertEquals(
            CardBridgeResult.error("开启外部网络资源时禁止卡片读取聊天记录，以防隐私泄露"),
            fixture.rpc("getChatMessages", "{}"),
        )
        assertEquals(0, fixture.requestedLimit)
    }

    @Test
    fun blocksHistoryReadsWhenCommunityCompatibilityIsDisabled() = runTest {
        val fixture = Fixture(compat = false)
        assertEquals(
            CardBridgeResult.error("开启社区前端卡兼容 API 后才允许卡片读取聊天记录"),
            fixture.rpc("getChatMessages", "{}"),
        )
        assertEquals(0, fixture.requestedLimit)
    }

    @Test
    fun cardHistoryOmitsInternalAndNonChatMessages() {
        val user = UIMessage.user("user")
        val nodes = listOf(
            user,
            user.copy(role = MessageRole.SYSTEM),
            user.copy(role = MessageRole.TOOL),
            user.copy(isContextCheckpoint = true),
            user.copy(isSynthetic = true),
            user.copy(role = MessageRole.ASSISTANT),
        ).map(MessageNode.Companion::of)
        assertEquals(listOf(0, 5), recentCardChatMessages(nodes, 6).map { it.index })
        assertEquals(listOf(5), recentCardChatMessages(nodes, 2).map { it.index })
    }

    @Test
    fun externalCardsCannotReachVarsOrOfflineCardState() = runTest {
        val store = CardStateStore(folder.newFolder())
        val offline = Fixture(store = store)
        val external = Fixture(allowExternalResources = true, store = store)
        assertTrue(offline.rpc("setVars", """{"data":{"secret":1}}""").ok)
        assertTrue(offline.rpc("setState", """{"data":{"offline":1}}""").ok)

        val requests = listOf(
            "getVars" to "{}",
            "setVars" to """{"data":{"secret":2},"replace":true}""",
            "triggerSlash" to """{"command":"/echo before | /getvar secret"}""",
            "triggerSlash" to """{"command":"/setvar key=secret 2"}""",
            "triggerSlash" to """{"command":"/addvar key=secret 1"}""",
        )
        for ((method, payload) in requests) {
            assertEquals(
                CardBridgeResult.error("开启外部资源时已禁止访问共享会话变量以保护隐私"),
                external.rpc(method, payload),
            )
        }
        assertTrue(external.toasts.isEmpty())
        assertEquals(JsonPrimitive(1), store.getVars("chat")["secret"])
        assertTrue(external.rpc("getState", "{}").payload.jsonObject.isEmpty())
        assertTrue(external.rpc("setState", """{"data":{"external":2}}""").ok)
        assertEquals(JsonPrimitive(2), external.rpc("getState", "{}").payload.jsonObject["external"])
        assertEquals(JsonPrimitive(2), store.getCardState("chat", "ext:card")["external"])
        assertEquals(JsonPrimitive(1), offline.rpc("getState", "{}").payload.jsonObject["offline"])
    }

    @Test
    fun sendConfirmationUsesUpdatedTitle() = runTest {
        val fixture = Fixture()
        fixture.title = "Updated card"
        assertTrue(fixture.rpc("requestSend", """{"text":"hello"}""").ok)
        assertEquals(listOf(PendingCardSend("hello", "Updated card")), fixture.sends)
    }

    @Test
    fun uiActionsRequireTouchAndShareACooldown() = runTest {
        val fixture = Fixture().apply { recentTouch = false }
        val actions = listOf(
            "compose" to """{"text":"draft"}""",
            "requestSend" to """{"text":"direct"}""",
            "expand" to "{}",
            "triggerSlash" to """{"command":"/send via slash"}""",
            "triggerSlash" to """{"command":"/setinput replacement"}""",
        )
        val touchError = CardBridgeResult.error("仅允许在用户点击卡片后触发此操作")
        for ((method, payload) in actions) assertEquals(touchError, fixture.rpc(method, payload))
        assertTrue(fixture.composed.isEmpty())
        assertTrue(fixture.sends.isEmpty())
        assertEquals(0, fixture.expansions)

        fixture.recentTouch = true
        assertTrue(fixture.rpc("expand", "{}").ok)
        fixture.now = 499
        val cooldownError = CardBridgeResult.error("操作过于频繁，请稍候")
        for ((method, payload) in actions) {
            fixture.recentTouch = true
            assertEquals(cooldownError, fixture.rpc(method, payload))
        }
        fixture.now = 500
        assertEquals(touchError, fixture.rpc("compose", """{"text":"draft"}"""))
        fixture.recentTouch = true
        assertEquals(
            cooldownError,
            fixture.rpc("triggerSlash", """{"command":"/setinput replacement | /send via slash"}"""),
        )
        assertTrue(fixture.composed.isEmpty())
        assertTrue(fixture.sends.isEmpty())
        assertEquals(1, fixture.expansions)
        fixture.recentTouch = true
        assertTrue(fixture.rpc("compose", """{"text":"draft"}""").ok)
        assertEquals(listOf("draft" to false), fixture.composed)
    }

    @Test
    fun extensionActionsRequireTouchShareCooldownAndValidateTargets() = runTest {
        val fixture = Fixture().apply { recentTouch = false }
        val payload = """{"extensionId":"test-kit","action":"save_note","payload":{"value":42}}"""
        assertFalse(fixture.rpc("callExtension", payload).ok)
        fixture.recentTouch = true
        assertTrue(fixture.rpc("expand", "{}").ok)
        fixture.now = 499
        fixture.recentTouch = true
        assertFalse(fixture.rpc("callExtension", payload).ok)
        fixture.now = 500
        fixture.recentTouch = true
        assertEquals(
            CardBridgeResult.error("Invalid extension ID"),
            fixture.rpc("callExtension", payload.replace("test-kit", "../bad"))
        )
        fixture.now = 1000
        fixture.recentTouch = true
        assertEquals(
            CardBridgeResult.error("Invalid extension action"),
            fixture.rpc("callExtension", payload.replace("save_note", "invalid-action"))
        )
        assertTrue(fixture.extensionCalls.isEmpty())
        fixture.now = 1500
        fixture.recentTouch = true
        assertEquals(CardBridgeResult(true, JsonPrimitive(42)), fixture.rpc("callExtension", payload))
        assertEquals(
            listOf(Triple("test-kit", "save_note", JsonObject(mapOf("value" to JsonPrimitive(42))))),
            fixture.extensionCalls
        )
    }

    @Test
    fun storageAndToastActionsWorkWithoutTouch() = runTest {
        val fixture = Fixture().apply { recentTouch = false }
        assertTrue(fixture.rpc("setState", """{"data":{"count":1}}""").ok)
        assertEquals(JsonPrimitive(1), fixture.rpc("getState", "{}").payload.jsonObject["count"])
        assertTrue(fixture.rpc("setVars", """{"data":{"score":3}}""").ok)
        assertEquals(
            JsonPrimitive(5.0),
            fixture.rpc(
                "triggerSlash",
                """{"command":"/setvar key=score 3 | /addvar key=score 2 | /echo hello | /getvar score"}""",
            ).payload,
        )
        assertEquals(JsonPrimitive(5.0), fixture.rpc("getVars", "{}").payload.jsonObject["score"])
        assertTrue(fixture.rpc("toast", """{"message":"ready"}""").ok)
        assertEquals(listOf("hello", "ready"), fixture.toasts)
    }

    @Test
    fun limitsAdmissionWithASlidingWindowPerDispatcher() {
        val fixture = Fixture()
        repeat(10) { assertTrue(fixture.dispatcher.tryAcquire()) }
        fixture.now = 500
        repeat(10) { assertTrue(fixture.dispatcher.tryAcquire()) }
        fixture.now = 999
        assertFalse(fixture.dispatcher.tryAcquire())
        assertTrue(Fixture().dispatcher.tryAcquire())
        fixture.now = 1000
        repeat(10) { assertTrue(fixture.dispatcher.tryAcquire()) }
        assertFalse(fixture.dispatcher.tryAcquire())
    }

    @Test
    fun detachedDispatcherBlocksHostUiMutations() = runTest {
        val fixture = Fixture().apply { attached = false }
        val unavailable = CardBridgeResult.error("Card interaction is unavailable")
        assertEquals(unavailable, fixture.rpc("compose", """{"text":"draft"}"""))
        assertEquals(unavailable, fixture.rpc("requestSend", """{"text":"hello"}"""))
        assertEquals(unavailable, fixture.rpc("toast", """{"message":"hi"}"""))
        assertEquals(unavailable, fixture.rpc("expand", "{}"))
        assertEquals(
            unavailable,
            fixture.rpc("triggerSlash", """{"command":"/setvar key=k 1 | /setinput should-not-apply"}"""),
        )
        assertTrue(fixture.composed.isEmpty())
        assertTrue(fixture.sends.isEmpty())
        assertTrue(fixture.toasts.isEmpty())
        assertEquals(0, fixture.expansions)

        fixture.attached = true
        fixture.recentTouch = true
        assertTrue(fixture.rpc("compose", """{"text":"after reattach"}""").ok)
        assertEquals(listOf("after reattach" to false), fixture.composed)
    }

    private inner class Fixture(
        compat: Boolean = true,
        allowExternalResources: Boolean = false,
        store: CardStateStore = CardStateStore(folder.newFolder()),
    ) {
        var title = "Test card"
        var now = 0L
        var recentTouch = true
        var attached = true
        var generating = false
        var requestedLimit = 0
        var expansions = 0
        val sends = mutableListOf<PendingCardSend>()
        val composed = mutableListOf<Pair<String, Boolean>>()
        val toasts = mutableListOf<String>()
        val extensionCalls = mutableListOf<Triple<String, String, JsonObject>>()

        private val host = CardHostActions(
            conversationId = "chat",
            isGenerating = { generating },
            onCompose = { text, replace -> composed += text to replace },
            onRequestSend = { text, title -> sends += PendingCardSend(text, title) },
            onToast = { toasts += it },
            onCallExtension = { id, action, payload ->
                extensionCalls += Triple(id, action, payload)
                payload.getValue("value")
            },
            getRecentMessages = {
                requestedLimit = it
                List(30) { index -> CardChatMessageSummary(index, "user", "x".repeat(2100)) }
            },
        )
        val dispatcher = CardBridgeDispatcher(
            store, "card", { title }, compat, { host }, { expansions++ }, { now },
            allowExternalResources = allowExternalResources,
            consumeRecentUserInteraction = { recentTouch.also { recentTouch = false } },
            isAttached = { attached },
        )

        suspend fun rpc(method: String, json: String): CardBridgeResult {
            assertTrue(dispatcher.tryAcquire())
            return dispatcher.handle(method, json)
        }
    }
}
