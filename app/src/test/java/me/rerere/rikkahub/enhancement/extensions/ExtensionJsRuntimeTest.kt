package me.rerere.rikkahub.enhancement.extensions

import androidx.compose.ui.text.TextRange
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.enhancement.cards.HtmlCardSplitter
import me.rerere.rikkahub.enhancement.cards.MessagePiece
import me.rerere.rikkahub.service.ConversationSession
import me.rerere.rikkahub.service.ConversationStore
import me.rerere.rikkahub.service.PendingApprovalContinuation
import me.rerere.rikkahub.service.resolveTurnBackgroundHttpBudget
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import kotlin.uuid.Uuid

class ExtensionJsRuntimeTest {
    @get:Rule val folder = TemporaryFolder()
    private val runtime get() = ExtensionJsRuntime(ExtensionStorage(folder.root))

    @Test fun suppliesFrozenContextAndScopesSessionKvByConversation() = runBlocking {
        val runtime = runtime
        val extension = extension(
            """
                function runTool(name, args) {
                    RikkaExt.sessionKv.set("note", args.note);
                    return { context: RikkaExt.context, frozen: Object.isFrozen(RikkaExt.context) };
                }
                function renderMessage() {
                    return [
                        RikkaExt.context.conversationId,
                        RikkaExt.context.assistantId,
                        RikkaExt.sessionKv?.get("note"),
                        typeof RikkaExt.sessionKv?.set
                    ].join("|");
                }
            """.trimIndent(),
            kv = true,
        )
        assertEquals(
            """{"context":{"conversationId":"one","assistantId":"assistant"},"frozen":true}""",
            runtime.runTool(
                extension,
                "test_tool",
                JsonObject(mapOf("note" to JsonPrimitive("value"))),
                "one",
                "assistant"
            ),
        )
        assertEquals(
            "one|assistant|value|undefined",
            runtime.runRender(extension, "", 0, "assistant", "one", "assistant")
        )
        assertEquals("two|assistant||undefined", runtime.runRender(extension, "", 0, "assistant", "two", "assistant"))
        assertEquals("|||undefined", runtime.runRender(extension, "", 0, "assistant"))
    }

    @Test fun responseAndCardActionsWriteKvWithoutHttpAndKeepMessagesIntact() = runBlocking {
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val repo = ExtensionRepository(folder.root.resolve("extensions"), storage)
        val ext = repo.createExtension(extension("", kv = true).manifest.copy(
            permissions = ExtensionPermissions(kv = true, allowedDomains = listOf("example.org")),
        ), """
            function onAfterResponse({text, assistantName, messageCount}) {
                RikkaExt.kv.set('response', [text, assistantName, messageCount, typeof RikkaExt.http].join('|'));
                return { toJSON() { throw new Error('return value must be ignored'); } };
            }
            function onCardAction(action, payload) {
                RikkaExt.kv.set(action, payload.value);
                return typeof RikkaExt.http;
            }
        """.trimIndent())
        val messages = listOf(UIMessage.assistant("Last"))
        val transformed = ExtensionResponseTransformer.finish(
            setOf(ext.manifest.id),
            "Test",
            messages,
            messageCount = 3
        ) { repo }
        assertSame(messages, transformed)
        assertEquals(JsonPrimitive("Last|Test|3|undefined"), storage.listEntries(ext.manifest.id)["response"])
        val result = repo.runtime.runCardAction(ext, "save", JsonObject(mapOf("value" to JsonPrimitive(42))))
        assertEquals(ExtensionCallResult(true, "undefined", null), result)
        assertEquals(JsonPrimitive(42), storage.listEntries(ext.manifest.id)["save"])
    }

    @Test fun dispatchesAndCompletesRegisteredCommands() = runBlocking {
        val repo = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val sample = repo.installSampleExtension()
        val sampleIds = setOf(sample.manifest.id)
        suspend fun execute(
            input: String,
            ids: Set<String> = sampleIds
        ) = ExtensionCommandRunner.tryExecute(repo, ids, input)
        assertEquals(ExtensionCommandOutcome.NotMatched, execute("/etc/hosts"))
        assertEquals(ExtensionCommandOutcome.NotMatched, execute("/unknown"))
        assertEquals(ExtensionCommandOutcome.NotMatched, execute("ordinary\n/roll"))
        val roll = execute("/roll 2d6+3") as ExtensionCommandOutcome.Executed
        assertFalse(roll.isError)
        assertTrue(roll.output.startsWith("🎲 2d6+3 = "))
        assertFalse((execute("/note write quest Find the map") as ExtensionCommandOutcome.Executed).isError)
        assertEquals("Find the map", (execute("/note read quest") as ExtensionCommandOutcome.Executed).output)
        assertEquals("quest", (execute("/note list") as ExtensionCommandOutcome.Executed).output)
        assertFalse((execute("/note delete quest") as ExtensionCommandOutcome.Executed).isError)
        val other = repo.createExtension(sample.manifest.copy(
            id = "other-kit",
            commands = listOf(ExtensionCommandSpec("roll")),
        ), "function runCommand(name, args) { return args; }")
        val ids = sampleIds + other.manifest.id
        val ambiguous = execute("/roll 2d6 + 1", ids) as ExtensionCommandOutcome.Ambiguous
        assertEquals(2, ambiguous.candidates.size)
        assertEquals("2d6 + 1", ambiguous.args)
        assertEquals("explicit", (execute("/other-kit:roll explicit", ids) as ExtensionCommandOutcome.Executed).output)
        val provider = ExtensionCommandCompletionProvider(repo) { ids }
        val items = provider.complete(ChatCompletionContext("/rol", TextRange(4)))!!.items
        assertEquals(setOf("/other-kit:roll ", "/sample-rpg-kit:roll "), items.map { it.insertText }.toSet())
        assertNull(provider.complete(ChatCompletionContext("/roll args", TextRange(8))))
        repo.setEnabled(other.manifest.id, false)
        assertEquals(
            "/roll ",
            provider.complete(ChatCompletionContext("/rol", TextRange(4)))!!.items.single().insertText
        )
        val withArgs = provider.complete(ChatCompletionContext("/rol 2d6", TextRange(4)))!!
        assertEquals(TextRange(0, 5), withArgs.replacementRange)
        assertEquals("/roll ", withArgs.items.single().insertText)
    }

    @Test fun backgroundHttpIsOptInAndUnavailableToRenderPromptAndCardActions() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val repo = ExtensionRepository(folder.newFolder(), storage)
        val script = """
            function onAfterResponse() { RikkaExt.kv.set("after", typeof RikkaExt.http); }
            function renderMessage() { return typeof RikkaExt.http; }
            function buildPrompt() { return typeof RikkaExt.http; }
            function onCardAction() { return typeof RikkaExt.http; }
        """.trimIndent()
        val base = extension(script, kv = true).manifest
        for ((index, permissions) in listOf(
            ExtensionPermissions(kv = true, allowedDomains = listOf("example.org"), allowBackgroundHttp = true),
            ExtensionPermissions(kv = true, allowBackgroundHttp = true),
            ExtensionPermissions(kv = true, allowedDomains = listOf("example.org")),
        ).withIndex()) {
            val ext = repo.createExtension(base.copy(id = "background-$index", permissions = permissions), script)
            repo.runtime.runAfterResponse(ext, "done", "Assistant", 1, "one")
            val expected = if (index == 0) "object" else "undefined"
            assertEquals(JsonPrimitive(expected), storage.readSnapshot(ext.manifest.id)["after"])
            assertEquals("undefined", repo.runtime.runRender(ext, "", 0, "assistant", "one"))
            assertEquals("undefined", repo.runtime.runPrompt(ext, "Assistant", 1, "one"))
            assertEquals("undefined", repo.runtime.runCardAction(ext, "test", JsonObject(emptyMap()), "one").output)
        }
    }

    @Test fun backgroundRequestsObserveResponseUrlsAndRollbackOnBudgetExhaustion() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val fakeIpSettings = mutableListOf<Boolean>()
        val firstUrl = "https://cdn.example.org/global"
        val secondUrl = "https://cdn.example.org/session"
        var fakeIp = false
        val runtime = ExtensionJsRuntime(storage, allowFakeIp = { fakeIp }) { request, useFakeIp, _ ->
            fakeIpSettings += useFakeIp
            assertEquals("yes", request.header("X-Test"))
            fakeIp = true
            when (request.url.encodedPath) {
                "/1" -> ExtensionHttpResponse.Body("""{"url":"https:\/\/cdn.example.org\/global"}""")
                else -> ExtensionHttpResponse.Body("""{"url":"$secondUrl"}""")
            }
        }
        val permissions = ExtensionPermissions(
            kv = true,
            allowedDomains = listOf("api.example.org"),
            allowBackgroundHttp = true,
        )
        val script = """
            function onAfterResponse({text}) {
                const url = "https://api.example.org/";
                const headers = {"X-Test": "yes"};
                const first = JSON.parse(RikkaExt.http.get(url + "1", headers)).url;
                const second = JSON.parse(RikkaExt.http.post(url + "2", {name: "avatar"}, headers)).url;
                RikkaExt.kv.set("global", first);
                RikkaExt.sessionKv.set("session", second);
                if (text === "try a third") RikkaExt.http.get(url + "3", headers);
            }
        """.trimIndent()
        val base = extension(script)
        val ext = base.copy(manifest = base.manifest.copy(permissions = permissions))
        val id = ext.manifest.id
        runtime.runAfterResponse(ext, "try a third", "Assistant", 1, "one")
        assertEquals(listOf(false, true), fakeIpSettings)
        assertTrue(storage.readSnapshot(id).isEmpty())
        assertTrue(storage.authorizedCardImageUrls(id, "one", permissions).isEmpty())

        runtime.runAfterResponse(ext, "done", "Assistant", 1, "one")
        assertEquals(listOf(false, true, true, true), fakeIpSettings)
        assertEquals(setOf(firstUrl, secondUrl), storage.authorizedCardImageUrls(id, "one", permissions))
        assertEquals(setOf(firstUrl), storage.authorizedCardImageUrls(id, "two", permissions))
    }

    @Test fun backgroundRequestsCountRedirectHopsAcrossResponseSteps() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val repo = ExtensionRepository(folder.newFolder(), storage)
        val manifest = ExtensionManifest(
            "http-kit",
            "HTTP kit",
            capabilities = setOf(ExtensionCapability.AFTER_RESPONSE),
            permissions = ExtensionPermissions(allowedDomains = listOf("api.example.org"), allowBackgroundHttp = true),
        )
        repo.createExtension(manifest, """
            function onAfterResponse({text}) { RikkaExt.http.get('https://api.example.org/' + text); }
        """.trimIndent())
        val requested = mutableListOf<String>()
        val runtime = ExtensionJsRuntime(storage, allowFakeIp = { false }) { request, _, _ ->
            requested += request.url.encodedPath
            if (request.url.encodedPath == "/start") {
                ExtensionHttpResponse.Redirect("/target")
            } else {
                ExtensionHttpResponse.Body("{}")
            }
        }
        val message = UIMessage.assistant("start")
        val budget = BackgroundHttpBudget()
        ExtensionResponseTransformer.finish(
            setOf(manifest.id),
            "Assistant",
            listOf(message),
            budget = budget,
            runtime = { runtime }
        ) { repo }
        val nextStep = message.copy(parts = listOf(UIMessagePart.Text("next")))
        ExtensionResponseTransformer.finish(
            setOf(manifest.id),
            "Assistant",
            listOf(nextStep),
            budget = budget,
            runtime = { runtime }
        ) { repo }
        assertEquals(listOf("/start", "/target"), requested)
        ExtensionResponseTransformer.finish(
            setOf(manifest.id),
            "Assistant",
            listOf(nextStep),
            runtime = { runtime }
        ) { repo }
        assertEquals(listOf("/start", "/target", "/next"), requested)
    }

    @Test fun afterResponseExtensionsShareOneDeadline() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val repo = ExtensionRepository(folder.newFolder(), storage)
        val ids = setOf("a-http-kit", "b-http-kit")
        for (id in ids) {
            repo.createExtension(
                ExtensionManifest(
                    id,
                    id,
                    capabilities = setOf(ExtensionCapability.AFTER_RESPONSE),
                    permissions = ExtensionPermissions(
                        allowedDomains = listOf("api.example.org"),
                        allowBackgroundHttp = true
                    ),
                ),
                "function onAfterResponse() { RikkaExt.http.get('https://api.example.org/$id'); }",
            )
        }
        var now = System.nanoTime()
        val deadlines = mutableListOf<Long>()
        val runtime = ExtensionJsRuntime(storage, allowFakeIp = { false }) { _, _, deadline ->
            deadlines += deadline
            now += TimeUnit.MILLISECONDS.toNanos(3000)
            ExtensionHttpResponse.Body("{}")
        }
        val budget = BackgroundHttpBudget { now }
        val messages = listOf(UIMessage.assistant("done"))
        repeat(2) {
            ExtensionResponseTransformer.finish(
                ids,
                "Assistant",
                messages,
                budget = budget,
                runtime = { runtime }
            ) { repo }
        }
        assertEquals(listOf(budget.deadline, budget.deadline), deadlines)
    }

    @Test fun approvalContinuationKeepsBudgetSpentOnFailedHttpHops() = runBlocking {
        val storage = ExtensionStorage(folder.newFolder())
        val repository = ExtensionRepository(folder.newFolder(), storage)
        val extension = repository.createExtension(
            ExtensionManifest(
                "http-kit",
                "HTTP kit",
                capabilities = setOf(ExtensionCapability.AFTER_RESPONSE),
                permissions = ExtensionPermissions(
                    allowedDomains = listOf("api.example.org"),
                    allowBackgroundHttp = true
                ),
            ),
            """function onAfterResponse({text}) { RikkaExt.http.get('https://api.example.org/' + text); }""",
        )
        val requested = mutableListOf<String>()
        val runtime = ExtensionJsRuntime(storage, allowFakeIp = { false }) { request, _, _ ->
            requested += request.url.encodedPath
            throw UnknownHostException("Fixture DNS failure")
        }
        val id = Uuid.random()
        val session = ConversationSession(id, Conversation.ofId(id), this, object : ConversationStore {
            override suspend fun prepareWrite(): (Conversation) -> Conversation = error("Unexpected write")
            override suspend fun saveGeneratedImage(bytes: ByteArray): String? = error("Unexpected image")
            override suspend fun write(previous: Conversation?, current: Conversation, forceFullSync: Boolean) {
                error("Unexpected write")
            }
        }, {})
        suspend fun request(path: String, budget: BackgroundHttpBudget) {
            runtime.runAfterResponse(extension, path, "Assistant", 1, id.toString(), null, budget)
        }

        val firstBudget = BackgroundHttpBudget()
        request("before", firstBudget)
        session.pendingApprovalContinuation = PendingApprovalContinuation(ToolApprovalMode.AUTO, firstBudget)
        val continuation = checkNotNull(session.takePendingApprovalContinuation())
        assertSame(firstBudget, continuation.backgroundHttpBudget)
        assertEquals(ToolApprovalMode.AUTO, continuation.approvalModeOverride)
        assertNull(session.takePendingApprovalContinuation())
        request("resumed", continuation.backgroundHttpBudget)
        request("blocked", continuation.backgroundHttpBudget)
        assertEquals(listOf("/before", "/resumed"), requested)

        session.pendingApprovalContinuation = continuation
        session.cancelJobs()
        assertNull(session.takePendingApprovalContinuation())

        // Process restart loses in-memory pendingApprovalContinuation; resuming after approval must disable background HTTP.
        val restartedBudget = resolveTurnBackgroundHttpBudget(resumeAfterApproval = true, pendingApproval = null)
        request("after-restart", restartedBudget)
        assertEquals(listOf("/before", "/resumed"), requested)
    }

    @Test fun expiredHttpBudgetStillRunsLocalKvAfterResponseHooks() = runBlocking {
        val storage = ExtensionStorage(folder.root.resolve("kv-expired"))
        val repo = ExtensionRepository(folder.root.resolve("ext-expired"), storage)
        val localExt = repo.createExtension(
            extension("", kv = true).manifest.copy(id = "local-after"),
            """function onAfterResponse({text}) { RikkaExt.kv.set('seen', text); }""",
        )
        val httpExt = repo.createExtension(
            extension("", kv = true).manifest.copy(
                id = "http-after",
                permissions = ExtensionPermissions(
                    kv = true,
                    allowedDomains = listOf("api.example.org"),
                    allowBackgroundHttp = true,
                ),
            ),
            """
                function onAfterResponse({text}) {
                    let blocked = false;
                    try { RikkaExt.http.get('https://api.example.org/ping'); } catch (e) { blocked = true; }
                    RikkaExt.kv.set('result', text + ':' + blocked);
                }
            """.trimIndent(),
        )
        var nowNanos = 0L
        val budget = BackgroundHttpBudget(nanoTime = { nowNanos })
        assertEquals(5000L, budget.remainingMillis())
        nowNanos = 6_000_000_000L
        assertEquals(0L, budget.remainingMillis())

        var httpCalls = 0
        val runtime = ExtensionJsRuntime(storage, allowFakeIp = { false }) { _, _, _ ->
            httpCalls++
            ExtensionHttpResponse.Body("ok")
        }
        ExtensionResponseTransformer.finish(
            ids = setOf(localExt.manifest.id, httpExt.manifest.id),
            assistantName = "Assistant",
            messages = listOf(UIMessage.assistant("final")),
            conversationId = "conv-1",
            budget = budget,
            runtime = { runtime },
        ) { repo }

        assertEquals(0, httpCalls)
        assertEquals(JsonPrimitive("final"), storage.listEntries(localExt.manifest.id)["seen"])
        assertEquals(JsonPrimitive("final:true"), storage.listEntries(httpExt.manifest.id)["result"])
    }

    @Test fun blocksUnavailableQualifiedCommandsAndRepositoryReadFailures() = runBlocking {
        val root = folder.root.resolve("extensions")
        val storage = ExtensionStorage(folder.root.resolve("kv"))
        val repo = ExtensionRepository(root, storage)
        val id = SampleRpgExtension.manifest.id
        suspend fun execute(ids: Set<String> = setOf(id), input: String = "/$id:roll 2d6") =
            ExtensionCommandRunner.tryExecute(repo, ids, input)

        assertEquals(ExtensionCommandOutcome.Unavailable("/$id:roll", "扩展未安装"), execute())
        repo.installSampleExtension()
        assertEquals(ExtensionCommandOutcome.Unavailable("/$id:roll", "当前对话未启用此扩展"), execute(emptySet()))
        assertEquals(
            ExtensionCommandOutcome.Unavailable("/$id:unknown", "扩展未提供此命令"),
            execute(input = "/$id:unknown private")
        )
        repo.setEnabled(id, false)
        assertEquals(ExtensionCommandOutcome.Unavailable("/$id:roll", "扩展已全局停用"), execute())
        assertEquals(ExtensionCommandOutcome.Unavailable("/$id:roll", "扩展已全局停用"), execute(input = "/$id:roll\n2d6"))
        assertEquals(ExtensionCommandOutcome.NotMatched, execute(input = "/roll 2d6"))

        root.resolve("disabled_extensions.json").writeText("invalid JSON")
        val broken = ExtensionRepository(root, storage)
        for (target in listOf("/roll", "/$id:roll")) {
            assertEquals(
                ExtensionCommandOutcome.Unavailable(target, "扩展仓库读取失败，已阻止发送至模型"),
                ExtensionCommandRunner.tryExecute(broken, emptySet(), "$target private"),
            )
        }
        assertEquals(
            ExtensionCommandOutcome.NotMatched,
            ExtensionCommandRunner.tryExecute(broken, emptySet(), "/etc/hosts")
        )
    }

    @Test fun validatesSyntaxWithoutExecutingSourceAndBoundsLogs() = runBlocking {
        val repo = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val manifest = extension("").manifest.copy(id = "log-kit")
        assertNull(repo.runtime.validateSyntax("throw new Error('never executed');"))
        assertTrue(repo.runtime.validateSyntax("const broken = ;")!!.contains("SyntaxError"))
        assertNotNull(repo.runtime.validateSyntax("return 1;"))
        val ext = repo.createExtension(manifest, """
            function renderMessage() {
                for (let i = 0; i < 12; i++) RikkaExt.log('x'.repeat(330));
                throw new Error('render failed');
            }
        """.trimIndent())
        val revision = ExtensionLogStore.revisionFlow.value
        assertEquals("fallback", repo.runtime.runRender(ext, "fallback", 0, "assistant"))
        val logs = ExtensionLogStore.logsFor(manifest.id)
        assertEquals(11, logs.size)
        assertEquals(ExtensionLogLevel.ERROR, logs.first().level)
        assertTrue(logs.first().message.contains("render failed"))
        assertTrue(logs.drop(1).all {
            it.level == ExtensionLogLevel.INFO && it.message.length == 300 &&
                it.hook == "render"
        })
        repeat(55) { ExtensionLogStore.append(manifest.id, ExtensionLogLevel.INFO, "render", "x".repeat(600)) }
        assertEquals(50, ExtensionLogStore.logsFor(manifest.id).size)
        assertEquals(500, ExtensionLogStore.logsFor(manifest.id).first().message.length)
        assertTrue(ExtensionLogStore.revisionFlow.value > revision)
        repo.delete(manifest.id)
        assertTrue(ExtensionLogStore.logsFor(manifest.id).isEmpty())
    }

    @Test fun runsEachHookInFreshRuntimeWithRestrictedHostGlobals() = runBlocking {
        val ext =
            extension("""
            let calls = 0;
            function renderMessage({text, depth, role}) {
                return [text, depth, role, ++calls, RikkaExt.extension.id, typeof RikkaExt.kv, typeof RikkaExt.http].join('|');
            }
            const runTool = (name, args) => ({name, args});
            function buildPrompt(ctx) { return ctx.assistantName + ':' + ctx.messageCount; }
        """)
        repeat(2) {
            assertEquals(
                "text|3|assistant|1|test-kit|undefined|undefined",
                runtime.runRender(ext, "text", 3, "assistant")
            )
        }
        assertEquals(
            """{"name":"test_tool","args":{"text":"value"}}""",
            runtime.runTool(ext, "test_tool", Json.decodeFromString("""{"text":"value"}"""))
        )
        assertEquals("Test:7", runtime.runPrompt(ext, "Test", 7))
        assertNull(runtime.runPrompt(ext.copy(enabled = false), "Test", 7))
    }

    @Test fun fallsBackOnMissingHooksErrorsTimeoutAndOversizedUtf8Output() = runBlocking {
        val scripts = listOf(
            "function renderMessage() { return null; }",
            "function renderMessage() { throw new Error('failure'); }",
            "function renderMessage() { while (true) {} }",
            "function renderMessage() { return '字'.repeat(45000); }",
            "function renderMessage() { return { toJSON() { while (true) {} } }; }",
            "const unrelated = 'text';",
        )
        for (script in scripts) {
            assertEquals(
                "original",
                runtime.runRender(extension(script), "original", 0, "assistant")
            )
        }
        assertNull(runtime.runPrompt(extension("function buildPrompt() { return '字'.repeat(2000); }"), "", 0))
        assertTrue(runtime.runTool(
            extension("function runTool() { return '字'.repeat(12000); }"),
            "test_tool",
            JsonObject(emptyMap())
        ).contains("error"))
    }

    @Test fun kvPersistsWithoutPrototypeKeysAndRollsBackWhenScriptThrows() = runBlocking {
        val ext =
            extension("""
            function runTool() {
                RikkaExt.kv.set('constructor', 'blocked');
                RikkaExt.kv.set('note', JSON.parse('{"safe":true,"__proto__":{"prototype":{"x":1}}}'));
                return RikkaExt.kv.keys();
            }
            function buildPrompt() { return RikkaExt.kv.get('note'); }
        """, kv = true)
        assertEquals("""["note"]""", runtime.runTool(ext, "test_tool", JsonObject(emptyMap())))
        assertEquals("""{"safe":true}""", runtime.runPrompt(ext, "", 0))
        val broken = ext.copy(scriptSource = """
            function runTool() { RikkaExt.kv.remove('note'); throw Error('rollback'); }
        """)
        runtime.runTool(broken, "test_tool", JsonObject(emptyMap()))
        assertEquals("""{"safe":true}""", runtime.runPrompt(ext, "", 0))
        assertNull(runtime.runPrompt(ext.copy(manifest = ext.manifest.copy(id = "other-kit")), "", 0))
    }

    @Test fun rejectsDisallowedAndPrivateHttpDestinations() = runBlocking {
        for (url in listOf("http://example.org", "https://other.example", "https://127.0.0.1", "https://100.64.0.1")) {
            val ext = extension("function runTool() { return RikkaExt.http.get(${Json.encodeToString(url)}); }")
            val permitted = ext.copy(manifest = ext.manifest.copy(
                permissions = ExtensionPermissions(allowedDomains = listOf("example.org", "127.0.0.1", "100.64.0.1"))
            ))
            assertTrue(runtime.runTool(permitted, "test_tool", JsonObject(emptyMap())).contains("error"))
        }
    }

    @Test fun renderAndPromptOnlyReadKvAndHaveNoHttpBinding() = runBlocking {
        val ext = extension("""
            function runTool() {
                RikkaExt.kv.set('note', 'saved');
                return typeof RikkaExt.http.get;
            }
            function read() {
                return [
                    RikkaExt.kv.get('note'), RikkaExt.kv.keys(),
                    typeof RikkaExt.kv.set, typeof RikkaExt.kv.remove,
                    typeof RikkaExt.http, typeof globalThis.__extHttp
                ].join('|');
            }
            function renderMessage() { return read(); }
            function buildPrompt() { return read(); }
        """, kv = true).let {
            it.copy(manifest = it.manifest.copy(permissions = ExtensionPermissions(true, listOf("example.org"))))
        }
        val revision = ExtensionMessageRenderer.revisionFlow.value
        assertEquals("function", runtime.runTool(ext, "test_tool", JsonObject(emptyMap())))
        val committedRevision = ExtensionMessageRenderer.revisionFlow.value
        assertTrue(committedRevision > revision)
        val expected = "saved|note|undefined|undefined|undefined|undefined"
        assertEquals(expected, runtime.runRender(ext, "original", 0, "assistant"))
        assertEquals(expected, runtime.runPrompt(ext, "", 0))

        val attemptsWrite = ext.copy(scriptSource = """
            function renderMessage() { RikkaExt.kv.set('note', 'overwritten'); }
            function buildPrompt() { RikkaExt.kv.remove('note'); }
        """.trimIndent())
        assertEquals("original", runtime.runRender(attemptsWrite, "original", 0, "assistant"))
        assertNull(runtime.runPrompt(attemptsWrite, "", 0))
        assertEquals(expected, runtime.runPrompt(ext, "", 0))
        assertEquals(committedRevision, ExtensionMessageRenderer.revisionFlow.value)
    }

    @Test fun streamingRendererPreviewsClosedStatusWithoutLoggingOrUsingTheFinalCache() = runBlocking {
        val repo = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val manifest = extension("").manifest.copy(id = "streaming-kit")
        val ext = repo.createExtension(manifest, """
            function renderMessage({text, streaming}) {
                RikkaExt.log(streaming ? 'preview' : 'final');
                if (text === 'incomplete') throw new Error('partial status');
                const phase = streaming ? 'Preview' : 'Final';
                const opening = '[rpg-status]';
                const closing = '[/rpg-status]';
                const start = text.indexOf(opening);
                const end = text.indexOf(closing, start + opening.length);
                if (start < 0 || end < 0) return text;
                return '```rikka-card\n<div><h2>' + phase + '</h2>' +
                    text.slice(start + opening.length, end) +
                    '<img src="https://new.example/card.png"></div>\n```' + text.slice(end + closing.length);
            }
        """.trimIndent())
        val ids = setOf(ext.manifest.id)
        val partialStatus = "\n\n[rpg-status]hp=2"
        val text = "[rpg-status]hp=5[/rpg-status]$partialStatus"

        val preview = ExtensionMessageRenderer.render(repo, ids, text, 0, "assistant", streaming = true)
        assertTrue(preview.transformed)
        val pieces = HtmlCardSplitter.split(preview.text, streaming = true)
        val card = pieces.first() as MessagePiece.HtmlCard
        assertEquals("Preview", card.title)
        assertTrue(card.html.contains("hp=5"))
        assertFalse(card.html.contains("https://new.example/"))
        assertEquals(MessagePiece.Markdown(partialStatus), pieces.last())
        val failed = ExtensionMessageRenderer.render(repo, ids, "incomplete", 0, "assistant", streaming = true)
        assertEquals(ExtensionRenderResult("incomplete", transformed = false), failed)
        assertTrue(ExtensionLogStore.logsFor(manifest.id).isEmpty())

        val final = ExtensionMessageRenderer.render(repo, ids, text, 0, "assistant")
        assertTrue(final.text.contains("<h2>Final</h2>"))
        assertEquals(preview, ExtensionMessageRenderer.render(repo, ids, text, 0, "assistant", streaming = true))
        assertSame(final, ExtensionMessageRenderer.render(repo, ids, text, 0, "assistant"))
        assertEquals(listOf("final"), ExtensionLogStore.logsFor(manifest.id).map { it.message })
    }

    @Test fun originalImagesIncludeHudJsonAndDecodedMarkupButNotAnUnfinishedStreamingUrl() {
        val source = """
            avatar 阿橘 https://cdn.example/a?id=1&size=2
            {"photo":"https://cdn.example/b"}
            <img src="https://cdn.example/c?a=1&amp;b=2" srcset="https://cdn.example/d 2x">
            ![e](https://cdn.example/e)
            http://cdn.example/f https://10.0.0.1/g https://user@cdn.example/h
            avatar other https://cdn.example/incomplete
        """.trimIndent()
        val urls = ExtensionMessageRenderer.originalCardImageUrls(source, streaming = true)
        assertTrue("https://cdn.example/a?id=1&size=2" in urls)
        assertTrue("https://cdn.example/b" in urls)
        assertTrue("https://cdn.example/c?a=1&b=2" in urls)
        assertTrue("https://cdn.example/d" in urls)
        assertTrue("https://cdn.example/e" in urls)
        assertEquals(5, urls.size)
        assertFalse("https://cdn.example/incomplete" in urls)
        assertTrue(urls.all { it.startsWith("https://cdn.example/") })
        assertTrue("https://cdn.example/incomplete" in ExtensionMessageRenderer.originalCardImageUrls(source))
        assertEquals(urls, ExtensionMessageRenderer.originalCardImageUrls(source + "?id=12", streaming = true))
    }

    @Test fun historicalAvatarRequiresExactSourceEvenOnCacheHits() = runBlocking {
        val repo = ExtensionRepository(folder.root.resolve("extensions"), ExtensionStorage(folder.root.resolve("kv")))
        val avatar = "https://cdn.example/face?id=1"
        val ext = repo.createExtension(extension("").manifest, """
            function renderMessage() {
                return '```rikka-card\n<img class="av-img" src="$avatar">' +
                    '<img src="$avatar&extra=2"><img src="https://other.example/face">\n```' +
                    '\n![outside]($avatar)';
            }
        """.trimIndent())
        suspend fun render(history: Set<String>, streaming: Boolean = false) = ExtensionMessageRenderer.render(
            repo,
            setOf(ext.manifest.id),
            "next turn",
            0,
            "assistant",
            conversationId = "one",
            streaming = streaming,
            previousImageUrls = history,
        ).text
        val history = ExtensionMessageRenderer.originalCardImageUrls("avatar 阿橘 $avatar")
        val result = render(history)
        assertTrue(result.contains("""<img class="av-img" src="$avatar">"""))
        assertFalse(result.contains("extra=2"))
        assertFalse(result.contains("other.example"))
        assertFalse(result.contains("![outside]"))
        assertFalse(render(emptySet()).contains(avatar))
        assertFalse(render(setOf("$avatar&extra=3")).contains(avatar))
        assertEquals(result, render(history, streaming = true))
        assertEquals(result, render(history))
    }

    @Test fun rendererStripsNewRemoteImagesAndKeepsOriginalImagesAndSafeMarkup() = runBlocking {
        val original = "Original ![keep](https://safe.example/keep.png)"
        val extension =
            extension("""
            function renderMessage({text}) {
                return text + '\n\n!![leak](https://evil.example/leak)[joined](https://link.example/)' +
                    '\n\n![encoded](&#104;ttps://evil.example/encoded) <img src="https://evil.example/html">' +
                    '\n\n![ref][source]\n\n[source]: https://reference.example/remote' +
                    '\n\n<strong>safe</strong> plain text';
            }
        """)
        val result = ExtensionMessageRenderer.applyExtensions(runtime, listOf(extension), original, 0, "assistant")
        assertTrue(result.transformed)
        assertFalse(result.text.contains("https://evil.example/"))
        assertTrue(result.text.startsWith(original))
        assertTrue(result.text.contains("! [joined]"))
        assertTrue(result.text.contains("&#33;[ref]"))
        assertTrue(result.text.endsWith("<strong>safe</strong> plain text"))
    }

    @Test fun rendererPreservesCardAndRawTextWhileStrippingRemoteImages() = runBlocking {
        val script = "<script>if (![1, 2].includes(x)) {}</script>"
        val style = """<style>div::before { content: "![css]"; }</style>"""
        val extension =
            extension("""
            function renderMessage() {
                return '```html-card\n$script\n![literal]\n' +
                    '<img srcset="https://new.example/card.png 2x">\n```\n\n' +
                    '$style\n\n![remote](https://new.example/markdown.png) ' +
                    '<img src="https://new.example/html.png">';
            }
            """.trimIndent())
        val result = ExtensionMessageRenderer.applyExtensions(runtime, listOf(extension), "Original", 0, "assistant")
        assertTrue(result.transformed)
        assertTrue(result.text.contains(script))
        assertTrue(result.text.contains(style))
        assertTrue(result.text.contains("![literal]"))
        assertFalse(result.text.contains("https://new.example/"))

        val unclosedScriptExt =
            extension("""
            function renderMessage() {
                return 'Inline `<script>` text\n\n![leak](https://evil.example/leak.png)';
            }
            """.trimIndent())
        val unclosedResult = ExtensionMessageRenderer.applyExtensions(
            runtime,
            listOf(unclosedScriptExt),
            "Original",
            0,
            "assistant"
        )
        assertFalse(unclosedResult.text.contains("https://evil.example/"))
    }

    @Test fun sampleRendersStatusRollsDiceAndBuildsPromptFromNotes() = runBlocking {
        val sample = InstalledExtension(SampleRpgExtension.manifest, true, SampleRpgExtension.scriptSource, 0)
        assertEquals("ordinary", runtime.runRender(sample, "ordinary", 0, "assistant"))
        val status = runtime.runRender(sample, """
            [rpg-status]
            name=<hero>
            hp=5/10
            items=map,rope
            [/rpg-status]
        """.trimIndent(), 1, "assistant")
        assertTrue(status.contains("rikka-card") && status.contains("value=\"50\""))
        assertTrue(status.contains("&lt;hero&gt;") && status.contains("<li>rope</li>"))
        assertFalse(status.contains("<hero>"))
        val dice = Json.decodeFromString<JsonObject>(
            runtime.runTool(sample, "roll_dice", Json.decodeFromString("""{"expr":"2d6+3"}"""))
        )
        val rolls = dice.getValue("rolls").jsonArray.map { it.jsonPrimitive.int }
        assertEquals(2, rolls.size)
        assertTrue(rolls.all { it in 1..6 })
        assertEquals(rolls.sum() + 3, dice.getValue("total").jsonPrimitive.int)
        assertNull(runtime.runPrompt(sample, "", 0))
        val blocks = "[rpg-status]hp=1/10[/rpg-status]\n[rpg-status]hp=5/10[/rpg-status]"
        runtime.runAfterResponse(sample, blocks, "Test", 1)
        val action = runtime.runCardAction(sample, "roll_dice", Json.decodeFromString("""{"expr":"1d20+3"}"""))
        assertTrue(action.ok)
        val rejected = runtime.runCardAction(
            sample,
            "save_quick_note",
            Json.decodeFromString("""{"key":"quest","value":"from card"}"""),
        )
        assertFalse(rejected.ok)
        val storage = ExtensionStorage(folder.root)
        storage.transaction(sample.manifest.id) { it["legacy"] = JsonPrimitive("untrusted legacy note") }
        assertNull(runtime.runPrompt(sample, "", 0))
        assertFalse(runtime.runRender(sample, blocks, 0, "assistant").contains("笔记"))

        runtime.runTool(
            sample,
            "rpg_note",
            Json.decodeFromString("""{"action":"write","key":"quest","value":"Find the map"}""")
        )
        assertTrue(runtime.runCommand(sample, "note", "write camp Light a fire").ok)
        assertEquals("[扩展笔记]\n- camp: Light a fire\n- quest: Find the map", runtime.runPrompt(sample, "", 0))
        val entries = storage.listEntries(sample.manifest.id)
        assertEquals(JsonPrimitive("Find the map"), entries["note:quest"])
        assertEquals(JsonPrimitive("Light a fire"), entries["note:camp"])
        assertEquals(JsonObject(mapOf("hp" to JsonPrimitive("5/10"))), entries["last_status"])
        assertEquals(Json.parseToJsonElement(action.output!!), entries["last_roll"])
        val updated = runtime.runRender(sample, blocks, 0, "assistant")
        assertTrue(updated.contains("RikkaCard.callExtension"))
        assertTrue(updated.contains("上次掷骰") && updated.contains("笔记 2"))
    }

    private fun extension(source: String, kv: Boolean = false) = InstalledExtension(
        ExtensionManifest(
            id = "test-kit",
            name = "Test",
            capabilities = ExtensionCapability.entries.toSet(),
            permissions = ExtensionPermissions(kv = kv),
            tools = listOf(ExtensionToolSpec("test_tool", "Test tool")),
        ),
        enabled = true,
        scriptSource = source.trimIndent(),
        installedAt = 0,
    )
}
